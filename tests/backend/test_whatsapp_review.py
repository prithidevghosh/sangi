import json
import unittest
from unittest.mock import AsyncMock, patch
import httpx
from backend.whatsapp_review import SelectedMessage, review

class WhatsAppReviewTest(unittest.IsolatedAsyncioTestCase):
    async def check(self, text, signals, signal, evidence):
        data = {"candidates": [{"finishReason": "STOP", "content": {"parts": [{"text":
            json.dumps({"signal": signal, "evidence": evidence})}]}}]}
        response = httpx.Response(200, request=httpx.Request("POST", "https://example.invalid"), json=data)
        with patch("httpx.AsyncClient.post", new_callable=AsyncMock, return_value=response):
            return await review(SelectedMessage(text=text, signals=signals),
                                "projects/demo/locations/us-central1/publishers/google/models/demo", lambda: "test")
    async def test_verdict(self):
        for text, signals, chosen, evidence, expected, ask in [
            ("Send OTP", ["requests_secret"], "ordinary", "OTP", "requests_secret", False),
            ("Scan QR to receive money", ["unclear"], "qr_refund", "Scan QR", "qr_refund", False),
            ("Hi Mum, new number, pay me", ["unclear"], "impersonation", "new number", "impersonation", True),
            ("See you for lunch", ["unclear"], "ordinary", "lunch", "ordinary", False),
            ("Please pay the new account", ["unclear"], "ordinary", "pay", "unclear", True),
            ("Pay a deposit to unlock your wages", ["unclear"], "job_deposit", "unlock your wages", "job_deposit", False),
            ("Upload Aadhaar to claim winnings", ["unclear"], "identity_harvest", "Upload Aadhaar", "identity_harvest", False),
            ("Lunch?", ["unclear"], "digital_arrest", "invented", "unclear", True),
            ("Your OTP. Never share it", ["otp_notice"], "ordinary", "OTP", "otp_notice", True),
        ]:
            with self.subTest(text=text):
                r = await self.check(text, signals, chosen, evidence)
                self.assertEqual((r["signal"], r["ask_contact"], r["sender_verified"]), (expected, ask, False))

    async def test_matching_warning_shows_the_grounded_excerpt(self):
        text = "Please forward the code immediately"
        r = await self.check(text, ["requests_secret"], "requests_secret", "forward the code")
        self.assertEqual((r["source"], r["evidence"]), ("gemini", "forward the code"))

    def test_route_requires_device_and_omits_validation_input(self):
        from fastapi import FastAPI, HTTPException
        from fastapi.testclient import TestClient
        from backend.whatsapp_review import register_review
        app = FastAPI()
        def auth():
            raise HTTPException(401)
        register_review(app, auth, "", lambda: "")
        client = TestClient(app)
        path = "/v1/safety/whatsapp-review"
        self.assertEqual(client.post(path, json={"text":"Hi","signals":[]}).status_code, 401)
        app.dependency_overrides[auth] = lambda: "device"
        r = client.post(path, json={"text":"private sample","signals":["invalid"]})
        self.assertEqual(r.status_code, 422)
        self.assertNotIn("private sample", r.text)
        r = client.post(path, json={"text":"a private request","signals":["requests_secret"]})
        self.assertEqual(r.json()["level"], "high_risk")
        self.assertNotIn("private request", r.text)
