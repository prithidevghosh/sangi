# Sangi

A multilingual Android voice companion for older adults, with a private activity journal for the family members they choose.

**[Open the family dashboard](https://sangi.help)** · **[Download the Android APK](https://github.com/prithidevghosh/sangi/releases/latest/download/Sangi.apk)** · [Release notes and checksum](https://github.com/prithidevghosh/sangi/releases/latest)

<img src="backend/dashboard/public/radio-window.webp" width="100%" alt="Sangi’s illustrated blue radio by an open window, with a parakeet perched on top">

## From a spoken request to a family update

**“संगी, मन्ना डे का कोई गाना लगा दो।”** *Sangi, play me a Manna Dey song.*

Tap the radio dial and ask in the language you use at home. Sangi opens YouTube, looks for a playable result and checks what the player actually did. When a parent chooses to share video details, their family can see the request and the title YouTube played. If playback could not be confirmed, the journal marks the attempt as unverified.

| | On the Android phone | In the family journal |
|---|---|---|
| **Rides** | Ask for an Uber, choose the pickup and destination, and hear the vehicle and fare. Sangi asks for spoken approval before requesting the ride. | Follow the fare check, driver search and assignment. With detailed sharing on, entries include the observed route, vehicle and fare. |
| **Music and video** | Search YouTube by voice, choose a result, pause, resume or change the video. | See the action and its outcome, with the search and observed title when shared. |
| **Calls and messages** | Check a suspicious message, review a caller’s request, or turn on incoming SMS protection for spoken fraud warnings. | See the recorded warning sign and family SMS status. A sent status means the phone reported sending the text. |
| **Conversation** | Ask for the date, check the weather in a city, or talk with Gemini Live. | See when a voice conversation started or ended. |

## Connect a family

1. **On the family member’s browser**, open [sangi.help](https://sangi.help) and enter an Indian mobile number. New users enter their name and family role and verify their number by SMS.
2. **Add the person you want to connect.** Enter their name and relationship. The dashboard generates a QR code and a single-use, 12-character pairing code.
3. **On the older adult’s Android phone**, install [Sangi.apk](https://github.com/prithidevghosh/sangi/releases/latest/download/Sangi.apk), open **Join a family**, and scan the QR or enter the code. Review the family name and tap **Start sharing**.
4. **Tap Talk to Sangi** and allow microphone access. Under **Settings → Manage family sharing**, the phone owner can enable **Share ride and video details** for future activity or leave the family.

<p align="center">
  <img src="docs/media/sangi-home.png" width="215" alt="Sangi listening on Android, with the radio artwork and End conversation dial">
  &nbsp;&nbsp;
  <img src="docs/media/sangi-family.png" width="215" alt="The Android family pairing screen">
</p>

The APK supports **Android 9 and later**. For rides, sign in to Uber on the phone, use its English interface, and enable Sangi’s ride assistance in Settings. For music, install YouTube and enable the Android accessibility service. Incoming SMS protection is optional. Its family warnings use the phone’s SIM, so carrier charges may apply. [Family sharing](docs/family-journal.md) · [Incoming SMS setup](docs/incoming-sms.md)

## How it works

The native Android app streams microphone audio to a FastAPI service on Cloud Run. Gemini Live interprets the request and speaks the reply. For a ride or video, the Android app checks the focused app’s screen and returns the observed result. Before a paid ride request, it checks the quoted route, vehicle and fare again. A changed fare requires fresh approval.

A paired phone queues journal entries with their original timestamps. The family API verifies household access and stores the entries in Firestore. The React dashboard on Vercel signs family members in through Firebase Phone Auth and refreshes their journal every ten seconds. [Ride workflow](backend/rides.py) · [Family journal data flow](docs/family-journal.md)

## Develop and test

| Component | Where to start |
|---|---|
| Native Android app | [App source](app/src/main) · [Android build and backend setup](docs/development.md) |
| Voice and device actions | [Voice sessions](backend/voice.py) · [Spoken fare verification](backend/speech_guard.py) |
| Family website | [Dashboard source](backend/dashboard) · [Local preview](docs/family-journal.md#local-preview) |
| Safety features | [Call screening](docs/call-protection.md) · [Shared-message checks](docs/message-protection.md) |
| Regression tests | [Backend tests](tests/backend) · [Android emulator and phone testing](preparation.md) |
