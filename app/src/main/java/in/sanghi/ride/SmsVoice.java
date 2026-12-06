package in.sanghi.ride;

import android.content.Context;
import android.util.*;
import androidx.work.*;
import java.io.File;
import org.json.JSONObject;

/** Prepare the Sangi voice that Android will play under the user's notification sound settings. */
public final class SmsVoice extends Worker {
  public SmsVoice(Context c, WorkerParameters p) { super(c,p); }
  static File recording(Context c) { return new File(c.getNoBackupFilesDir(),"sangi-spoken-sms.wav"); }

  @Override public Result doWork() {
    Context c = getApplicationContext();
    Data data = getInputData();
    if (!current(c,data)) return Result.success();
    try {
      JSONObject response = Backend.request("POST","/v1/safety/sms-warning-voice",new JSONObject());
      byte[] wav = Base64.decode(response.getString("wav"),Base64.DEFAULT);
      if (wav.length > 44 && wav.length <= 864044 && wav[0]=='R' && wav[1]=='I' && wav[2]=='F' && wav[3]=='F') {
        synchronized (SmsVoice.class) {
          var file = new AtomicFile(recording(c));
          var out = file.startWrite();
          try { out.write(wav); file.finishWrite(out); }
          catch (java.io.IOException e) { file.failWrite(out); throw e; }
        }
      }
    } catch (Exception unavailable) {
      // The provider can always serve the bundled, transcript-verified Gemini Live recording.
    }
    if (current(c,data))
      IncomingSms.notify(c,data.getString("event"),true,"Do not reply, open a link, or share a code.");
    return Result.success();
  }
  private static boolean current(Context c,Data d) {
    return IncomingSms.enabled(c) && IncomingSms.member(c).equals(d.getString("member"));
  }
}
