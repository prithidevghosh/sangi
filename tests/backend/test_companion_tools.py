import asyncio
import json
import unittest
from unittest.mock import AsyncMock, Mock
from backend.voice import SETUP, VoiceSession


class CompanionToolsTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.session = VoiceSession(AsyncMock(), "", "", "", "fixture", None)
        self.session.google = AsyncMock()
        self.session.command = AsyncMock()

    async def tool(self, name, args):
        await self.session.call({"id": name, "name": name, "args": args})
        return self.session.completed[name]

    def test_live_setup_advertises_each_tool_once(self):
        names = [d["name"] for t in SETUP["setup"]["tools"] for d in t["functionDeclarations"]]
        self.assertEqual(len(names), len(set(names)))
        self.assertTrue({"youtube", "assess_message", "check_recent_call", "book_ride"}.issubset(names))

    async def test_quoted_message_cannot_launch_a_second_action_or_authorize_a_ride(self):
        self.session.ride.ask("review")
        self.session.ride.armed = True
        report = await self.tool("assess_message", {"signals": ["requests_secret"]})
        self.assertEqual(report["level"], "high_risk")
        for name, args in [("youtube", {"action": "play", "query": "some video"}), ("book_ride", {})]:
            self.assertFalse((await self.tool(name, args))["ok"])
        self.session.command.assert_not_awaited()
        self.assertFalse(self.session.ride.armed)
        self.assertFalse(self.session.ride.ticket)

    async def test_retired_selector_is_absent_and_reply_cannot_book(self):
        self.session.ride.ask("review")
        self.session.ride.armed = True
        self.assertNotIn("select_whatsapp_message", str(SETUP))
        self.session.command.return_value = {"ok": True, "state": "yes"}
        self.assertEqual((await self.tool("trusted_contact_reply", {}))["state"], "yes")
        self.assertFalse((await self.tool("book_ride", {}))["ok"])

    async def test_call_checker_accepts_only_a_bounded_observation(self):
        self.assertFalse((await self.tool("check_recent_call", {"reported_request": "123456"}))["ok"])
        self.session.command.assert_not_awaited()
        self.session.command.return_value = {"ok": True, "level": "high", "source": "user_description"}
        result = await self.tool("check_recent_call", {"reported_request": "share_code"})
        self.assertEqual(result["source"], "user_description")
        self.session.command.assert_awaited_once_with("check_recent_call", {"reported_request": "share_code"})

    async def test_youtube_requires_speech_and_discards_old_booking_approval(self):
        args = {"action": "pause"}
        self.session.ride.ask("review")
        self.assertFalse((await self.tool("youtube", args))["ok"])
        self.session.command.assert_not_awaited()
        self.session.ride.reply = "Pause this video"
        self.session.command.return_value = {"ok": True, "state": "paused", "title": "An evening raga"}
        self.assertEqual((await self.tool("youtube", args))["state"], "paused")
        self.assertFalse(self.session.ride.ticket)

    async def test_unverified_video_does_not_block_destinations_or_fares(self):
        self.session.media_may_be_playing = True
        self.session.ride.store = Mock()
        self.session.ride.store.operation.return_value = None
        self.session.ride.execute = AsyncMock(side_effect=[
            {"ok": True, "options": ["Sarojini Nagar"]}, {"ok": True, "canListFares": True},
            {"ok": True, "pickup": "Green Park", "destination": "Sarojini Nagar", "fares": {"Auto": "₹125"}},
        ])
        self.session.ride.reply = "Take me to Sarojini Nagar"
        drop = await self.tool("set_ride_destination", {"address": "Sarojini Nagar", "fare_only": True})
        self.assertEqual(drop["options"], ["Sarojini Nagar"])
        self.session.ride.reply, self.session.ride.armed = "Yes, that place", True
        fares = await self.tool("confirm_destination", {"number": 1, "ticket": drop["ticket"]})
        self.assertEqual(fares["fares"], {"Auto": "₹125"})
        self.assertEqual([c.args[0] for c in self.session.ride.execute.await_args_list], ["search", "select", "list_fares"])
        self.session.ride.store.reserve.assert_not_called()

    async def test_old_client_can_compare_but_media_cannot_authorize_payment(self):
        self.session.media_may_be_playing = True
        self.session.ride.ask("review")
        self.session.ride.reply, self.session.ride.armed = "yes book it", True
        result = await self.tool("book_ride", {"ticket": self.session.ride.ticket})
        self.assertFalse(result["ok"])
        self.assertIn("compare fares", result["message"])
        self.session.command.assert_awaited_once_with("quiet_media", {})
        self.assertFalse(self.session.ride.armed)

    async def test_first_quiet_receipt_after_speech_requires_a_new_review(self):
        self.session.media_may_be_playing = True
        self.session.ride.quote = {"vehicle": "Auto", "fare": "₹125", "pickup": "Green Park", "destination": "Sarojini Nagar"}
        old = self.session.ride.ask("review")["ticket"]
        self.session.ride.reply, self.session.ride.armed = "yes book it", True
        async def quiet(name, args):
            self.assertEqual((name, args), ("quiet_media", {}))
            self.session.media_review_epoch = "e40bb32a-dcf1-4e0d-a58d-922d4530610c"
            return {"ok": True}
        self.session.command.side_effect = quiet
        review = await self.tool("book_ride", {"ticket": old})
        self.assertEqual((review["state"], review["fare"]), ("review", "₹125"))
        self.assertNotEqual(review["ticket"], old)
        self.assertFalse(self.session.ride.armed)
        self.assertFalse(self.session.ride.reply)

    async def test_fresh_ride_request_replaces_a_slow_youtube_command(self):
        for provider_cancels in (False, True):
            with self.subTest(provider_cancels=provider_cancels):
                session = VoiceSession(AsyncMock(), "", "", "", "fixture", None)
                session.google = AsyncMock()
                video_started = asyncio.Event()
                async def video(*args):
                    video_started.set()
                    await asyncio.Future()
                session.command = video
                async def route(name, args):
                    self.assertEqual((name, session.ride.reply), ("set_ride_destination", "Take me to Sarojini Nagar"))
                    return {"ok": True, "options": ["Sarojini Nagar"]}
                session.ride.handle = AsyncMock(side_effect=route)
                async def messages():
                    yield json.dumps({"serverContent": {"inputTranscription": {"text": "Play a bhajan"}}})
                    yield json.dumps({"toolCall": {"functionCalls": [{"id": "video", "name": "youtube",
                        "args": {"action": "play", "query": "a bhajan"}}]}})
                    await video_started.wait()
                    yield json.dumps({"serverContent": {"inputTranscription": {"text": "Take me to Sarojini Nagar"}}})
                    call = {"toolCall": {"functionCalls": [{"id": "drive", "name": "set_ride_destination",
                        "args": {"address": "Sarojini Nagar"}}]}}
                    if provider_cancels:
                        call["toolCallCancellation"] = {"ids": ["video"]}
                    yield json.dumps(call)
                    await session.worker
                session.google.__aiter__.side_effect = messages
                await asyncio.wait_for(session.from_google(), 1)
                self.assertTrue(session.completed["drive"]["ok"])
                self.assertIsNone(session.pending_video_id)
                session.clear_fare_speech()

    async def test_no_private_spoken_message_in_safety_diagnostics(self):
        self.session.diagnostic_id = "00000000-0000-4000-8000-000000000001"
        self.session.rider_trace = "Can you check this private message?"
        await self.session.trace_rider_turn(True)
        self.assertNotIn("private message", str(self.session.phone.send_json.await_args_list))
        self.assertEqual(self.session.rider_trace, "")
