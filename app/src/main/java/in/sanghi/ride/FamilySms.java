package in.sanghi.ride;

import android.app.PendingIntent;
import android.content.*;
import android.net.Uri;
import android.telephony.SmsManager;
import androidx.work.*;
import org.json.JSONObject;

/** Resolve the verified family recipient before handing a single alert to the elder's SIM. */
public final class FamilySms extends Worker {
  public FamilySms(Context c, WorkerParameters p) { super(c,p); }
  @Override public Result doWork() {
    Context c = getApplicationContext();
    Data data = getInputData();
    String id = data.getString("event"), member = data.getString("member");
    if (!IncomingSms.enabled(c) || !IncomingSms.member(c).equals(member)) return Result.success();
    var prefs = IncomingSms.prefs(c);
    String key = "dispatch-"+id;
    if (prefs.contains(key)) return Result.success();
    try {
      JSONObject route = Backend.request("POST","/v1/family/activity",new JSONObject()
          .put("kind","message").put("action","sms_fraud").put("member",member).put("id",id)
          .put("at",data.getLong("at",0)).put("fraud_signal",data.getString("signal")));
      String number = route.getString("to");
      if (!number.matches("\\+[1-9][0-9]{6,14}") || !IncomingSms.enabled(c) || !IncomingSms.member(c).equals(member)) return Result.failure();
      String message = "Sangi SMS fraud warning: " + route.getString("reason") + " Please check in with your family member.";
      SmsManager manager = SmsManager.getDefault();
      var parts = manager.divideMessage(message);
      var callbacks = new java.util.ArrayList<PendingIntent>();
      for (int i=0;i<parts.size();i++) {
        Intent callback = new Intent(c,SmsSent.class).setData(Uri.parse("sangi:sms/"+id+"/"+i)).putExtra("event",id)
            .putExtra("member",member).putExtra("part",i).putExtra("total",parts.size());
        callbacks.add(PendingIntent.getBroadcast(c,0,callback,PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
      }
      // The modem handoff cannot be made atomic with local storage. On an ambiguous restart,
      // prefer one warning to sending the same chargeable text twice.
      if (!prefs.edit().putBoolean(key,true).commit()) return Result.retry();
      if (parts.size()==1) manager.sendTextMessage(number,null,message,callbacks.get(0),null);
      else manager.sendMultipartTextMessage(number,null,parts,callbacks,null);
      return Result.success();
    } catch (Backend.ResponseError error) {
      return error.status == 429 || error.status >= 500 ? Result.retry() : Result.failure();
    } catch (SecurityException | IllegalArgumentException | UnsupportedOperationException error) {
      SmsSent.queue(c, member, id, 0, 1, false);
      IncomingSms.notify(c,id,false,"Could not send the warning. Check SMS permission and the default SMS SIM.");
      return Result.failure();
    } catch (Exception error) { return Result.retry(); }
  }
}
