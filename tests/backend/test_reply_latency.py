import asyncio
import json
import tempfile
from pathlib import Path
import unittest
from unittest.mock import AsyncMock, patch

from backend.store import BookingStore
from backend.voice import VoiceSession


class ReplyLatencyTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.session = VoiceSession(AsyncMock(), "", "", "", "fixture", None)
        self.session.google = AsyncMock()
        self.session.inspect_speech = AsyncMock(return_value=(False, "none"))

    async def stream(self, *content):
        self.session.google.__aiter__.return_value = [json.dumps({"serverContent": x}) for x in content]
        await self.session.from_google()

    def frames(self):
        return [c.args[0] for c in self.session.phone.send_json.await_args_list if c.args[0]["type"] == "audio"]

    async def test_hindi_greeting_plays_first_chunk_before_turn_complete(self):
        await self.stream({"inputTranscription": {"text": "संगी कैसी हो?"}},
                          {"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "AAA="}}]}})
        self.assertEqual(len(self.frames()), 1)
        self.session.inspect_speech.assert_not_awaited()
        self.assertFalse(self.session.ride.armed)

    async def test_other_languages_can_stream_after_conversation_intent(self):
        self.session.ride.reply = "Explícame el arco iris"
        self.assertTrue((await self.session.begin_reply({"kind": "chat", "language": "es"}))["ok"])
        await self.stream({"turnComplete": True})  # tool bookkeeping may end before the spoken reply
        await self.stream({"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "AAA="}}]}})
        self.assertEqual(len(self.frames()), 1)

    async def test_reopened_session_streams_chat_and_preserves_the_booking_interlock(self):
        with tempfile.TemporaryDirectory() as directory:
            store = BookingStore(Path(directory) / "rides.db")
            store.reserve("fixture", "previous-submission")
            session = VoiceSession(self.session.phone, "", "", "fixture-model", "fixture", store)
            frame = {"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "AAA="}}]}}
            def content(**parts):
                return json.dumps({"serverContent": parts})

            async def packets():
                yield content(inputTranscription={"text": "Hallo Sangi."})
                yield content(**frame)
                self.assertEqual(len(self.frames()), 1)
                yield content(turnComplete=True)
                yield content(inputTranscription={"text": "তুমি কি করছো?"})
                yield json.dumps({"toolCall": {"functionCalls": [{"id": "reply", "name": "begin_reply",
                                  "args": {"kind": "chat", "language": "bn"}}]}})
                await session.worker
                yield content(**frame)
                self.assertEqual(len(self.frames()), 2)
                self.assertFalse(session.audio_buffer)
                yield content(turnComplete=True)
                yield content(inputTranscription={"text": "Is my ride booked?"})
                yield json.dumps({"toolCall": {"functionCalls": [{"id": "status-as-chat", "name": "begin_reply",
                                  "args": {"kind": "chat", "language": "en"}}]}})
                await session.worker
                yield content(**frame)
                self.assertEqual(len(self.frames()), 2)
                self.assertTrue(session.audio_buffer)
                self.assertFalse(session.ride.armed)
                self.assertFalse(store.reserve("fixture", "duplicate-submission"))

            with patch("backend.voice.connect") as connect:
                provider = AsyncMock()
                provider.__aiter__.side_effect = packets
                connect.return_value.__aenter__.return_value = provider
                with patch.object(session, "from_phone", asyncio.Event().wait):
                    await session.run()

    async def test_past_action_or_sensitive_status_cannot_enable_chat(self):
        self.session.ride.reply = "Is the booking pending?"
        await self.session.begin_reply({"kind": "chat"})
        self.assertFalse(self.session.chat_stream)
        self.session.action_context = True
        await self.stream({"inputTranscription": {"text": "hello"}},
                          {"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "AAA="}}]}})
        self.assertFalse(self.frames())
        self.assertTrue(self.session.audio_buffer)

    def test_greeting_with_misheard_name_is_still_a_whole_greeting(self):
        from backend.reply_mode import is_greeting
        self.assertTrue(is_greeting("संगीत कैसी हो?"))
        self.assertTrue(is_greeting("Hello, Sandy."))
        self.assertTrue(is_greeting("হ্যালো সঙ্গী।"))
        self.assertFalse(is_greeting("Hello, is my ride booked?"))
        self.assertFalse(is_greeting("Hello, Uber?"))
        self.assertFalse(is_greeting("संगी कैसी हो? मेरी राइड बुक करो।"))

    async def test_exact_missing_destination_request_works_if_provider_skips_routing(self):
        await self.stream({"inputTranscription": {"text": "Uber एक राइड बुक कर दोगे?"}},
                          {"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "AAA="}}]}})
        self.assertTrue(self.frames())
        self.assertEqual(self.frames()[0]["data"], "AAA=")
        self.assertFalse(self.session.ride.armed)
        self.assertFalse(self.session.audio_buffer)
        from backend.reply_mode import generic_ride_language
        self.assertIsNone(generic_ride_language("Can you book an Uber to Mumbai airport?"))
        self.assertIsNone(generic_ride_language("Do not book an Uber"))
        self.assertIsNone(generic_ride_language("क्या मेरी राइड बुक हो गई?"))

    async def test_model_can_route_and_check_a_message_in_one_batch(self):
        self.session.google.__aiter__.return_value = [json.dumps({"toolCall": {"functionCalls": [
            {"id": "route", "name": "begin_reply", "args": {"kind": "chat", "language": "en"}},
            {"id": "safety", "name": "assess_message", "args": {"signals": ["requests_secret"]}},
        ]}})]
        await self.session.from_google()
        await self.session.worker
        self.assertEqual(self.session.completed["safety"]["level"], "high_risk")
        self.assertFalse(self.session.chat_stream)
        self.session.clear_fare_speech()

    async def test_city_question_cannot_replace_a_paid_review(self):
        self.session.ride.ask("review")
        self.session.ride.reply = "Airport"
        await self.session.begin_reply({"kind": "ask_city", "language": "en"})
        self.assertFalse(self.frames())
        self.assertFalse(self.session.ride.armed)

    async def test_question_streams_audio_from_the_same_live_session_without_authorizing_booking(self):
        self.session.ride.reply = "राइड बुक कर दोगे?"
        self.assertTrue((await self.session.begin_reply({"kind": "ask_destination", "language": "hi-IN"}))["ok"])
        self.assertFalse(self.frames())
        await self.stream({"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "AAA="}}]},
                           "turnComplete": True})
        self.assertEqual([f["data"] for f in self.frames()], ["AAA="])
        self.session.inspect_speech.assert_not_awaited()
        self.assertFalse(self.session.ride.armed)
        self.assertFalse(self.session.ride.ticket)
        await self.stream({"inputTranscription": {"text": "Airport"}})
        self.assertFalse(self.session.live_question)
        self.assertEqual(self.session.ride.reply, "Airport")

    async def test_request_requires_live_audio_and_does_not_imply_assignment(self):
        session = self.session
        result = {"ok": True, "state": "searching_driver"}
        session.evidence.observe("submit", result)
        session.ride.handle = AsyncMock(return_value=result.copy())
        await session.call({"id": "book", "name": "book_ride", "args": {"reply_language": "hi"}})
        self.assertFalse(self.frames())
        await self.stream({"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "AAA="}}]},
                           "outputTranscription": {"text": "Your booking number is 20."}, "generationComplete": True})
        await session.delivery
        self.assertEqual(session.inspect_speech.await_args.args[-1]["booking_status"], "searching_driver")
        self.assertFalse(self.frames())
        self.assertFalse(session.ride.armed)
        session.trip_watch.cancel()
        session.cancel_repair_timer()

    async def test_routine_fares_stream_on_first_frame_with_the_current_language(self):
        self.session.ride.ask("choose_vehicle")
        self.session.ride_language = "hi"
        result = {"ok": True, "state": "choose_vehicle", "fares": {"Bike Saver": "₹141.41"}}
        self.session.evidence.observe("list_fares", result)
        await self.session.respond("lookup", "list_ride_fares", result)
        delivered = json.loads(self.session.google.send.await_args.args[0])["toolResponse"]["functionResponses"][0]
        self.assertEqual(delivered["response"]["response_language"], "hi")
        await self.stream({"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "AAA="}}]}})
        self.assertEqual(len(self.frames()), 1)
        self.assertTrue(self.session.ride.armed)  # only the non-paying vehicle choice
        await self.stream({"turnComplete": True})
        self.session.inspect_speech.assert_not_awaited()
        self.assertIsNone(self.session.routine_version)

    async def test_price_comparison_cannot_enable_streaming_for_a_payment_or_booking_result(self):
        for state, tool in [("review", "choose_ride_vehicle"), ("final_pickup", "confirm_pickup"),
                            ("idle", "book_ride"), ("idle", "ride_status")]:
            self.session.ride.ask(state)
            await self.session.respond("step", tool, {"ok": True, "state": state})
            self.assertIsNone(self.session.routine_version)
        self.session.ride.ask("fare_lookup")
        self.session.evidence.observe("submit", {"ok": False})
        await self.session.respond("stale", "confirm_destination", {"ok": False, "state": "UNCERTAIN"})
        self.assertIsNone(self.session.routine_version)
        self.session.clear_fare_speech()

    async def test_waiting_for_device_fares_does_not_play_or_audit_model_filler(self):
        self.session.ride.state = "fare_lookup"
        self.session.pending["lookup"] = object()
        await self.stream({"outputTranscription": {"text": "Just a moment."},
                           "modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "AAA="}}]},
                           "turnComplete": True})
        self.assertFalse(self.frames())
        self.assertIsNone(self.session.delivery)
        self.session.inspect_speech.assert_not_awaited()

    async def test_confirmed_youtube_selection_speaks_once_before_the_model_replies(self):
        self.session.ride.reply = "First wala play kar"
        self.session.diagnostic_id = "00000000-0000-4000-8000-000000000001"
        receipt = {"ok": True, "state": "playing", "title": "Evening song"}
        async def confirm(action, args):
            self.assertEqual((action, args), ("youtube", {"action": "choose", "number": 1}))
            self.assertFalse(self.frames())
            self.session.evidence.observe(action, receipt)
            return receipt
        self.session.command = confirm
        await self.session.call({"id": "choice", "name": "youtube", "args": {
            "action": "choose", "number": 1, "reply_language": "hi-IN"}})
        self.assertTrue(self.session.completed["choice"]["spoken"])
        count = len(self.frames())
        self.assertGreater(count, 0)
        self.assertIsNone(self.session.fare_speech)
        self.assertFalse(self.session.ride.armed)
        await self.stream({"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "AAA="}}]},
                           "turnComplete": True})
        self.assertEqual(len(self.frames()), count)
        self.session.inspect_speech.assert_not_awaited()
        await self.stream({"inputTranscription": {"text": "Book an Uber"}})
        self.assertFalse(self.session.receipt_spoken)
        self.assertEqual(self.session.ride.reply, "Book an Uber")

    async def test_youtube_receipt_requires_matching_evidence_intent_and_language(self):
        args = {"action": "play", "reply_language": "en"}
        result = {"ok": True, "state": "playing", "title": "Evening song"}
        for action, changes in [("status", {}), ("youtube", {"ok": False}),
                                ("youtube", {"state": "video_opened"}), ("youtube", {"state": "ad_before_video"}),
                                ("youtube", {"title": "Different song"})]:
            self.session.evidence.observe(action, {**result, **changes})
            self.assertFalse(await self.session.speak_playback(args, result))
        self.session.evidence.observe("youtube", result)
        for changed in [{"needs_details": True}, {"reply_language": "te"}, {"action": "status"}, {"action": "pause"}]:
            self.assertFalse(await self.session.speak_playback({**args, **changed}, result))
        self.assertFalse(self.frames())
        for action, state, lang in [("resume", "playing", "en"), ("pause", "paused", "bn")]:
            observed = {**result, "state": state}
            self.session.evidence.observe("youtube", observed)
            self.assertTrue(await self.session.speak_playback({"action": action, "reply_language": lang}, observed))

    async def test_new_speech_during_youtube_loading_preserves_the_new_request(self):
        self.session.ride.reply = "Play some music"
        async def confirm(action, args):
            self.session.last_input_at += 1
            self.session.ride.reply = "Take me to the airport"
            result = {"ok": True, "state": "playing", "title": "A song"}
            self.session.evidence.observe(action, result)
            return result
        self.session.command = confirm
        await self.session.call({"id": "play", "name": "youtube", "args": {
            "action": "play", "query": "some music", "reply_language": "en"}})
        self.assertFalse(self.session.completed["play"].get("spoken"))
        self.assertFalse(self.frames())
        self.assertEqual(self.session.ride.reply, "Take me to the airport")
        self.session.clear_fare_speech()

    async def test_new_ride_after_failed_video_can_ask_for_the_destination_immediately(self):
        self.session.action_context = True
        self.session.evidence.tool_result("youtube", {"ok": False, "state": "youtube_unverified"})
        self.session.ride.reply = "एक Uber राइड बुक कर दो"
        await self.session.begin_reply({"kind": "ask_destination", "language": "hi"})
        self.assertFalse(self.frames())
        await self.stream({"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "AAA="}}]}})
        self.assertEqual(self.frames()[0]["data"], "AAA=")
        self.assertFalse(self.session.chat_stream)
        self.assertFalse(self.session.ride.armed)
        self.session.inspect_speech.assert_not_awaited()

    async def test_driver_watcher_reads_immediately_after_acknowledgement(self):
        import asyncio
        self.session.speech_complete.set()
        self.session.command = AsyncMock(return_value={"ok": True, "state": "driver_assigned",
            "details": {"driver": "Asha", "car": "Swift", "plate": "KA 01 AB 2345", "eta": "4 minutes"}})
        self.session.receipt_spoken = True
        await asyncio.wait_for(self.session.watch_driver({"ok": True, "state": "searching_driver"}), 0.5)
        self.session.command.assert_awaited_once_with("status", {})
        self.assertFalse(self.session.receipt_spoken)
        self.assertFalse(self.frames())  # The dynamic driver details still go through speech verification.

    async def test_assignment_uses_the_same_live_audio_once_before_playback_clock_finishes(self):
        session = self.session
        result = {"ok": True, "state": "driver_assigned", "details": {"driver": "Asha"}}
        session.evidence.observe("status", result)
        session.evidence.tool_result("ride_status", result)
        session.inspect_speech.return_value = (True, "none")
        await self.stream({"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "QUI="}}]},
                           "outputTranscription": {"text": "Asha accepted."}, "generationComplete": True})
        await session.delivery
        self.assertEqual([f["data"] for f in self.frames()], ["QUI="])
        await self.stream({"turnComplete": True})
        self.assertEqual(len(self.frames()), 1)
        self.assertEqual(session.inspect_speech.await_args.args[-1]["booking_status"], "driver_assigned")
        self.assertFalse(session.ride.armed)

    async def test_exact_hindi_paise_survive_an_interrupted_auto_review(self):
        from backend.fare_words import fare_readback
        session = self.session
        session.ride_language = "hi-IN"
        session.ride.ask("review")
        session.ride.quote = {"vehicle": "Auto", "fare": "₹384.48"}
        self.assertTrue(session.ride.approves_payment("book_ride", "haan auto book kar do"))
        self.assertFalse(session.ride.approves_payment("book_ride", "haan auto book kar do kya"))
        for ok in (True, False):
            await session.respond("retry", "book_ride", {"ok": ok, "state": "review", "fare": "₹384.48"})
            data = json.loads(session.google.send.await_args.args[0])["toolResponse"]["functionResponses"][0]["response"]
            self.assertEqual(data["fare_readback"]["rupees_words"], "तीन सौ चौरासी")
            self.assertEqual(data["fare_readback"]["paise_words"], "अड़तालीस")
            self.assertFalse(session.ride.armed)
        self.assertEqual(fare_readback("₹384.4", "hi")["paise"], 40)
        self.assertEqual(fare_readback("₹1,384.04", "xx")["paise_digits"], ["0", "4"])
        self.assertEqual(fare_readback("₹384", "en")["paise"], 0)
        session.clear_fare_speech()

    async def test_fare_list_supplies_each_price_in_words_without_another_model_call(self):
        session = self.session
        session.ride_language = "hi"
        session.ride.state = "choose_vehicle"
        fares = {"Auto": "₹384.48", "UberXL": "₹563.12"}
        await session.respond("menu", "list_ride_fares", {"ok": True, "state": "choose_vehicle", "fares": fares})
        session.google.send.assert_awaited_once()
        menu = json.loads(session.google.send.await_args.args[0])["toolResponse"]["functionResponses"][0]["response"]
        self.assertEqual(menu["fare_readbacks"]["Auto"]["paise_words"], "अड़तालीस")
        self.assertEqual(menu["fare_readbacks"]["UberXL"]["paise_words"], "बारह")
        self.assertEqual(session.routine_version, session.evidence.version)
        session.clear_fare_speech()
