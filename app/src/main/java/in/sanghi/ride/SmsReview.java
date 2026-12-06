package in.sanghi.ride;

import android.content.Context;
import androidx.work.*;
import org.json.*;

public final class SmsReview extends Worker {
  public SmsReview(Context c, WorkerParameters p) { super(c,p); }
  static synchronized void alert(Context c, Data input, String signal) {
    String id = input.getString("event");
    if (!IncomingSms.enabled(c) || !IncomingSms.member(c).equals(input.getString("member"))) return;
    var prefs = IncomingSms.prefs(c);
    if (!prefs.contains("warned-"+id)) {
      var voice = new OneTimeWorkRequest.Builder(SmsVoice.class).setInputData(new Data.Builder()
          .putString("member",input.getString("member")).putString("event",id).build()).build();
      WorkManager.getInstance(c).enqueueUniqueWork("sms-voice-"+id,ExistingWorkPolicy.KEEP,voice);
      prefs.edit().putBoolean("warned-"+id,true).apply();
    }
    Data family = new Data.Builder().putString("event",id).putString("member",input.getString("member"))
        .putString("signal",signal).putLong("at",input.getLong("at",0)).build();
    IncomingSms.enqueue(c,"family-sms-"+id,FamilySms.class,family);
  }
  @Override public Result doWork() {
    Context c = getApplicationContext();
    Data d = getInputData();
    String id = d.getString("event");
    var file = PendingSms.file(c,id);
    if (!IncomingSms.enabled(c) || !IncomingSms.member(c).equals(d.getString("member"))) {
      file.delete();
      return Result.success();
    }
    try {
      JSONObject response = Backend.request("POST","/v1/safety/sms-review",new JSONObject()
          .put("text",PendingSms.load(c,id)).put("signals",new JSONArray(d.getString("signals"))));
      if ("high_risk".equals(response.optString("level"))) alert(c,d,response.getString("signal"));
      else if (response.optBoolean("unavailable")) return Result.retry();
      file.delete();
      return Result.success();
    } catch (Backend.ResponseError error) {
      if (error.status == 429 || error.status >= 500) return Result.retry();
      file.delete();
      return Result.failure();
    } catch (Exception error) { return Result.retry(); }
  }
}
