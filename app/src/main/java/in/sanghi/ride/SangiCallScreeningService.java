package in.sanghi.ride;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.telecom.Call;
import android.telecom.CallScreeningService;
import android.telecom.Connection;

public final class SangiCallScreeningService extends CallScreeningService {
  static final String WARNINGS = "sangi_call_warnings";
  static final String CHECKS = "sangi_call_checks";
  static final int NOTICE = 86;

  @Override public void onScreenCall(Call.Details details) {
    if (Build.VERSION.SDK_INT < 29) {
      respondToCall(details, new CallResponse.Builder().build());
      return;
    }
    if (details.getCallDirection() != Call.Details.DIRECTION_INCOMING) return;
    // Release Telecom immediately, including when notifications are disabled or the phone is offline.
    respondToCall(details, new CallResponse.Builder().build());
    if (!FamilySharing.linked(this)) return;
    int verification = Build.VERSION.SDK_INT >= 30 ? details.getCallerNumberVerificationStatus()
        : Connection.VERIFICATION_STATUS_NOT_VERIFIED;
    String carrier = verification == Connection.VERIFICATION_STATUS_FAILED ? "failed"
        : verification == Connection.VERIFICATION_STATUS_PASSED ? "passed" : "unavailable";
    FamilyEvent.detailed(this, "call", "screened", true, RideFlow.json("carrier", carrier));
    CallProtection.observe(this, carrier);
    if (Voice.active != null) {
      if (Voice.active.live != null) Voice.active.live.endReason = "incoming_call";
      stopService(new Intent(this, Voice.class));
    }
    boolean suspicious = carrier.equals("failed");
    NotificationManager manager = getSystemService(NotificationManager.class);
    if (manager == null || !manager.areNotificationsEnabled()
        || (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED)) return;
    String channelId = suspicious ? WARNINGS : CHECKS;
    manager.createNotificationChannel(new NotificationChannel(channelId,
        suspicious ? "Caller-ID warnings" : "Check an incoming call",
        suspicious ? NotificationManager.IMPORTANCE_HIGH : NotificationManager.IMPORTANCE_LOW));
    PendingIntent check = PendingIntent.getActivity(this, 0, new Intent(this, CallCheckActivity.class),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    String detail = suspicious ? "The carrier’s caller-number check failed. Tap for help before sharing anything."
        : "Tap if the caller asks for a code, a payment or access to your phone.";
    manager.notify(NOTICE, new Notification.Builder(this, channelId)
        .setSmallIcon(R.drawable.mark).setContentTitle(suspicious ? "Caller ID may be spoofed" : "Check this call")
        .setContentText(detail).setStyle(new Notification.BigTextStyle().bigText(detail))
        .setContentIntent(check).setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).build());
  }
}
