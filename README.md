# Sangi

Tap the microphone and speak to Sangi in the language you use at home. Gemini Live handles everyday conversation, can tell you today’s date, and checks the current weather for a city you name. When you ask for an Uber, Sangi uses the phone to find the destination and reads the fare before you decide whether to book.

<img src="docs/media/sangi-home.png" width="230" alt="Sangi’s native Android home with the illustrated radio and live voice dial">

## Join a family

A family member signs in to the [family dashboard](https://sangi-family-664194789678.us-central1.run.app/family/), adds the elder, and shows them the invitation. On the Android phone, tap **Join a family** or **Settings → Manage family sharing**. Scan the QR or enter the 12-character code, check the family name, and tap **Start sharing**. That one invitation unlocks Sangi. The family journal shows the app, action, time and observed outcome. **Stop sharing** disconnects the phone. [Family journal details](docs/family-journal.md)

## Try Sangi

Open **Sangi → Talk to Sangi**, allow microphone access, and speak first. Gemini detects your spoken language on each turn. You can switch languages or ask for a particular reply language. [Google’s supported voice languages](https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/live-api/configure-language-voice)

Try “What day is it?” or “Kolkata mein mausam kaisa hai?” The backend uses India time by default and asks Open-Meteo for current weather. [Open-Meteo weather data](https://open-meteo.com/)

For rides, enable **Sangi ride assistance** under **Settings**. Uber must be signed in with a payment method available. Use Uber’s English interface for this prototype. A bike request selects an available Bike or Moto offer. You can decline the fare to end the trial.

| What the rider says or sees | What Sangi does |
|---|---|
| “Mujhe ek Uber chahiye.” | Asks where the rider wants to go. |
| Location is off | Asks for the pickup by voice, reads matching places from Uber and enters the one the rider chooses. |
| A place has two branches | Reads the visible address options and asks which branch is correct. |
| The rider picks the second address | Checks that Uber still shows those options, selects the branch and reads the pickup, destination, vehicle and fare. |
| The fare changes before the tap | Reads the new fare and waits for another spoken approval. |
| Uber shows “Looking for a driver” | Reports that a request is in progress. Driver assignment requires separate evidence on Uber’s screen. |

The first phone trial can end by declining the fare. A spoken approval in the real Uber app can dispatch a paid ride.

After reopening Sangi, ask “Did I book the ride or only check the fare?” Sangi checks Uber’s current screen and the saved ride checkpoint. If it cannot read the current outcome, it identifies the last observation or an unresolved booking attempt. Asking for status never requests a ride.

## How it works

```mermaid
flowchart TD
  Person((You)) <-->|Speak and listen| Phone[Sangi on Android]
  Phone <-->|Live audio, device commands and observations| API[FastAPI on Cloud Run]
  API <-->|Understand speech and choose tools| Gemini[Gemini Live]
  API -->|Check the current step, quote and consent| Ride[Uber booking rules]
  Ride -->|Reserve before the booking tap| DB[(Firestore in the pilot, SQLite locally)]
  Phone <-->|Read the screen and perform approved actions| Apps[Uber and YouTube apps]
  Phone -->|Carrier signal, checklist or shared message| Safety[Android safety checks]
  API <-->|Check proposed speech against observed facts| Guard[Gemini Flash-Lite speech verifier]
```

Gemini Live understands requests in the user's language and chooses among Sangi's registered tools. For example, the rider supplies any destination, Gemini extracts the search phrase, and Android returns the actual matches from Uber. YouTube similarly reports the visible title and player state. For scam questions the tool evaluates warning signs. Call screening uses carrier signals and the user's report. Shared message text is checked on the phone.

The ride workflow is written in code. The backend tracks the current step and issues a short-lived ticket for the displayed quote. Booking requires a fresh reply matching one of the accepted approval phrases, so an unfamiliar way of saying yes can require another turn. Android checks the focused Uber window and exact quote again before tapping. The backend records the operation before dispatch to prevent duplicate requests. [Booking rules](backend/rides.py) · [Approval phrases](backend/affirmations.json)

Gemini Live streams routine Uber pickup choices, destinations and fare comparisons as soon as audio is available for the phone’s result. The backend supplies the rider’s current language with that result. Selecting a place or comparing vehicles can advance the conversation. Only the separate paid review can authorize a booking. A paid review still requires the complete audio check and the exact amount, including paise. Uber’s search for a driver and its subsequent driver assignment each have a separate, reviewed Gemini voice recording in English and Hindi. Other languages use the verified spoken reply. Only an assigned driver on Uber’s screen supports announcing a confirmed ride. Names, vehicle details and arrival times come from the observed driver screen and receive their own speech verification. If a generated reply fails verification, Sangi tries one correction and can then play a recorded uncertainty message. [Voice session](backend/voice.py) · [Speech checks](backend/speech_guard.py)

## Music, videos and scam checks

- **YouTube.** Say “Play a morning bhajan on YouTube” or “Show me videos about growing tomatoes.” You can choose a result by number, pause, resume, skip, go back or ask what is playing. Sangi checks the focused YouTube window, video title and advancing playback position. If the player opens without a verified start, Sangi says so. You can ask for an Uber straight away. Android requests temporary audio focus and Sangi continues the destination and fare search. After video playback, a paid tap requires the phone to verify that media stayed quiet from the reviewed price or pickup through your approval.
- **Personal YouTube phrases.** With a video open in YouTube, say “When I say mera satsang, play today’s upload from this channel.” If the watch page does not expose the channel handle, share the **channel page** to **Open with Sangi**, tap **Use channel**, and say “Remember my shared channel as mera satsang.” The voice backend saves the phrase and YouTube’s permanent channel ID for this device. “Play mera satsang” opens the channel’s newest public upload dated today in India. A channel with several series can publish any of them. If there is no upload today, Sangi offers the newest available upload and waits for a reply. Playback verification needs the expected title, channel handle, and advancing player position. “Forget mera satsang” removes the preference.
- **Calls.** Tap **Check this call** on the home screen. For ringing alerts on Android 10 or later, choose Sangi as the caller-ID app and allow notifications. During a call, use the touch checklist to report requests for codes, remote access or money. A failed carrier number check raises a spoofing warning. An active call pauses booking. A new warning during a fare or pickup review requires fresh approval. Older warnings remain available in the checklist. After hanging up, you can ask Sangi to explain the warning. [Call protection and sources](docs/call-protection.md)
- **Messages.** Select text in a messaging app and use **Share → Open with Sangi**. The phone checks the selected text offline and explains the warning sign. “Never share your OTP” and “Tell me your OTP” get different results. For spoken help, describe what the sender wants and leave out the code itself. [Message protection and sources](docs/message-protection.md)

Enable **Settings → Incoming SMS protection** to check new carrier texts. High-risk messages trigger a spoken warning, a family journal entry and an SMS from the phone’s SIM to the linked family. [Setup and detection rules](docs/incoming-sms.md)

The call and message cards use English. Gemini handles supported spoken languages. The text matcher covers specific wording and scripts documented in the message guide. An inconclusive result leaves the sender’s identity unknown. On-device screening and shared-text checks make zero model calls. A voice explanation uses the regular Live and speech-verification path.

## Hosted Android pilot

The signed ARM64 APK in `dist/Sangi-Pilot.apk` uses Sangi's Cloud Run API in project `sangi-516818`. Give each tester the APK and one unused invite. They install the app, enter the invite once, then grant microphone and Android accessibility access for ride assistance. Uber must be installed and signed in for actual rides. Reinstalling or clearing app data requires a new invitation. The same APK runs against Cloud Run on a local phone or emulator with the Mac backend stopped.

The Cloud Run service uses the attached `sangi-voice` account to open Vertex Live sessions. Firestore stores invite redemptions, device identities, renewable session leases and pending booking operations. An activated tester can start another voice session whenever the previous one ends.

The operator can mint additional invites using their Google Cloud CLI login:

```sh
.venv/bin/pip install -r backend/requirements-pilot.txt
.venv/bin/python tools/pilot_invites.py --project sangi-516818 --count 5 --output .sangi-local/next-invites.txt
```

Keep each invite private. To revoke a tester, find its device digest in the redeemed Firestore invite and remove the matching `sangi_testers` document. New session requests will be rejected. An existing stream can continue until it disconnects. Keep the signing store and password in `.sangi-local` backed up privately for future signed APK updates.

For local Android development against the pilot, set `SANGI_API_ORIGIN=https://sangi-pilot-664194789678.us-central1.run.app` when building, or add that URL as `hostedOrigin` to `.sangi-local/android.properties`. The QA fixture keeps its loopback endpoint.

## Run a separate development backend

Use Python 3.11+, OpenSSL, and a trusted local Wi-Fi network. On macOS, from the checkout:

```sh
python3 -m venv .venv
.venv/bin/pip install -r backend/requirements.txt
.venv/bin/python tools/configure_backend.py --host "$(ipconfig getifaddr en0)"
```

### Sign in to Vertex AI on your Mac

Sangi uses Gemini Live native audio through Vertex AI in `us-central1`. In Cloud Billing, verify that the project is linked to the account holding your promotional credit and that Vertex AI usage is eligible. In the project, enable the [Agent Platform API](https://console.cloud.google.com/apis/library/aiplatform.googleapis.com) and the [IAM Service Account Credentials API](https://console.cloud.google.com/apis/library/iamcredentials.googleapis.com).

The service account needs **Agent Platform User** (`roles/aiplatform.user`) on the project. To permit local development as that account, open **IAM & Admin → Service Accounts → sangi-voice → Permissions → Grant access**. Grant your own Google login **Service Account Token Creator** on this service account. Copy the service account email and the project ID from the console.

Install the [Google Cloud CLI](https://cloud.google.com/sdk/docs/install) and run the following in the backend terminal. Replace the placeholders with the actual values. The browser sign-in uses your personal Google login and authorizes the SDK to obtain short-lived service account tokens.

```sh
export GOOGLE_CLOUD_PROJECT='YOUR_PROJECT_ID'
export SANGI_SERVICE_ACCOUNT='SERVICE_ACCOUNT_EMAIL'
gcloud config set project "$GOOGLE_CLOUD_PROJECT"
gcloud auth application-default login --impersonate-service-account="$SANGI_SERVICE_ACCOUNT"
.venv/bin/python -m backend.main
```

For future terminals, set `GOOGLE_CLOUD_PROJECT` in the root `.env` file. The backend reads local application default credentials and refreshes access tokens automatically. To change region, set `GOOGLE_CLOUD_LOCATION` to a region supporting `gemini-3.8-live`. [Local authentication guide](https://docs.cloud.google.com/docs/authentication/set-up-adc-local-dev-environment) · [Model and regional availability](https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/gemini/3-8-live)

Open `https://<Mac-Wi-Fi-IP>:8791/docs` for the OpenAPI reference. The local TLS certificate is under `.sangi-local/cert.pem`. To check readiness with its certificate:

```sh
curl --cacert .sangi-local/cert.pem "https://$(ipconfig getifaddr en0):8791/readyz"
```

## Develop on Android

Configure the backend before building so the development APK trusts the correct server and has its scoped device credential. From the repository root, use Android Studio’s JDK and Android SDK 36.

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
./gradlew :app:assembleDebug
adb -d install -r app/build/outputs/apk/debug/app-debug.apk
```

For wireless development on Android 11+, install `tools/requirements.txt` and run `tools/live_phone.py` with the development Python environment. It pairs one phone and rebuilds the native app when its sources change.

For a hosted pilot update, set `SANGI_API_ORIGIN` to the pilot Cloud Run origin, run `./gradlew :app:assembleRelease`, and sign the resulting unsigned APK with the existing pilot signing key before distributing it. The release keeps the original pilot package ID and reads the installation’s existing activation state.

## Test it

```sh
.venv/bin/pip install -r backend/requirements-test.txt
.venv/bin/python -m unittest discover -s tests/backend
```

The Android suite exercises the client, backend, microphone transport and a separate Android ride fixture. A controlled Gemini protocol peer supplies the speech transcripts and tool calls. It checks destination selection, fare changes, refusal, foreground loss, duplicate requests and restart recovery. The hosted pilot supports live speech; verifying a real dispatch also requires a signed-in Uber account on the phone. [Emulator commands and physical acceptance test](preparation.md)

## Project map

| Directory | Responsibility |
|---|---|
| `backend/` | HTTP API, WebSocket sessions, Gemini integration, ride decisions and persistent booking interlock |
| `app/` | Native Android UI, audio, accessibility execution, foreground and fare checks |
| `ride-fixture/`, `tests/` | Isolated Android ride app, emulator harness and backend tests |
| `tools/` | Local TLS configuration, native app installation and QR generation |

The optional LAN development backend provisions one identity for a trusted phone. The hosted pilot pairs each installation individually.

### Reading a development conversation

The opted-in Realme writes a private timeline for each new voice session on the phone. With USB debugging connected, run `python3 tools/voice_trace.py` for the latest session or `python3 tools/voice_trace.py --list` to find an earlier one. Pass its UUID with `--session` to read it. The timeline includes Gemini’s transcriptions, the addresses and fares returned by Uber, tool decisions, playback events and the session ending. A transcript records what Gemini understood. A missing transcript after the microphone opened is itself a diagnostic clue.

For a development installation, enable tracing with `adb -d shell run-as in.sanghi.mobile touch no_backup/voice-debug.enabled`. Remove that marker to disable tracing for subsequent sessions. The files stay in the app’s private no-backup directory. Cloud Logging can be searched for `voice_trace_end` and the same UUID to check the upstream disconnect reason.
