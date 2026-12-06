# Developing Sangi

Run commands from the repository root. For the hosted Android build, use the canonical pilot and family API origins below. The installation identity depends on the exact pilot URL.

```sh
export SANGI_API_ORIGIN=https://sangi-pilot-664194789678.us-central1.run.app
export SANGI_FAMILY_ORIGIN=https://sangi-family-664194789678.us-central1.run.app
```

For a separate LAN backend, unset both variables before following the steps below.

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

The Android suite exercises the client, backend, microphone transport and a separate Android ride fixture. A controlled Gemini protocol peer supplies the speech transcripts and tool calls. It checks destination selection, fare changes, refusal, foreground loss, duplicate requests and restart recovery. The hosted pilot supports live speech; verifying a real dispatch also requires a signed-in Uber account on the phone. [Emulator commands and physical acceptance test](../preparation.md)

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
