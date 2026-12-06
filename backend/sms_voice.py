"""Speak the fixed safety warning with the same Gemini Live model and voice as Sangi."""
import asyncio
import base64
import io
import json
import re
import wave
from pathlib import Path

from fastapi import Depends, HTTPException
from websockets.asyncio.client import connect
from websockets.exceptions import WebSocketException
from google.auth.exceptions import GoogleAuthError

WARNING = "This looks like fraud. Please stop here and keep your codes private."
COMPANION = json.loads(Path(__file__).with_name("gemini_setup.json").read_text())["setup"]


def words(text):
    return re.findall(r"\w+", text.casefold())


async def render(endpoint, model, token):
    setup = {"model": model, "generationConfig": COMPANION["generationConfig"],
             "outputAudioTranscription": {},
             "systemInstruction": {"parts": [{"text":
                 "You are Sangi, the same warm voice companion for an older adult in India. "
                 "Use a calm Indian English accent and the companion's relaxed pace. "
                 f"When a fraud alert arrives, say exactly these words and then stop: {WARNING}"}]}}
    pcm = bytearray()
    transcript = ""
    async with asyncio.timeout(12), connect(endpoint, additional_headers={"Authorization": "Bearer " + token},
                                           proxy=None) as socket:
        await socket.send(json.dumps({"setup": setup}))
        if "setupComplete" not in json.loads(await socket.recv()):
            raise ValueError("Live setup failed")
        await socket.send(json.dumps({"realtimeInput": {"text": "A high-risk SMS has just arrived. Tell me the approved fraud warning now. Read verbatim: " + WARNING}}))
        async for raw in socket:
            content = json.loads(raw).get("serverContent", {})
            transcript += content.get("outputTranscription", {}).get("text", "")
            for part in content.get("modelTurn", {}).get("parts", []):
                audio = part.get("inlineData", {})
                if audio.get("mimeType") == "audio/pcm;rate=24000":
                    pcm.extend(base64.b64decode(audio["data"], validate=True))
            if len(pcm) > 24_000 * 2 * 18:
                raise ValueError("Unexpected warning length")
            if content.get("turnComplete") or (content.get("generationComplete") and words(transcript) == words(WARNING)):
                break
        else:
            raise ValueError("Incomplete warning")
    if words(transcript) != words(WARNING) or not pcm or len(pcm) % 2:
        raise ValueError("Unexpected warning audio")
    out = io.BytesIO()
    with wave.open(out, "wb") as wav:
        wav.setparams((1, 2, 24_000, 0, "NONE", "not compressed"))
        wav.writeframes(pcm)
    return out.getvalue()


def register_sms_voice(app, authenticate, endpoint, model, access_token):
    @app.post("/v1/safety/sms-warning-voice", dependencies=[Depends(authenticate)])
    async def warning_voice():
        try:
            audio = await render(endpoint, model, await asyncio.to_thread(access_token))
        except (OSError, ValueError, TimeoutError, WebSocketException, GoogleAuthError) as exc:
            raise HTTPException(503, "Live voice temporarily unavailable.") from exc
        return {"wav": base64.b64encode(audio).decode("ascii")}
