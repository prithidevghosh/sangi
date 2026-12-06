"""Phone-verified family accounts and explicitly paired Sangi installations."""
import hashlib
import json
import os
import re
import secrets
import time
from pathlib import Path
from typing import Annotated, Literal
from uuid import UUID

from fastapi import Depends, HTTPException, Query
from fastapi.security import HTTPBearer
from fastapi.staticfiles import StaticFiles
from google.auth.transport.requests import Request
from google.oauth2.id_token import verify_firebase_token
from pydantic import BaseModel, Field, StringConstraints

from .whatsapp_review import RULES
from .family_registration import phone_directory, register_signin_route

Label = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=60)]
bearer = HTTPBearer(auto_error=False)


class Profile(BaseModel):
    name: Label
    role: Label


class Member(BaseModel):
    name: Label
    relationship: Label


class Invite(BaseModel):
    code: str = Field(pattern=r"^[A-Z2-9]{12}$")


ACTIONS = json.loads(Path(__file__).with_name("family_actions.json").read_text())


class Activity(BaseModel):
    kind: Literal["voice", "ride", "youtube", "message", "call", "sangi"]
    action: str | None = Field(default=None, max_length=40)
    fraud_signal: str | None = Field(default=None, max_length=40)
    verified: bool = True
    at: int = Field(ge=0)
    id: UUID
    member: str = Field(pattern=r"^[A-Za-z0-9]{20}$")


def account_id(claims, project):
    if (claims.get("iss") != f"https://securetoken.google.com/{project}"
            or claims.get("firebase", {}).get("sign_in_provider") != "phone"
            or not claims.get("phone_number") or not claims.get("sub")):
        raise HTTPException(401, "Sign in with your phone number.")
    return hashlib.sha256(claims["sub"].encode()).hexdigest()


def installation_id(credentials=Depends(bearer)):
    if not credentials or not re.fullmatch(r"[A-Za-z0-9_-]{43}", credentials.credentials):
        raise HTTPException(401, "A Sangi installation credential is required.")
    return hashlib.sha256(credentials.credentials.encode()).hexdigest()


def require_link(db, device, transaction=None):
    if not db.collection("sangi_family_devices").document(device).get(transaction=transaction).exists:
        raise HTTPException(403, "Join a family in Sangi Settings first.")


def install(app, db, device_owner, project, verify=verify_firebase_token, lookup_phone=None):
    from google.cloud import firestore

    def account(credentials=Depends(bearer)):
        if not credentials:
            raise HTTPException(401, "Sign in first.")
        try:
            claims = verify(credentials.credentials, Request(), audience=project)
        except ValueError:
            raise HTTPException(401, "Please sign in again.") from None
        owner = account_id(claims, project)
        # Only Firebase's signed phone claim can designate the SMS recipient.
        ref = contacts.document(owner)
        if (ref.get().to_dict() or {}).get("phone") != claims["phone_number"]:
            ref.set({"phone": claims["phone_number"]})
        return families.document(owner)

    families = db.collection("sangi_families")
    contacts = db.collection("sangi_family_alert_contacts")
    register_signin_route(app, families, lookup_phone or phone_directory(project))
    invites = db.collection("sangi_family_invites")
    devices = db.collection("sangi_family_devices")

    def invitation(code):
        return invites.document(hashlib.sha256(code.encode()).hexdigest())

    @app.get("/v1/family/config")
    def config():
        return {"projectId": project, "apiKey": os.getenv("SANGI_FIREBASE_WEB_API_KEY", ""),
                "authDomain": f"{project}.firebaseapp.com"}

    @app.post("/v1/family/profile")
    def signup(body: Profile, family=Depends(account)):
        from google.api_core.exceptions import AlreadyExists
        try:
            family.create(body.model_dump())
        except AlreadyExists:
            pass
        return family.get().to_dict()

    @app.put("/v1/family/profile")
    def profile(body: Profile, family=Depends(account)):
        family.set(body.model_dump())
        return {"saved": True}

    @app.get("/v1/family")
    def overview(start: int = Query(ge=0), end: int = Query(gt=0), family=Depends(account)):
        if not 0 < end - start <= 26 * 3600:
            raise HTTPException(400, "Choose one day.")
        members = []
        events = []
        for member in family.collection("members").stream():
            data = member.to_dict()
            members.append({"id": member.id, **data})
            query = member.reference.collection("activity").where("at", ">=", start).where("at", "<", end)
            for row in query.stream():
                event = row.to_dict()
                entry = ACTIONS.get(event.get("action"))
                if entry:
                    event["title"] = entry[2]
                    rule = RULES.get(event.get("fraud_signal"))
                    if rule and event.get("action") in {"whatsapp_fraud", "sms_fraud"}:
                        event["title"] += ". " + rule["reason"]
                events.append({"member": member.id, **event})
        return {"profile": family.get().to_dict(), "members": members,
                "events": sorted(events, key=lambda row: row["at"], reverse=True)}

    @app.post("/v1/family/members", status_code=201)
    def add(body: Member, family=Depends(account)):
        if not family.get().exists:
            raise HTTPException(409, "Complete your profile first.")
        member = family.collection("members").document()
        code = "".join(secrets.choice("ABCDEFGHJKLMNPQRSTUVWXYZ23456789") for _ in range(12))
        batch = db.batch()
        batch.create(member, {**body.model_dump(), "status": "pending", "code": code})
        batch.create(invitation(code), {"family": family.id, "member": member.id})
        batch.commit()
        return {"id": member.id, "code": code}

    def resolve(tx, body):
        ref = invitation(body.code)
        item = ref.get(transaction=tx)
        if not item.exists:
            raise HTTPException(404, "This pairing code is invalid or already used.")
        data = item.to_dict()
        family = families.document(data["family"])
        member = family.collection("members").document(data["member"])
        return ref, family, member

    @app.post("/v1/family/invitation")
    def preview(body: Invite, device=Depends(device_owner)):
        _, family, member = resolve(None, body)
        return {"family": family.get().get("name"), "member": member.get().get("name")}

    @app.get("/v1/family/device")
    def current(device=Depends(device_owner)):
        return devices.document(device).get().to_dict() or {}

    @app.post("/v1/family/device")
    def pair(body: Invite, device=Depends(device_owner)):
        @firestore.transactional
        def claim(tx):
            link = devices.document(device)
            if link.get(transaction=tx).exists:
                raise HTTPException(409, "This phone is already connected.")
            ref, family, member = resolve(tx, body)
            name = family.get(transaction=tx).get("name")
            # The single-use dashboard invitation also activates this installation.
            tester = db.collection("sangi_testers").document(device)
            if not tester.get(transaction=tx).exists:
                tx.create(tester, {"activated": firestore.SERVER_TIMESTAMP})
            tx.create(link, {"family": family.id, "member": member.id, "name": name})
            tx.update(member, {"status": "connected", "code": firestore.DELETE_FIELD})
            tx.delete(ref)
            return {"member": member.id, "name": name}
        return claim(db.transaction())

    @app.delete("/v1/family/device")
    def unlink(device=Depends(device_owner)):
        @firestore.transactional
        def remove(tx):
            link = devices.document(device)
            snapshot = link.get(transaction=tx)
            if snapshot.exists:
                data = snapshot.to_dict()
                member = families.document(data["family"]).collection("members").document(data["member"])
                tx.update(member, {"status": "disconnected"})
                tx.delete(link)
                tx.delete(db.collection("sangi_leases").document(device))
        remove(db.transaction())
        return {"disconnected": True}

    @app.post("/v1/family/activity")
    def record(body: Activity, device=Depends(device_owner)):
        fields = {"at": min(body.at, int(time.time())), "kind": body.kind}
        if body.action is not None:
            entry = ACTIONS.get(body.action)
            if not entry or entry[0] != body.kind:
                raise HTTPException(422, "Unknown journal action for this category.")
            fields.update(action=body.action, app=entry[1], verified=body.verified)
        reason = ""
        if body.fraud_signal is not None:
            rule = RULES.get(body.fraud_signal)
            if body.action not in {"whatsapp_fraud", "sms_fraud"} or not rule or rule["level"] != "high_risk":
                raise HTTPException(422, "Unknown fraud alert category.")
            reason = rule["reason"]
            fields["fraud_signal"] = body.fraud_signal

        @firestore.transactional
        def write(tx):
            link = devices.document(device).get(transaction=tx).to_dict()
            if not link or link["member"] != body.member:
                raise HTTPException(409, "Family connection changed.")
            member = families.document(link["family"]).collection("members").document(link["member"])
            event = member.collection("activity").document(str(body.id))
            existing = event.get(transaction=tx).to_dict()
            if existing and existing.get("action") != body.action:
                raise HTTPException(409, "Activity ID is already in use.")
            if body.action == "sms_fraud":
                if not reason:
                    raise HTTPException(422, "A high-risk indicator is required.")
                if existing and existing.get("fraud_signal") != body.fraud_signal:
                    raise HTTPException(409, "Alert category already recorded.")
                phone = (contacts.document(link["family"]).get(transaction=tx).to_dict() or {}).get("phone")
                if not existing:
                    tx.create(event, fields)
                if not phone:
                    return False
                return {"saved": True, "to": phone, "reason": reason}
            if body.action != "whatsapp_fraud":
                if not existing:
                    tx.create(event, fields)
                return True
            if existing and existing.get("sms") == "queued":
                return True
            phone = (contacts.document(link["family"]).get(transaction=tx).to_dict() or {}).get("phone")
            if phone:
                key = hashlib.sha256(event.path.encode()).hexdigest()
                outbox = db.collection("sangi_family_sms").document(key)
                alert = "Sangi flagged a likely WhatsApp scam on your family member's phone."
                body_text = " ".join(filter(None, (alert, reason, "Please check in with them.")))
                tx.create(outbox, {"to": phone, "body": body_text})
            tx.set(event, {**fields, "sms": "queued" if phone else "awaiting_registered_number"})
            return bool(phone)
        recorded = write(db.transaction())
        if not recorded:
            # The activity is already visible. WorkManager retries the same ID after sign-in.
            raise HTTPException(503, "Family alert is waiting for the registered phone.")
        return recorded if isinstance(recorded, dict) else {"saved": True}

    site = Path(__file__).parent / "dashboard" / "dist"
    if site.is_dir():
        app.mount("/family", StaticFiles(directory=site, html=True), name="family")
