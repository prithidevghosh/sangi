"""Decide when a voice turn can take the conversational playback path."""
import re
import unicodedata
from .rides import normalize

# Greetings can stream on the very first audio frame. Other ordinary topics can
# be identified by Gemini's begin_reply tool. Neither path grants action approval.
GREETINGS = {normalize(x) for x in (
    "hello", "hallo", "hi", "hey", "हेलो", "हैलो", "হ্যালো", "how are you", "how are you today",
    "sangi how are you", "how are you sangi", "नमस्ते", "संगी कैसी हो", "संगी कैसे हो",
    "सांगी कैसी हो", "संगी आप कैसी हैं", "कैसी हो", "नमस्कार", "কেমন আছো", "তুমি কেমন আছো",
    "வணக்கம்", "నమస్తే", "ਸਤ ਸ੍ਰੀ ਅਕਾਲ", "ನಮಸ್ಕಾರ", "നമസ്കാരം", "નમસ્તે", "नमस्कार संगी",
)}
SENSITIVE = re.compile(
    r"uber|youtube|ride|book|driver|fare|confirm|pendi?ng|status|scam|spam|fraud|call|message|otp|"
    r"payment|transfer|पासवर्ड|ऑटो|[ऊउ]बर|राइड|बुक|किराया|ड्राइवर|ओटीपी|कॉल|मैसेज|धोख|यूट्यूब|"
    r"উবার|বুক|ভাড়া|ওটিপি|புக்|ஊபர்|மோசடி|బుక్|మోసం|ಕರೆ|બુક", re.I,
)
QUESTIONS = {
    "ask_destination": "Where would you like to go?",
    "ask_city": "Which city is that in?",
    "ask_pickup": "Where should the driver pick you up?",
}
BEGIN_REPLY = {
    "name": "begin_reply",
    "description": "For ordinary conversation, select chat before you answer. For a NEW request "
                   "to get a ride with no destination, select ask_destination before asking where to go. When a generic place needs its city, use ask_city; use ask_pickup for a missing pickup. "
                   "Use normal action tools for places already supplied, current pickup, video, safety, "
                   "real-time information or any action/status. Never use chat for these topics.",
    "parameters": {"type": "OBJECT", "properties": {
        "kind": {"type": "STRING", "enum": ["chat", *QUESTIONS]},
        "language": {"type": "STRING", "description": "ISO language code of the rider's spoken language."}},
        "required": ["kind", "language"]},
}

def is_greeting(text):
    phrase = normalize(text)
    if phrase in GREETINGS:
        return True
    # The recognizer can spell the name differently, even across identical recordings.
    salutation, _, name = phrase.partition(" ")
    if salutation in {"hello", "hallo", "hey", "hi", "हेलो", "हैलो", "হ্যালো"} and name:
        return (all(unicodedata.category(c)[0] in "LM" for c in name)
                and not SENSITIVE.search(name))
    # Speech recognition may hear a different name before "how are you".
    # Match the whole greeting so an appended request cannot enter chat mode.
    return not SENSITIVE.search(phrase) and bool(re.fullmatch(
        r"(?:[^\W\d_]+|[\u0900-\u097f]+) (?:कैसी हो|कैसे हो|कैसी हैं|कैसे हैं|kaisi ho|kaise ho|how are you)", phrase))


def generic_ride_language(text):
    """Only complete, destination-free requests can stream the live destination question."""
    phrase = normalize(text)
    if re.fullmatch(r"(?:(?:संगी|सांगी) )?(?:(?:uber|उबर|ऊबर) )?(?:एक )?(?:राइड|राईड|ride|ऑटो) "
                    r"(?:बुक|book) (?:कर दोगे|कर दो|कर दीजिए|करना है|करनी है|करोगे)", phrase):
        return "hi"
    if re.fullmatch(r"(?:please |can you |could you |please can you )?book (?:me )?"
                    r"(?:a ride|an uber|an auto|an uber ride)(?: please| for me)?", phrase):
        return "en"
    return None
