package in.sanghi.ride;

import static in.sanghi.ride.RideFlow.json;

import android.media.*;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.*;
import android.util.Base64;
import android.util.Log;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.*;
import org.json.*;

final class LiveSession extends WebSocketListener {
  final Voice owner;
  final RideFlow flow;
  final VoiceTrace trace;
  String endReason = "service_stopped";
  final Handler main = new Handler(Looper.getMainLooper());
  final AtomicBoolean closed = new AtomicBoolean();
  record AudioFrame(int generation, byte[] pcm) {}
  volatile int playbackGeneration;
  final LinkedBlockingQueue<AudioFrame> audioQueue = new LinkedBlockingQueue<>(160);
  volatile boolean ready;
  volatile AudioRecord mic;
  volatile long playbackUntil;
  boolean heardUser;
  static final String TAG = "SangiLive";
  static final String LISTENING = "Listening · pause after speaking for a reply";
  volatile WebSocket ws;

  LiveSession(Voice v, RideFlow f) {
    owner = v;
    flow = f;
    trace = new VoiceTrace(v);
  }

  void watch() {
    if (closed.get()) return;
    if (CallProtection.inCall(owner)) {
      fail("Voice paused for a call. Return to Sangi to talk again.");
      return;
    }
    main.postDelayed(this::watch, 1500);
  }

  void open() {
    trace.event("session_start", json("accessibilityEnabled", RideAccess.current != null));
    if (CallProtection.inCall(owner)) {
      fail("Voice paused for a call. You can check the call by touch in Sangi.");
      return;
    }
    startAudio();
    main.postDelayed(this::watch, 1500);
    Backend.http
        .dispatcher()
        .executorService()
        .execute(
            () -> {
              try {
                var session = Backend.request("POST", "/v1/voice/sessions", json());
                String id = session.getString("id");
                if (!id.matches("[a-fA-F0-9.\\-]{32,100}")) throw new IllegalArgumentException("Invalid session ID");
                String path = "/v1/voice/sessions/" + id;
                if (closed.get()) {
                  Backend.request("DELETE", path, null);
                  return;
                }
                var request = new Request.Builder()
                            .url(BuildConfig.API_ORIGIN + path + "/stream")
                            .header("Authorization", "Bearer " + session.getString("stream_token"));
                request.header("X-Sangi-Family-Journal", "1");
                if (trace.enabled()) request.header("X-Sangi-Diagnostic", trace.id);
                ws = Backend.http.newWebSocket(request.build(), this);
                if (closed.get()) ws.cancel();
              } catch (Exception ex) {
                if (ex instanceof Backend.ResponseError response && response.status == 403) {
                  owner.getSharedPreferences("family", 0).edit().clear().apply();
                  fail("Join a family in Settings before starting Sangi.");
                  return;
                }
                String reason = ex.getMessage();
                fail(
                    reason != null
                            && (reason.startsWith("Sangi")
                                || reason.startsWith("This build")
                                || reason.startsWith("Another session"))
                        ? reason
                        : "Couldn’t reach Sangi’s server. Check the Wi-Fi connection.");
              }
            });
    main.postDelayed(
        () -> {
          if (!ready && !closed.get()) fail("The voice service didn’t start. Try again.");
        },
        20000);
  }

  public void onMessage(WebSocket socket, String message) {
    if (closed.get()) return;
    try {
      var packet = new JSONObject(message);
      switch (packet.getString("type")) {
        case "diagnostic" -> {
          String event = packet.getString("event");
          trace.event(event, packet.getJSONObject("detail"));
          if (event.equals("ride_speech_unavailable")) main.post(() -> {
            if (closed.get()) return;
            String notice = "Sangi couldn’t verify its spoken reply. Ask again or check Uber.";
            owner.caption = notice;
            flow.message(notice);
          });
        }
        case "ready" ->
            main.post(
                () -> {
                  if (!ready && !closed.get()) {
                    ready = true;
                    FamilyEvent.record(owner, "voice", "voice_start");
                    trace.event("voice_ready", json());
                    owner.caption = LISTENING;
                    Log.i(TAG, "Gemini Live connected");
                  }
                });
        case "journal" -> {
          String kind = packet.getString("kind"), action = packet.getString("action");
          JSONObject details = new JSONObject();
          if ("message_check".equals(action)) detail(details, "spoken_signal", packet.optString("signal"));
          FamilyEvent.detailed(owner, kind, action, packet.optBoolean("verified"), details);
        }
        case "activity" -> main.post(() -> {
          if (!heardUser) Log.i(TAG, "Gemini detected input speech");
          heardUser = true;
        });
        case "interrupt" -> {
          trace.event("playback_interrupted", json());
          flushAudio();
        }
        case "audio" -> {
          if (!audioQueue.offer(new AudioFrame(playbackGeneration, Base64.decode(packet.getString("data"), Base64.DEFAULT))))
            fail("Audio playback couldn’t keep up. Restart the session.");
        }
        case "cancel" -> main.post(() -> flow.cancelCommand(packet.optBoolean("keepFareRoute"), packet.optBoolean("keepPickup")));
        case "command" ->
            main.post(
                () -> {
                  if (closed.get()) return;
                  try {
                    String action = packet.getString("action");
                    flow.execute(
                        action,
                        packet.getJSONObject("args"),
                        result -> {
                            send(
                                json(
                                    "type",
                                    "result",
                                    "id",
                                    packet.optString("id"),
                                    "result",
                                    result));
                            journalCommand(action, packet.optJSONObject("args"), result);
                        });
                  } catch (Exception e) {
                    fail("Couldn’t verify the Uber screen. Check Uber directly.");
                  }
                });
        default -> fail("Unexpected response from the voice service.");
      }
    } catch (Exception e) {
      fail("Unreadable voice service response.");
    }
  }

  private String lastTripState = "";
  private JSONObject requestedRoute;

  private static void detail(JSONObject details, String key, String value) {
    if (value == null || value.isBlank()) return;
    try { details.put(key, value.substring(0, Math.min(value.length(), 200))); }
    catch (org.json.JSONException e) { throw new IllegalStateException(e); }
  }

  private void journalCommand(String action, JSONObject args, JSONObject result) {
    boolean ok = result.optBoolean("ok");
    String state = result.optString("state");
    JSONObject details = new JSONObject();
    if (action.equals("open_ride_app") || action.equals("search") || action.equals("submit")) {
      requestedRoute = null;
      lastTripState = "";
    }
    if (action.equals("youtube")) {
      String operation = args.optString("action");
      String event = switch (operation) {
        case "status" -> "video_status";
        case "pause" -> "video_pause";
        case "next", "previous" -> "video_next";
        case "routine_source" -> "channel";
        default -> state.equals("search_results") || operation.equals("search") ? "video_search" : "video_play";
      };
      detail(details, "query", args.optString("query", args.optString("title")));
      if (ok) detail(details, "title", result.optString("title"));
      FamilyEvent.detailed(owner, "youtube", event, ok && (!event.equals("video_play") || state.equals("playing")), details);
      return;
    }
    if (action.equals("check_recent_call")) { FamilyEvent.record(owner, "call", "call_check", ok); return; }
    for (String key : new String[]{"pickup", "destination", "fare", "vehicle"})
      detail(details, key, result.optString(key));
    if (action.equals("search") || action.equals("search_pickup") || action.equals("resume_destination"))
      detail(details, "query", args.optString("address"));
    if (action.equals("select") || action.equals("select_pickup"))
      detail(details, "query", args.optString(action.equals("select") ? "destination" : "pickup"));
    if (action.equals("submit") || action.equals("confirm_pickup_spot")) {
      detail(details, "pickup", result.optString("pickup", action.equals("confirm_pickup_spot") ? flow.finalAddress : args.optString("pickup")));
      detail(details, "destination", action.equals("confirm_pickup_spot") ? flow.chosen : args.optString("destination"));
      detail(details, "fare", action.equals("confirm_pickup_spot") ? flow.fare : args.optString("fare"));
      detail(details, "vehicle", action.equals("confirm_pickup_spot") ? flow.product : args.optString("vehicle"));
    }
    if ((action.equals("submit") || action.equals("confirm_pickup_spot") || action.equals("status")) && ok
        && (state.equals("searching_driver") || state.equals("driver_assigned"))) {
      if (!action.equals("status")) requestedRoute = details;
      if (!state.equals(lastTripState))
        FamilyEvent.detailed(owner, "ride", state.equals("driver_assigned") ? "ride_assigned" : "ride_searching", true, requestedRoute == null ? details : requestedRoute);
      lastTripState = state;
      return;
    }
    String event = switch (action) {
      case "open_ride_app" -> "ride_open";
      case "search", "resume_destination" -> "ride_destination";
      case "locate_pickup", "search_pickup", "search_current_pickup" -> "ride_pickup";
      case "select_pickup" -> "ride_select_pickup";
      case "select" -> "ride_select_drop";
      case "list_fares" -> "ride_fares";
      case "quote" -> "ride_quote";
      case "submit", "confirm_pickup_spot" -> state.equals("final_pickup") && ok ? "ride_pin" : "ride_request";
      case "status" -> args.optBoolean("openUber") ? "ride_status" : "";
      default -> "";
    };
    if (!event.isEmpty()) FamilyEvent.detailed(owner, "ride", event, ok, details);
    if (state.equals("trip_cancelled") || state.equals("trip_ended")) requestedRoute = null;
  }

  void send(JSONObject p) {
    if (!closed.get() && ws != null) ws.send(p.toString());
  }

  void sendAudio(byte[] pcm, int size) {
    send(json("type", "audio", "data", Base64.encodeToString(pcm, 0, size, Base64.NO_WRAP)));
  }

  void startAudio() {
    new Thread(
            () -> {
              AudioRecord rec = null;
              AcousticEchoCanceler echo = null;
              try {
                if (owner.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                  fail("Microphone permission is required.");
                  return;
                }
                int size =
                    Math.max(
                        3200,
                        AudioRecord.getMinBufferSize(
                            16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT));
                rec =
                    new AudioRecord(
                        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                        16000,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        size);
                mic = rec;
                boolean echoEnabled = false;
                if (AcousticEchoCanceler.isAvailable()) {
                  try {
                    echo = AcousticEchoCanceler.create(rec.getAudioSessionId());
                    if (echo != null) {
                      echo.setEnabled(true);
                      echoEnabled = echo.getEnabled();
                    }
                  } catch (RuntimeException ignored) {
                    // Devices without a usable echo canceller use the playback guard below.
                  }
                }
                rec.startRecording();
                trace.event("microphone_started", json("echoCancellation", echoEnabled));
                Log.i(TAG, "Microphone started, echo cancellation=" + echoEnabled);
                byte[] buf = new byte[1280]; // 40 ms at 16 kHz.
                ArrayDeque<byte[]> connecting = new ArrayDeque<>();
                boolean firstFrame = true;
                while (!closed.get()) {
                  int n = rec.read(buf, 0, buf.length);
                  if (n < 0) throw new IllegalStateException();
                  if (CallProtection.inCall(owner)) {
                    fail("Voice paused for a call. You can check the call by touch in Sangi.");
                    break;
                  }
                  if (n == 0) continue;
                  long now = SystemClock.elapsedRealtime();
                  owner.micSpectrum.accept(buf, n, now < playbackUntil, now);
                  if (!ready) {
                    if (connecting.size() == 500) connecting.removeFirst();
                    connecting.addLast(Arrays.copyOf(buf, n));
                    continue;
                  }
                  if (firstFrame) {
                    firstFrame = false;
                    for (byte[] frame : connecting) sendAudio(frame, frame.length);
                    connecting.clear();
                  }
                  // Keep address corrections audible. During payment approval, silence
                  // speaker echo on every handset so it cannot become a confirmation.
                  boolean approval = flow.stage == RideFlow.Stage.REVIEW
                      || flow.stage == RideFlow.Stage.FINAL_PICKUP
                      || flow.stage == RideFlow.Stage.SUBMITTING;
                  if ((!echoEnabled || approval)
                      && SystemClock.elapsedRealtime() < playbackUntil) Arrays.fill(buf, 0, n, (byte) 0);
                  sendAudio(buf, n);
                }
              } catch (Exception e) {
                if (!closed.get())
                  fail("Microphone unavailable. Check permission and end any active phone call.");
              } finally {
                if (rec != null) {
                  try {
                    rec.stop();
                  } catch (Exception ignored) {
                  }
                  rec.release();
                }
                mic = null;
                if (echo != null) echo.release();
              }
            },
            "sanghi-mic")
        .start();
    new Thread(
            () -> {
              AudioTrack track = null;
              try {
                int size =
                    Math.max(
                        4800,
                        AudioTrack.getMinBufferSize(
                            24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT));
                track =
                    new AudioTrack.Builder()
                        .setAudioAttributes(
                            new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build())
                        .setAudioFormat(
                            new AudioFormat.Builder()
                                .setSampleRate(24000)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build())
                        .setBufferSizeInBytes(size)
                        .build();
                int playingGeneration = 0;
                long writtenFrames = 0;
                track.play();
                boolean speaking = false;
                boolean loggedPlayback = false;
                while (!closed.get()) {
                  if (!loggedPlayback && track.getPlaybackHeadPosition() > 0) {
                    Log.i(TAG, "Gemini audio played on Android output");
                    loggedPlayback = true;
                    trace.event("first_audio_played", json());
                  }
                  var frame = audioQueue.poll(20, TimeUnit.MILLISECONDS);
                  // Only this thread touches AudioTrack. An interruption can arrive mid-write.
                  if (playingGeneration != playbackGeneration) {
                    playingGeneration = playbackGeneration;
                    track.pause();
                    track.flush();
                    writtenFrames = 0;
                    owner.outputSpectrum.clear();
                    track.play();
                    speaking = false;
                    playbackUntil = 0;
                    owner.caption = LISTENING;
                  }
                  if (frame == null) {
                    if (speaking && SystemClock.elapsedRealtime() >= playbackUntil) {
                      speaking = false;
                      owner.caption = LISTENING;
                      trace.event("playback_finished", json());
                    }
                    continue;
                  }
                  if (frame.generation() != playingGeneration) continue;
                  byte[] data = frame.pcm();
                  if (!speaking) {
                    speaking = true;
                    owner.caption = "Sangi is speaking";
                    trace.event("playback_started", json());
                    Log.i(TAG, "Gemini reply audio received");
                  }
                  playbackUntil = SystemClock.elapsedRealtime() + data.length / 48 + 220;
                  int off = 0;
                  while (off < data.length && !closed.get() && playingGeneration == playbackGeneration) {
                    int n = track.write(data, off, data.length - off, AudioTrack.WRITE_NON_BLOCKING);
                    if (n < 0) throw new IllegalStateException("AudioTrack.write returned " + n);
                    if (n == 0) {
                      SystemClock.sleep(8);
                      continue;
                    }
                    long played = Integer.toUnsignedLong(track.getPlaybackHeadPosition());
                    owner.outputSpectrum.acceptPlayback(data, off, n, Math.max(0, writtenFrames - played),
                        SystemClock.elapsedRealtime());
                    writtenFrames += n / 2;
                    off += n;
                  }
                }
              } catch (Exception e) {
                if (!closed.get()) trace.event("playback_error", json("reason", e.toString()));
                if (!closed.get()) fail("Couldn’t play Gemini’s voice. Check the audio output.");
              } finally {
                owner.outputSpectrum.clear();
                if (track != null) track.release();
              }
            },
            "sanghi-speaker")
        .start();
  }

  void flushAudio() {
    playbackGeneration++;
    audioQueue.clear();
    playbackUntil = 0;
  }

  public void onFailure(WebSocket w, Throwable e, Response r) {
    if (!closed.get()) trace.event("socket_error", json("exception", e.getClass().getSimpleName(),
        "httpStatus", r == null ? 0 : r.code()));
    fail("Sangi’s server disconnected. Check your connection and try again.");
  }

  public void onClosing(WebSocket w, int code, String reason) {
    if (!closed.get()) trace.event("socket_closed", json("code", code));
    w.close(code, null);
    fail("Voice session ended. Tap the microphone to talk again.");
  }

  void fail(String msg) {
    main.post(
        () -> {
          if (!closed.get()) {
            endReason = msg;
            Log.w(TAG, msg);
            flow.prefs.edit().putString("voiceNotice", msg).apply();
            flow.message(msg);
            owner.stopSelf();
          }
        });
  }

  void close() {
    if (!closed.compareAndSet(false, true)) return;
    if (ready) FamilyEvent.record(owner, "voice", "voice_end");
    trace.event("session_end", json("reason", endReason, "rideState", flow.stage.name()));
    flow.pause();
    flow.media.close();
    audioQueue.clear();
    if (ws != null) ws.close(1000, "Session ended");
  }
}
