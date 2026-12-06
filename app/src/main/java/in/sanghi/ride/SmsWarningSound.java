package in.sanghi.ride;

import android.content.*;
import android.util.AtomicFile;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;

/** Android's notification player can read only Sangi's fixed public warning, never message data. */
public final class SmsWarningSound extends ContentProvider {
  @Override public boolean onCreate() { return true; }
  @Override public String getType(Uri uri) { return "/warning.wav".equals(uri.getPath()) ? "audio/wav" : null; }
  @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws FileNotFoundException {
    if (!"r".equals(mode) || getType(uri)==null) throw new FileNotFoundException();
    Context c = getContext();
    synchronized (SmsVoice.class) {
      var live = SmsVoice.recording(c);
      if (live.isFile()) return ParcelFileDescriptor.open(live,ParcelFileDescriptor.MODE_READ_ONLY);
      var fallback = new AtomicFile(new java.io.File(c.getCacheDir(),"bundled-sangi-sms.wav"));
      if (!fallback.getBaseFile().isFile()) {
        try (var input = c.getResources().openRawResource(R.raw.sangi_sms_warning)) {
          var out = fallback.startWrite();
          try {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) out.write(buffer,0,count);
            fallback.finishWrite(out);
          } catch (java.io.IOException error) { fallback.failWrite(out); throw error; }
        } catch (java.io.IOException error) {
          throw new FileNotFoundException("The bundled Sangi warning could not be opened");
        }
      }
      return ParcelFileDescriptor.open(fallback.getBaseFile(),ParcelFileDescriptor.MODE_READ_ONLY);
    }
  }
  @Override public Cursor query(Uri u,String[] p,String s,String[] a,String o) { return null; }
  @Override public Uri insert(Uri u,ContentValues v) { throw new UnsupportedOperationException(); }
  @Override public int update(Uri u,ContentValues v,String s,String[] a) { throw new UnsupportedOperationException(); }
  @Override public int delete(Uri u,String s,String[] a) { throw new UnsupportedOperationException(); }
}
