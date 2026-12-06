package in.sanghi.ride;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

public final class Home extends CompanionActivity {
  static final String OPEN_SETTINGS = "in.sanghi.ride.OPEN_SETTINGS";
  static final String OPEN_ACCESS = "in.sanghi.ride.OPEN_ACCESS";

  private TextView status, button;
  private VoiceWaveView wave;
  private ImageView dialIcon;
  private boolean dialActive;
  private CompanionSettings preferences;
  private final Handler ui = new Handler(Looper.getMainLooper());
  private final Runnable repaint =
      new Runnable() {
        public void run() {
          refresh();
          ui.postDelayed(this, 500);
        }
      };

  public void onCreate(Bundle b) {
    super.onCreate(b);
    getSharedPreferences("vault", 0).edit().clear().apply();
    if (b == null) FamilyEvent.record(this, "sangi", OPEN_SETTINGS.equals(getIntent().getAction()) ? "settings" : "opened");
    if (OPEN_SETTINGS.equals(getIntent().getAction())) {
      preferences = new CompanionSettings(this);
      setContentView(preferences.screen());
      return;
    }
    setContentView(R.layout.companion_home);
    TextView word = findViewById(R.id.wordmark);
    word.setTypeface(serif);
    TextView setup = findViewById(R.id.home_settings);
    setup.setBackground(box(APRICOT, 24, RULE));
    setup.setOnClickListener(v -> startActivity(new Intent(this, Home.class).setAction(OPEN_SETTINGS)));
    FrameLayout artwork = findViewById(R.id.artwork);
    var config = getResources().getConfiguration();
    int artSize = dp(Math.min(340, Math.min(config.screenWidthDp - 48, config.screenHeightDp * .36f)));
    artwork.setLayoutParams(new FrameLayout.LayoutParams(artSize, artSize, Gravity.CENTER));
    findViewById(R.id.voice_panel).setBackground(sheet(36));
    wave = findViewById(R.id.voice_wave);
    dialIcon = findViewById(R.id.dial_symbol);
    status = findViewById(R.id.home_status);
    button = findViewById(R.id.talk);
    button.setTypeface(serif);
    button.setOnClickListener(v -> {
      if (Voice.active == null) begin();
      else {
        if (Voice.active.live != null) Voice.active.live.endReason = "user_stop";
        stopService(new Intent(this, Voice.class));
      }
    });
    findViewById(R.id.voice_dial).setOnClickListener(v -> button.performClick());
    findViewById(R.id.home_call_check).setOnClickListener(v -> startActivity(new Intent(this, CallCheckActivity.class)));
    if (OPEN_ACCESS.equals(getIntent().getAction())) access();
  }

  void refresh() {
    if (preferences != null) {
      preferences.refresh();
      return;
    }
    boolean talking = Voice.active != null;
    var prefs = getSharedPreferences("ride", 0);
    String hint = prefs.getString(prefs.getBoolean("pending", false) ? "message" : "voiceNotice", "");
    if (!FamilySharing.linked(this)) hint = "Connect using the QR or invite code from your family’s dashboard.";
    else if (talking) {
      hint = Voice.active.caption;
      if (hint.startsWith("Listening")) hint = "Listening. Go ahead.";
    } else if (hint.isEmpty()) hint = "Tap the mic and speak in your language.";
    if (!hint.contentEquals(status.getText())) status.setText(hint);
    String action = talking ? "End conversation" : FamilySharing.linked(this) ? "Talk to Sangi" : "Join a family";
    if (!action.contentEquals(button.getText())) button.setText(action);
    wave.setVisibility(talking && android.animation.ValueAnimator.areAnimatorsEnabled() ? View.VISIBLE : View.INVISIBLE);
    if (dialActive != talking) {
      dialActive = talking;
      dialIcon.setImageResource(talking ? R.drawable.dial_stop : R.drawable.dial_microphone);
    }
  }

  void begin() {
    if (!FamilySharing.require(this)) return;
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
        != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 12);
      return;
    }
    startForegroundService(new Intent(this, Voice.class));
  }

  public void onRequestPermissionsResult(int code, String[] p, int[] r) {
    super.onRequestPermissionsResult(code, p, r);
    if (code == IncomingSms.PERMISSION_REQUEST) IncomingSms.finishSetup(this);
    if (code == 12 && r.length > 0) {
      if (r[0] == PackageManager.PERMISSION_GRANTED) begin();
      else Toast.makeText(this, "Allow microphone access in Android Settings so Sangi can hear you.", Toast.LENGTH_LONG).show();
    }
  }

  void access() {
    var notice =
        new AlertDialog.Builder(this)
            .setTitle("Let Sangi help in Uber and YouTube")
            .setMessage(
                getString(R.string.disclosure)
                    + " Enable Sangi ride assistance, then return here.")
            .setPositiveButton(
                "Open settings",
                (d, w) -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))
            .setNegativeButton("Later", null)
            .show();
    if (OPEN_ACCESS.equals(getIntent().getAction())) notice.setOnDismissListener(d -> finish());
  }

  String permissionState(String permission) {
    return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED ? "Allowed" : "Off";
  }

  static boolean canClearCheckpoint(String reviewed, String current, boolean listening) {
    return !listening && reviewed.equals(current);
  }

  String currentOperation() throws Exception {
    var checkpoint = Backend.request("GET", "/v1/ride", null);
    return checkpoint.isNull("pending_operation") ? "" : checkpoint.getString("pending_operation");
  }

  void reviewCheckpoint() {
    if (!FamilySharing.require(this)) return;
    if (Voice.active != null) {
      Toast.makeText(this, "End the voice session and check Uber first.", Toast.LENGTH_LONG).show();
      return;
    }
    Backend.http
        .dispatcher()
        .executorService()
        .execute(
            () -> {
              try {
                String operation = currentOperation();
                boolean pending = !operation.isEmpty() || getSharedPreferences("ride", 0).getBoolean("pending", false);
                runOnUiThread(
                    () -> {
                      if (isFinishing() || isDestroyed()) return;
                      if (!pending) {
                        Toast.makeText(this, "No saved booking attempt.", Toast.LENGTH_LONG).show();
                        return;
                      }
                      new AlertDialog.Builder(this)
                          .setTitle("Have you checked Uber?")
                          .setMessage(
                              "Only allow a new request after checking your previous ride in Uber.")
                          .setNegativeButton("Keep checkpoint", null)
                          .setPositiveButton(
                              "Checked · allow new ride",
                              (d, w) ->
                                  Backend.http
                                      .dispatcher()
                                      .executorService()
                                      .execute(
                                          () -> {
                                            try {
                                              if (!canClearCheckpoint(operation, currentOperation(), Voice.active != null)) {
                                                checkpointError();
                                                return;
                                              }
                                              if (!operation.isEmpty())
                                                Backend.request(
                                                    "POST",
                                                    "/v1/ride/reconcile",
                                                    RideFlow.json(
                                                        "checked_uber",
                                                        true,
                                                        "operation",
                                                        operation));
                                              boolean saved = getSharedPreferences("ride", 0)
                                                  .edit()
                                                  .remove("pending").remove("lastRideState")
                                                  .putString("message", "Ready for a new ride.")
                                                  .commit();
                                              if (saved) runOnUiThread(this::refresh);
                                              else checkpointError();
                                            } catch (Exception ex) {
                                              checkpointError();
                                            }
                                          }))
                          .show();
                    });
              } catch (Exception ex) {
                checkpointError();
              }
            });
  }

  void checkpointError() {
    runOnUiThread(
        () ->
            Toast.makeText(
                    this,
                    "Couldn’t verify the checkpoint. Check the server connection.",
                    Toast.LENGTH_LONG)
                .show());
  }

  protected void onResume() {
    super.onResume();
    ui.post(repaint);
  }

  protected void onPause() {
    ui.removeCallbacks(repaint);
    super.onPause();
  }
}
