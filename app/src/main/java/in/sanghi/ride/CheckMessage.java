package in.sanghi.ride;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.widget.Toast;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Entry point for Android's text sharesheet. The selected text stays in memory on this device. */
public final class CheckMessage extends Activity {
  private static final int PAPER = 0xfffaf4e8, INK = 0xff253d42, MUTED = 0xff405457;
  private static final String[][] REQUESTS = {
    {"requests_secret", "They asked me to share a private code"},
    {"pin_to_receive", "They asked for my UPI PIN to receive money"},
    {"remote_access", "They asked to see or control my screen"},
    {"prize_fee", "They asked me to pay to receive a prize"},
    {"urgent_payment", "They want me to send money urgently"},
    {"otp_notice", "I only received a verification code"},
    {"loss_reported", "I have already lost money"},
    {"unclear", "I’m unsure"}
  };
  private Set<String> detected;
  private String sharedChannel = "";
  private JSONArray policy;
  private boolean manuallyReported;
  private TextToSpeech reader;
  private boolean readerReady;
  private boolean wantsSpeech;

  @Override protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    if (!FamilySharing.require(this)) { finish(); return; }
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    getWindow().setStatusBarColor(PAPER);
    getWindow().setNavigationBarColor(PAPER);
    Intent input = getIntent();
    try {
      if (saved != null && saved.containsKey("channel")) {
        sharedChannel = saved.getString("channel", "");
      } else if (saved != null && saved.getStringArrayList("signals") != null) {
        detected = new LinkedHashSet<>(saved.getStringArrayList("signals"));
        manuallyReported = saved.getBoolean("reported");
      } else {
        CharSequence selected = Intent.ACTION_SEND.equals(input.getAction()) && "text/plain".equals(input.getType())
            ? input.getCharSequenceExtra(Intent.EXTRA_TEXT) : null;
        sharedChannel = TeachChannel.source(selected);
        if (sharedChannel.isEmpty()) detected = MessageSignals.inspect(selected);
      }
    } catch (android.os.BadParcelableException | ClassCastException e) {
      detected = java.util.Collections.singleton("unclear");
    }
    setIntent(new Intent());
    if (!sharedChannel.isEmpty()) {
      TeachChannel.confirm(this, sharedChannel);
      return;
    }
    try (var stream = getAssets().open("message_policy.json"); var data = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[4096];
      for (int n; (n = stream.read(buffer)) != -1;) data.write(buffer, 0, n);
      policy = new JSONArray(data.toString(StandardCharsets.UTF_8.name()));
    } catch (java.io.IOException | org.json.JSONException ignored) {
      policy = new JSONArray();
    }
    if (saved == null) FamilyEvent.detailed(this, "message", "message_check", true, RideFlow.json("signal", assessment().optString("signal")));
    render();
  }

  @Override protected void onSaveInstanceState(Bundle state) {
    super.onSaveInstanceState(state);
    if (!sharedChannel.isEmpty()) {
      state.putString("channel", sharedChannel);
      return;
    }
    if (detected != null) state.putStringArrayList("signals", new java.util.ArrayList<>(detected));
    state.putBoolean("reported", manuallyReported);
  }

  private JSONObject assessment() {
    JSONObject fallback = new JSONObject();
    for (int i = 0; i < policy.length(); i++) {
      JSONObject row = policy.optJSONObject(i);
      if (row == null) continue;
      String signal = row.optString("signal");
      if (detected.contains(signal)) return row;
      if ("unclear".equals(signal)) fallback = row;
    }
    return fallback;
  }

  private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

  private TextView text(LinearLayout parent, String value, int size, int color, int top) {
    var view = new TextView(this);
    view.setText(value);
    view.setTextColor(color);
    view.setTextSize(size);
    view.setLineSpacing(dp(3), 1f);
    var layout = new LinearLayout.LayoutParams(-1, -2);
    layout.topMargin = dp(top);
    parent.addView(view, layout);
    return view;
  }

  private void button(LinearLayout parent, String label, boolean primary, Runnable action) {
    var view = new Button(this);
    view.setText(label);
    view.setAllCaps(false);
    view.setTextColor(primary ? Color.WHITE : INK);
    view.setTextSize(17);
    view.setPadding(dp(14), dp(10), dp(14), dp(10));
    var background = new GradientDrawable();
    background.setColor(primary ? INK : PAPER);
    background.setStroke(dp(1), primary ? INK : MUTED);
    background.setCornerRadius(dp(18));
    view.setBackground(background);
    var lp = new LinearLayout.LayoutParams(-1, -2);
    lp.topMargin = dp(12);
    view.setMinHeight(dp(52));
    view.setOnClickListener(v -> action.run());
    parent.addView(view, lp);
  }

  private void readAdvice() {
    var audio = getSystemService(AudioManager.class);
    if (audio == null || audio.getMode() != AudioManager.MODE_NORMAL) {
      Toast.makeText(this, "Read the advice on screen during a call.", Toast.LENGTH_LONG).show();
      return;
    }
    wantsSpeech = true;
    if (reader == null) {
      reader = new TextToSpeech(this, status -> getWindow().getDecorView().post(() -> {
        if (isDestroyed() || reader == null) return;
        if (status == TextToSpeech.SUCCESS && reader.getVoices() != null) {
          android.speech.tts.Voice best = null;
          for (var voice : reader.getVoices()) {
            if (voice.isNetworkConnectionRequired() || !"en".equals(voice.getLocale().getLanguage())
                || (voice.getFeatures() != null && voice.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)))
              continue;
            if (best == null || "IN".equals(voice.getLocale().getCountry())) best = voice;
          }
          readerReady = best != null && reader.setVoice(best) == TextToSpeech.SUCCESS;
        }
        if (wantsSpeech) speakResult();
      }));
    } else {
      speakResult();
    }
  }

  private void speakResult() {
    wantsSpeech = false;
    var row = assessment();
    if (readerReady && row.has("reason") && reader.speak(row.optString("title") + ". "
            + row.optString("reason") + " " + row.optString("next"), TextToSpeech.QUEUE_FLUSH,
        null, "sangi-message-advice") == TextToSpeech.SUCCESS) return;
    Toast.makeText(this, "Offline English speech is unavailable. The advice is on screen.",
        Toast.LENGTH_LONG).show();
  }

  @Override protected void onPause() {
    wantsSpeech = false;
    if (reader != null) reader.stop();
    super.onPause();
  }

  @Override protected void onDestroy() {
    if (reader != null) reader.shutdown();
    super.onDestroy();
  }

  private void render() {
    var scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.setBackgroundColor(PAPER);
    var root = new LinearLayout(this);
    root.setPadding(dp(26), dp(32), dp(26), dp(32));
    root.setOrientation(LinearLayout.VERTICAL);
    scroll.addView(root, new ScrollView.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
    var result = assessment();
    String level = result.optString("level");
    boolean high = "urgent_help".equals(level) || "high_risk".equals(level);
    text(root, "Sangi  /  Message check", 16, MUTED, 0);
    var title = text(root, result.optString("title", "Check unavailable"), 36,
        high ? 0xff823720 : INK, 30);
    title.setTypeface(Typeface.create("serif", Typeface.NORMAL));
    text(root, result.optString("reason", "I couldn’t check this message on your phone."), 20, INK, 16);
    var next = text(root, "What you can do", 16, MUTED, 32);
    next.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
    text(root, result.optString("next", "Keep private codes to yourself and contact the organisation independently."), 20, INK, 8);
    text(root, manuallyReported ? "Based on the request you selected. The sender’s identity is unverified."
            : "Checked on this phone. The sender’s identity is unverified.", 16, MUTED, 24);
    button(root, "Hear this advice", false, this::readAdvice);
    button(root, "Choose what they asked for", false, () -> {
      String[] options = new String[REQUESTS.length];
      for (int i = 0; i < options.length; i++) options[i] = REQUESTS[i][1];
      new AlertDialog.Builder(this).setTitle("What happened?").setItems(options, (dialog, index) -> {
        // User-supplied context can add a warning, but cannot erase observed warning signs.
        detected = new LinkedHashSet<>(detected);
        detected.add(REQUESTS[index][0]);
        manuallyReported = true;
        FamilyEvent.detailed(this, "message", "message_check", true, RideFlow.json("signal", assessment().optString("signal")));
        render();
      }).setNegativeButton("Back", null).show();
    });
    button(root, "Done", true, this::finish);
    setContentView(scroll);
  }
}
