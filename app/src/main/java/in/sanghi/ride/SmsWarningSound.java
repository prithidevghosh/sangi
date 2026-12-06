package in.sanghi.ride;

import android.content.*;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;

/** Android's notification player can read only Sangi's fixed public warning, never message data. */
public final class SmsWarningSound extends ContentProvider {
  @Override public boolean onCreate() { return true; }
  @Override public String getType(Uri uri) { return "/warning.wav".equals(uri.getPath()) ? "audio/wav" : null; }
  @Override public AssetFileDescriptor openAssetFile(Uri uri,String mode) throws FileNotFoundException {
    if (!"r".equals(mode) || getType(uri)==null) throw new FileNotFoundException();
    Context c = getContext();
    var file = SmsVoice.recording(c);
    synchronized (SmsVoice.class) {
      if (file.isFile()) return new AssetFileDescriptor(
          ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY),0,file.length());
    }
    return c.getResources().openRawResourceFd(R.raw.sangi_sms_warning);
  }
  @Override public Cursor query(Uri u,String[] p,String s,String[] a,String o) { return null; }
  @Override public Uri insert(Uri u,ContentValues v) { throw new UnsupportedOperationException(); }
  @Override public int update(Uri u,ContentValues v,String s,String[] a) { throw new UnsupportedOperationException(); }
  @Override public int delete(Uri u,String s,String[] a) { throw new UnsupportedOperationException(); }
}
