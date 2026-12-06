package in.sanghi.ride;

import android.app.Activity;
import android.content.*;
import androidx.work.*;
import org.json.JSONObject;

public final class SmsSent extends BroadcastReceiver {
  @Override public void onReceive(Context c, Intent intent) {
    String id = intent.getStringExtra("event");
    boolean sent = getResultCode() == Activity.RESULT_OK;
    queue(c, intent.getStringExtra("member"), id, intent.getIntExtra("part", 0),
        intent.getIntExtra("total", 1), sent);
    if (!sent) IncomingSms.notify(c, id, false,
        "The phone could not send the fraud warning. Please call your family member.");
  }

  static void queue(Context c, String member, String id, int part, int total, boolean sent) {
    if (member == null || !member.equals(IncomingSms.member(c))) return;
    Data data = new Data.Builder().putString("member", member).putString("event", id)
        .putInt("part", part).putInt("total", total).putBoolean("sent", sent).build();
    IncomingSms.enqueue(c, "sms-receipt-" + id + "-" + part, Receipt.class, data);
  }

  public static final class Receipt extends Worker {
    public Receipt(Context c, WorkerParameters params) { super(c, params); }
    @Override public Result doWork() {
      Data data = getInputData();
      String member = data.getString("member");
      if (!IncomingSms.member(getApplicationContext()).equals(member)) return Result.success();
      try {
        JSONObject body = RideFlow.json("member", member, "part", data.getInt("part", 0),
            "total", data.getInt("total", 1), "sent", data.getBoolean("sent", false));
        Backend.request("POST", "/v1/family/activity/" + data.getString("event") + "/sms-receipt", body);
        return Result.success();
      } catch (Backend.ResponseError e) {
        return e.status == 429 || e.status >= 500 ? Result.retry() : Result.failure();
      } catch (Exception e) { return Result.retry(); }
    }
  }
}
