package in.sanghi.ride;

import android.app.Activity;
import android.content.*;

public final class SmsSent extends BroadcastReceiver {
  @Override public void onReceive(Context c, Intent intent) {
    if (getResultCode() != Activity.RESULT_OK)
      IncomingSms.notify(c,intent.getStringExtra("event"),false,
          "The phone could not send the fraud warning. Please call your family member.");
  }
}
