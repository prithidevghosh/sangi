"""Cloud Run entry point for the invited Android pilot."""

import asyncio
import hashlib
import os
import re
import secrets
import time
from uuid import uuid4

from fastapi import Depends, FastAPI, HTTPException, WebSocket, WebSocketDisconnect
from pydantic import BaseModel, Field
from fastapi.security import HTTPBearer
from google.api_core.exceptions import AlreadyExists
from google.cloud import firestore
from websockets.exceptions import WebSocketException
from . import family
from .api import Reconciliation
from .vertex import VertexLive
from .voice import VoiceSession
from .whatsapp_review import register_review
from .sms_voice import register_sms_voice
from .message_safety import register_message_safety

PROJECT = os.environ["GOOGLE_CLOUD_PROJECT"]
vertex = VertexLive(PROJECT, os.getenv("GOOGLE_CLOUD_LOCATION", "us-central1"))
db = firestore.Client(project=PROJECT)
app = FastAPI(title="Sangi pilot")
auth = HTTPBearer(auto_error=False)
# A live worker renews its ownership. After a crash the phone can reconnect.
LEASE_TTL = 120



def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def owner(credentials=Depends(auth)):
    if credentials:
        ident = digest(credentials.credentials)
        if db.collection("sangi_testers").document(ident).get().exists:
            return ident
    raise HTTPException(401, "Invalid tester credential")


def linked_owner(device=Depends(owner)):
    family.require_link(db, device)
    return device


register_sms_voice(app, linked_owner, vertex.endpoint, vertex.model, vertex.access_token)
register_message_safety(app, linked_owner)
family.install(app, db, family.installation_id, PROJECT)
register_review(app, linked_owner, vertex.model, vertex.access_token)


class Activation(BaseModel):
    code: str = Field(min_length=16, max_length=100)


@app.post("/v1/activate")
def activate(body: Activation, credentials=Depends(auth)):
    if not credentials or not re.fullmatch(
        r"[A-Za-z0-9_-]{43}", credentials.credentials
    ):
        raise HTTPException(401, "Invalid installation credential")
    device = digest(credentials.credentials)
    invite = db.collection("sangi_invites").document(digest(body.code.strip()))
    tester = db.collection("sangi_testers").document(device)

    @firestore.transactional
    def redeem(tx):
        snap = invite.get(transaction=tx)
        existing = tester.get(transaction=tx)
        if not snap.exists:
            raise HTTPException(403, "Invalid invite")
        claimed = snap.to_dict().get("device")
        if claimed == device and existing.exists:
            return
        if claimed or existing.exists:
            raise HTTPException(403, "Invite already redeemed")
        tx.update(invite, {"device": device})
        tx.create(tester, {"activated": firestore.SERVER_TIMESTAMP})

    redeem(db.transaction())
    return {"activated": True}


class Bookings:
    def routines(self, device):
        return db.collection("sangi_testers").document(device).collection("youtube_routines")

    def youtube_routines(self, device):
        return {doc.get("key"): doc.get("routine") for doc in self.routines(device).stream()}

    def add_youtube_routine(self, device, key, routine):
        try:
            self.routines(device).document(digest(key)).create({"key": key, "routine": routine})
        except AlreadyExists:
            return False
        return True

    def remove_youtube_routine(self, device, key):
        self.routines(device).document(digest(key)).delete()

    def ref(self, device):
        return db.collection("sangi_bookings").document(device)

    def operation(self, device):
        snapshot = self.ref(device).get()
        return snapshot.get("operation") if snapshot.exists else None

    def pending(self, device):
        return self.operation(device) is not None

    def reserve(self, device, operation):
        try:
            self.ref(device).create({"operation": operation})
        except AlreadyExists:
            return False
        return True

    def release(self, device, operation):
        @firestore.transactional
        def clear(tx):
            ref = self.ref(device)
            snap = ref.get(transaction=tx)
            if snap.exists and snap.get("operation") == operation:
                tx.delete(ref)
                return True
            return False

        return clear(db.transaction())


bookings = Bookings()


@app.get("/health")
def health():
    return {"status": "ok"}


@app.get("/v1/ride")
def ride(device=Depends(linked_owner)):
    return {"pending_operation": bookings.operation(device)}


@app.post("/v1/ride/reconcile")
def reconcile(body: Reconciliation, device=Depends(linked_owner)):
    @firestore.transactional
    def clear(tx):
        lease = db.collection("sangi_leases").document(device).get(transaction=tx)
        ref = bookings.ref(device)
        booking = ref.get(transaction=tx)
        if not body.checked_uber or (
            lease.exists and lease.get("expires") > time.time()
        ):
            raise HTTPException(409, "End session and check Uber first")
        if not booking.exists or booking.get("operation") != body.operation:
            raise HTTPException(409, "Booking changed")
        tx.delete(ref)

    clear(db.transaction())
    return {"cleared": True}


@app.post("/v1/voice/sessions", status_code=201)
def start(device=Depends(owner)):
    ident = f"{device}.{uuid4().hex}"
    secret = secrets.token_urlsafe(32)
    lease = db.collection("sangi_leases").document(device)

    @firestore.transactional
    def acquire(tx):
        family.require_link(db, device, tx)
        current = lease.get(transaction=tx)
        if current.exists and current.get("expires") > time.time():
            raise HTTPException(409, "Session already open")
        tx.set(
            lease, {"id": ident, "token": digest(secret), "expires": time.time() + 30}
        )

    acquire(db.transaction())
    return {"id": ident, "stream_token": secret, "expires_in": 30}


@firestore.transactional
def finish(tx, ref, ident):
    snap = ref.get(transaction=tx)
    if snap.exists and snap.get("id") == ident:
        tx.delete(ref)


@app.delete("/v1/voice/sessions/{ident}", status_code=204)
def close(ident: str, device=Depends(owner)):
    ref = db.collection("sangi_leases").document(device)

    # An active stream owns its lease until socket closure.
    @firestore.transactional
    def close_unused(tx):
        snap = ref.get(transaction=tx)
        if not snap.exists or snap.get("id") != ident:
            raise HTTPException(404)
        if snap.get("token"):
            tx.delete(ref)

    close_unused(db.transaction())


@firestore.transactional
def renew(tx, ref, ident):
    snap = ref.get(transaction=tx)
    if not snap.exists or snap.get("id") != ident:
        return False
    tx.update(ref, {"expires": time.time() + LEASE_TTL})
    return True


async def maintain_lease(ref, ident):
    while True:
        await asyncio.sleep(LEASE_TTL / 3)
        if not await asyncio.to_thread(renew, db.transaction(), ref, ident):
            return


@app.websocket("/v1/voice/sessions/{ident}/stream")
async def stream(ws: WebSocket, ident: str):
    if not re.fullmatch(r"[0-9a-f]{64}\.[0-9a-f]{32}", ident):
        await ws.close(code=1008)
        return
    device = ident.split(".")[0]
    ref = db.collection("sangi_leases").document(device)
    header = ws.headers.get("authorization", "")

    @firestore.transactional
    def claim(tx):
        snap = ref.get(transaction=tx)
        if not (
            snap.exists
            and snap.get("id") == ident
            and snap.get("expires") > time.time()
            and header.startswith("Bearer ")
            and secrets.compare_digest(snap.get("token"), digest(header[7:]))
        ):
            return False
        tx.update(ref, {"token": "", "expires": time.time() + LEASE_TTL})
        return True

    if not await asyncio.to_thread(claim, db.transaction()):
        await ws.close(code=1008)
        return
    try:
        await ws.accept()
        token = await asyncio.to_thread(vertex.access_token)
        voice = VoiceSession(ws, vertex.endpoint, token, vertex.model, device, bookings,
                             ws.headers.get("x-sangi-diagnostic"), ws.headers.get("x-sangi-family-journal") == "1")
        tasks = [asyncio.create_task(voice.run()), asyncio.create_task(maintain_lease(ref, ident))]
        try:
            done, _ = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
            for task in done:
                task.result()
        finally:
            for task in tasks:
                task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
    except (WebSocketDisconnect, WebSocketException, TimeoutError):
        pass
    finally:
        await asyncio.to_thread(finish, db.transaction(), ref, ident)
        try:
            await ws.close()
        except (RuntimeError, WebSocketDisconnect):
            pass
