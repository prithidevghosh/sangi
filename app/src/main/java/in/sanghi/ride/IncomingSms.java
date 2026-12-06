package in.sanghi.ride;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import android.provider.Telephony;
import android.widget.Toast;
import androidx.work.*;
import org.json.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Only Android's protected SMS broadcast reaches this receiver. No inbox history is queried. */
public final class IncomingSms extends BroadcastReceiver {
  static final int PERMISSION_REQUEST = 75;
  static final String CHANNEL = "incoming_sms_sangi_voice";

  static SharedPreferences prefs(Context c) { return c.getSharedPreferences("sms_protection", 0); }
  static String member(Context c) { return c.getSharedPreferences("family", 0).getString("member", ""); }
  static boolean enabled(Context c) {
    return !member(c).isEmpty() && member(c).equals(prefs(c).getString("enabled_member", ""));
  }
  static void settings(Activity a) {
    if (!FamilySharing.require(a)) return;
    boolean on = enabled(a);
    new AlertDialog.Builder(a).setTitle("Incoming SMS protection")
        .setMessage("Sangi checks each new SMS with Gemini. Numbers, email addresses and web links are masked. If a message looks like fraud, Sangi speaks a warning and texts the family number linked in your dashboard using this phone’s SIM. Carrier SMS charges may apply.")
        .setNegativeButton("Close", null).setPositiveButton(on ? "Turn off" : "Turn on", (d,w) -> {
          if (on) { prefs(a).edit().remove("enabled_member").apply(); return; }
          String[] permissions = Build.VERSION.SDK_INT >= 33
              ? new String[]{Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS, Manifest.permission.POST_NOTIFICATIONS}
              : new String[]{Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS};
          a.requestPermissions(permissions, PERMISSION_REQUEST);
        }).show();
  }
  static void finishSetup(Activity a) {
    boolean granted = a.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        && a.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        && a.getSystemService(NotificationManager.class).areNotificationsEnabled() && !member(a).isEmpty();
    if (granted) prefs(a).edit().putString("enabled_member", member(a)).apply();
    Toast.makeText(a, granted ? "Incoming SMS protection is on." :
        "Allow SMS and notifications in Android app settings, then turn on SMS protection.", Toast.LENGTH_LONG).show();
  }

  static String mask(String input) {
    return input.replaceAll("(?i)(?:https?://|www\\.)\\S+", "[link]")
        .replaceAll("[\\w.+-]+@[\\w.-]+", "[address]")
        .replaceAll("(?i)\\b[A-Z]{5}\\d{4}[A-Z]\\b", "[ID]")
        .replaceAll("\\p{Nd}(?:[ ()+.-]*\\p{Nd})*", "[number]");
  }

  @Override public void onReceive(Context c, Intent intent) {
    if (!Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(intent.getAction()) || !enabled(c)) return;
    PendingResult pending = goAsync();
    new Thread(() -> {
      try { receive(c, intent); }
      catch (Exception error) {
        notify(c,"sms-unavailable",false,"Sangi could not finish checking an incoming text.");
      } finally { pending.finish(); }
    }, "sangi-incoming-sms").start();
  }

  private void receive(Context c, Intent intent) throws Exception {
    var parts = Telephony.Sms.Intents.getMessagesFromIntent(intent);
    if (parts == null || parts.length == 0) return;
    StringBuilder text = new StringBuilder();
    for (var part : parts) if (part != null && part.getMessageBody() != null) text.append(part.getMessageBody());
    if (text.toString().isBlank()) return;
    var first = parts[0];
    String key = member(c) + "|" + first.getOriginatingAddress() + "|" + first.getTimestampMillis() + "|" + text;
    String id = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    String original = text.toString();
    String masked = mask(original);
    var observations = MessageSignals.inspect(original);
    String local = "";
    try (var stream = c.getAssets().open("message_policy.json");
         var scanner = new Scanner(stream, "UTF-8").useDelimiter("\\A")) {
      JSONArray policy = new JSONArray(scanner.next());
      for (int i=0;i<policy.length();i++) {
        JSONObject rule = policy.getJSONObject(i);
        if ("high_risk".equals(rule.getString("level")) && observations.contains(rule.getString("signal"))) {
          local = rule.getString("signal");
          break;
        }
      }
    } catch (Exception ignored) {}
    var data = new Data.Builder().putString("event",id).putString("member",member(c))
        .putLong("at",System.currentTimeMillis()/1000).putString("signals",new JSONArray(observations).toString());
    if (!local.isEmpty()) SmsReview.alert(c, data.build(), local);
    PendingSms.save(c,id,masked.substring(0,Math.min(12000,masked.length())));
    enqueue(c, "review-"+id, SmsReview.class, data.build()).getResult().get();

  }

  static Operation enqueue(Context c, String key, Class<? extends ListenableWorker> worker, Data data) {
    var request = new OneTimeWorkRequest.Builder(worker).setInputData(data)
        .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build();
    return WorkManager.getInstance(c).enqueueUniqueWork(key, ExistingWorkPolicy.KEEP, request);
  }

  static void notify(Context c, String id, boolean warning, String message) {
    var manager = c.getSystemService(NotificationManager.class);
    String channel = warning ? CHANNEL : "sms_delivery_v1";
    var config = new NotificationChannel(channel, warning ? "Spoken SMS fraud warnings" : "Family SMS status",
        warning ? NotificationManager.IMPORTANCE_HIGH : NotificationManager.IMPORTANCE_DEFAULT);
    if (warning) config.setSound(Uri.parse("content://" + c.getPackageName() + ".smsvoice/warning.wav"),
        new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
    manager.createNotificationChannel(config);
    var notification = new Notification.Builder(c,channel).setSmallIcon(R.drawable.mark)
        .setContentIntent(PendingIntent.getActivity(c,0,new Intent(c,Home.class),PendingIntent.FLAG_IMMUTABLE))
        .setContentTitle(warning ? "Likely SMS fraud" : "Family SMS alert")
        .setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message))
        .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).build();
    manager.notify(id,warning ? 1 : 2,notification);
  }
}
