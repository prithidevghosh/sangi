import base64
import io
import json
import unittest
import wave
from unittest.mock import AsyncMock, MagicMock, patch

from backend import sms_voice
from backend.voice import SETUP


class SmsVoiceTests(unittest.IsolatedAsyncioTestCase):
    async def playback(self, transcript):
        socket = MagicMock()
        socket.send = AsyncMock()
        socket.recv = AsyncMock(return_value='{"setupComplete":{}}')
        pcm = bytes(4800)
        socket.__aiter__.return_value = [json.dumps({"serverContent": {
            "modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm;rate=24000",
                                                     "data": base64.b64encode(pcm).decode()}}]},
            "outputTranscription": {"text": transcript}, "turnComplete": True}})]
        connection = MagicMock()
        connection.__aenter__.return_value = socket
        with patch.object(sms_voice, "connect", return_value=connection):
            result = await sms_voice.render("wss://localhost", "sangi-live-model", "test")
        setup = json.loads(socket.send.await_args_list[0].args[0])["setup"]
        self.assertEqual(setup["generationConfig"], SETUP["setup"]["generationConfig"])
        self.assertEqual(setup["model"], "sangi-live-model")
        self.assertNotIn("tools", setup)
        return result, pcm

    async def test_uses_companion_voice_and_preserves_playable_audio(self):
        result, pcm = await self.playback(sms_voice.WARNING)
        with wave.open(io.BytesIO(result)) as audio:
            self.assertEqual(audio.getframerate(), 24000)
            self.assertEqual(audio.readframes(audio.getnframes()), pcm)

    async def test_unexpected_words_are_never_played(self):
        with self.assertRaises(ValueError):
            await self.playback("Thank you for letting me know.")
