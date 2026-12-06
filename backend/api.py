"""Authenticated session endpoints for one local server process."""

import asyncio
import hashlib
import secrets
import time
from uuid import uuid4
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from fastapi import (
    Depends,
    FastAPI,
    HTTPException,
    WebSocket,
    WebSocketDisconnect,
)
from pydantic import BaseModel, StrictBool
from websockets.exceptions import WebSocketException
from .store import BookingStore
from google.auth.exceptions import GoogleAuthError
from .voice import VoiceSession
from .whatsapp_review import register_review
from .sms_voice import register_sms_voice
from .message_safety import register_message_safety


class Reconciliation(BaseModel):
    checked_uber: StrictBool
    operation: str


class SessionLease(BaseModel):
    id: str
    stream_token: str
    expires_in: int


class RideCheckpoint(BaseModel):
    pending_operation: str | None


def create_app(*, devices, access_token, db, upstream, model):
    app = FastAPI(title="Sangi voice and rides", version="1.0")
    store = BookingStore(db)
    sessions = {}

    bearer = HTTPBearer(auto_error=False)

    def device(auth: HTTPAuthorizationCredentials | None = Depends(bearer)):
        identity = (
            devices.get(hashlib.sha256(auth.credentials.encode()).hexdigest())
            if auth
            else None
        )
        if not identity:
            raise HTTPException(401, "Invalid device credential")
        return identity

    register_sms_voice(app, device, upstream, model, access_token)
    register_message_safety(app, device)
    register_review(app, device, model, access_token)

    def prune():
        for ident, s in list(sessions.items()):
            if not s["active"] and s["expires"] <= time.monotonic():
                sessions.pop(ident)

    @app.get("/healthz")
    async def health():
        return {"status": "ok"}

    async def provider_token():
        try:
            token = await asyncio.to_thread(access_token)
        except (GoogleAuthError, OSError, ValueError):
            token = None
        if not token:
            raise HTTPException(
                503, "Configure Vertex project and application default credentials"
            )
        return token

    @app.get("/readyz")
    async def readiness():
        await provider_token()
        return {"status": "configured"}

    @app.get("/v1/ride", response_model=RideCheckpoint)
    async def ride_state(owner: str = Depends(device)):
        return {"pending_operation": store.operation(owner)}

    @app.post("/v1/ride/reconcile")
    async def reconcile(body: Reconciliation, owner: str = Depends(device)):
        if not body.checked_uber or any(
            s["owner"] == owner and s["active"] for s in sessions.values()
        ):
            raise HTTPException(409, "End the voice session and check Uber first")
        if store.operation(owner) != body.operation:
            raise HTTPException(409, "Booking checkpoint changed")
        store.release(owner, body.operation)
        return {"cleared": True}

    @app.post("/v1/voice/sessions", status_code=201, response_model=SessionLease)
    async def create(owner: str = Depends(device)):
        prune()
        if any(s["owner"] == owner for s in sessions.values()):
            raise HTTPException(409, "Voice session already open")
        ident, token = str(uuid4()), secrets.token_urlsafe(32)
        sessions[ident] = {
            "owner": owner,
            "token": token,
            "expires": float("inf"),
            "active": False,
        }
        try:
            sessions[ident]["provider_token"] = await provider_token()
        except BaseException:
            sessions.pop(ident, None)
            raise
        sessions[ident]["expires"] = time.monotonic() + 30
        return {"id": ident, "stream_token": token, "expires_in": 30}

    @app.delete("/v1/voice/sessions/{ident}", status_code=204)
    async def close(ident: str, owner: str = Depends(device)):
        s = sessions.get(ident)
        if not s or s["owner"] != owner:
            raise HTTPException(404)
        if s["active"]:
            s["task"].cancel()
        else:
            sessions.pop(ident)

    @app.websocket("/v1/voice/sessions/{ident}/stream")
    async def stream(ws: WebSocket, ident: str):
        prune()
        s = sessions.get(ident)
        if (
            not s
            or s["active"]
            or not secrets.compare_digest(
                ws.headers.get("authorization", ""), "Bearer " + s["token"]
            )
        ):
            await ws.close(code=1008)
            return
        s.update(active=True, token="", task=asyncio.current_task())
        try:
            await ws.accept()
            await VoiceSession(
                ws, upstream, s["provider_token"], model, s["owner"], store, ws.headers.get("x-sangi-diagnostic")
            ).run()
        except (
            WebSocketException,
            WebSocketDisconnect,
            ValueError,
            KeyError,
            OSError,
            RuntimeError,
            TimeoutError,
        ):
            # Provider messages may contain personal data. Do not relay or log them.
            pass
        finally:
            sessions.pop(ident, None)
            try:
                await ws.close(code=1000)
            except (RuntimeError, WebSocketDisconnect):
                pass

    return app
