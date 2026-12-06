package in.sanghi.ride;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.*;
import java.security.KeyStore;
import java.nio.charset.StandardCharsets;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Holds masked text only until the background review finishes, under a non-exportable key. */
final class PendingSms {
  private static final String ALIAS = "sangi-sms-review-v1";
  private static synchronized SecretKey key() throws Exception {
    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    store.load(null);
    if (!store.containsAlias(ALIAS)) {
      var generator = KeyGenerator.getInstance("AES","AndroidKeyStore");
      generator.init(new KeyGenParameterSpec.Builder(ALIAS,
          KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
          .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
          .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
      generator.generateKey();
    }
    return (SecretKey) store.getKey(ALIAS,null);
  }
  static AtomicFile file(Context c, String id) {
    return new AtomicFile(new File(c.getNoBackupFilesDir(),"pending-sms-"+id));
  }
  static void save(Context c,String id,String text) throws Exception {
    var cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.ENCRYPT_MODE,key());
    byte[] sealed = cipher.doFinal(text.getBytes(StandardCharsets.UTF_8));
    var file = file(c,id);
    var out = file.startWrite();
    try {
      out.write(cipher.getIV());
      out.write(sealed);
      file.finishWrite(out);
    } catch (IOException error) { file.failWrite(out); throw error; }
  }
  static String load(Context c,String id) throws Exception {
    byte[] sealed = file(c,id).readFully();
    var cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,sealed,0,12));
    return new String(cipher.doFinal(sealed,12,sealed.length-12),StandardCharsets.UTF_8);
  }
}
