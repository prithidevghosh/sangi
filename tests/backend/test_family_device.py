"""Exercise the pilot's real Firestore transactions against an isolated local emulator."""
import os
import secrets
import unittest
from unittest.mock import patch
from uuid import uuid4


@unittest.skipUnless(os.getenv("FIRESTORE_EMULATOR_HOST", "").startswith("127.0.0.1:"), "requires local Firestore emulator")
class FamilyDeviceAccess(unittest.TestCase):
    def test_invite_activates_phone_and_membership_controls_voice(self):
        from fastapi.testclient import TestClient
        from google.cloud import firestore
        with patch.dict(os.environ, GOOGLE_CLOUD_PROJECT="demo-sangi"):
            from backend import pilot
        db = pilot.db
        family = db.collection("sangi_families").document()
        family.set({"name": "Test family"})
        member = family.collection("members").document()
        code = "".join(secrets.choice("ABCDEFGHJKLMNPQRSTUVWXYZ23456789") for _ in range(12))
        member.set({"name": "Test elder", "status": "pending", "code": code})
        db.collection("sangi_family_invites").document(pilot.digest(code)).set({"family": family.id, "member": member.id})
        token = secrets.token_urlsafe(32)
        device = pilot.digest(token)
        client = TestClient(pilot.app, headers={"Authorization": "Bearer " + token})
        another = TestClient(pilot.app, headers={"Authorization": "Bearer " + secrets.token_urlsafe(32)})
        # A previously activated pilot phone also needs a family.
        self.assertEqual(client.post("/v1/voice/sessions").status_code, 401)
        db.collection("sangi_testers").document(device).set({"activated": firestore.SERVER_TIMESTAMP})
        self.assertEqual(client.post("/v1/voice/sessions").status_code, 403)
        db.collection("sangi_testers").document(device).delete()
        self.assertEqual(client.post("/v1/family/invitation", json={"code": code}).json()["member"], "Test elder")
        self.assertEqual(client.post("/v1/family/device", json={"code": code}).json()["member"], member.id)
        self.assertEqual(another.post("/v1/family/device", json={"code": code}).status_code, 404)
        self.assertEqual(client.post("/v1/voice/sessions").status_code, 201)
        event = {"kind":"ride", "action":"ride_assigned", "at":123, "id":str(uuid4()), "member":member.id}
        event["details"] = {"pickup": "Central Station", "destination": "City Hospital", "fare": "₹125"}
        for _ in range(2):
            self.assertEqual(client.post("/v1/family/activity", json=event).status_code, 200)
        self.assertEqual(another.post("/v1/family/activity", json=event).status_code, 409)
        rows = list(member.collection("activity").stream())
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0].to_dict()["details"], event["details"])
        self.assertEqual(client.post("/v1/family/activity", json={**event, "details": {"pin": "1234"}}).status_code, 422)
        self.assertEqual(rows[0].to_dict()["app"], "Uber")
        self.assertEqual(rows[0].to_dict()["action"], "ride_assigned")
        self.assertEqual(client.post("/v1/family/activity", json={**event, "action":"message_check"}).status_code, 422)
        event.pop("details")
        fraud = {**event, "id": str(uuid4()), "kind": "message", "action": "whatsapp_fraud",
                 "fraud_signal": "requests_secret"}
        self.assertEqual(another.post("/v1/family/activity", json=fraud).status_code, 409)
        self.assertEqual(client.post("/v1/family/activity", json=fraud).status_code, 503)
        alert = member.collection("activity").document(fraud["id"])
        self.assertEqual(alert.get().get("sms"), "awaiting_registered_number")
        db.collection("sangi_family_alert_contacts").document(family.id).set({"phone": "+919000000000"})
        for _ in range(2):
            self.assertEqual(client.post("/v1/family/activity", json=fraud).status_code, 200)
        self.assertEqual(alert.get().get("sms"), "queued")
        sms = db.collection("sangi_family_sms").document(pilot.digest(alert.path)).get().to_dict()
        self.assertIn("private login or payment code", sms["body"])
        self.assertEqual(client.post("/v1/family/activity", json={**fraud, "fraud_signal": "any text"}).status_code, 422)
        self.assertEqual(sms["to"], "+919000000000")
        self.assertEqual(set(sms), {"to", "body"})
        incoming = {**fraud, "id": str(uuid4()), "action": "sms_fraud"}
        self.assertEqual(another.post("/v1/family/activity", json=incoming).status_code, 409)
        for _ in range(2):
            route = client.post("/v1/family/activity", json=incoming).json()
            self.assertEqual(route["to"], "+919000000000")
            self.assertIn("private login", route["reason"])
        self.assertEqual(member.collection("activity").document(incoming["id"]).get().get("app"), "SMS")
        path = "/v1/family/activity/" + incoming["id"] + "/sms-receipt"
        part = {"member": member.id, "sent": True, "part": 0, "total": 2}
        self.assertEqual(another.post(path, json=part).status_code, 409)
        ref = member.collection("activity").document(incoming["id"])
        for index, status in ((0, "sending"), (0, "sending"), (1, "sent")):
            self.assertEqual(client.post(path, json={**part, "part": index}).status_code, 200)
            self.assertEqual(ref.get().get("sms"), status)
        self.assertEqual(client.delete("/v1/family/device").status_code, 200)
        self.assertFalse(db.collection("sangi_leases").document(device).get().exists)
        self.assertEqual(client.post("/v1/voice/sessions").status_code, 403)
        self.assertEqual(client.post("/v1/family/activity", json=event).status_code, 409)
