package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import com.google.android.accessibility.talkback.appstore.PluginManager;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.security.KeyStore;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class PluginLicenseVault {
  private static final String PREFS = "meridian.plugin.vault";
  private static final String KEY_SEALED_VERSION = "sealed_v";
  private static final int CURRENT_SEALED_VERSION = 2;
  private static final String KEY_ALIAS = "meridian.plugin.vault.v1";
  private static final String ROOT_DIR = "meridian-plugins";
  public static final String ENC_SUFFIX = ".menc";
  private static final int GCM_IV_LEN = 12;
  private static final int GCM_TAG_BITS = 128;
  private static final Object LOCK = new Object();
  private static volatile SecretKey cachedKey;
  private static final ExecutorService SEAL_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
    Thread t = new Thread(r, "m-vault");
    t.setDaemon(true);
    t.setPriority(Thread.MIN_PRIORITY);
    return t;
  });

  private PluginLicenseVault() {}

  private static SecretKey vaultKey() throws Exception {
    SecretKey existing = cachedKey;
    if (existing != null) return existing;
    synchronized (LOCK) {
      if (cachedKey != null) return cachedKey;
      KeyStore store = KeyStore.getInstance("AndroidKeyStore");
      store.load(null);
      SecretKey key;
      if (store.containsAlias(KEY_ALIAS)) {
        key = (SecretKey) store.getKey(KEY_ALIAS, null);
      } else {
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(
            KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build());
        key = gen.generateKey();
      }
      cachedKey = key;
      return key;
    }
  }

  public static boolean isProtectedPlugin(String pluginId) {
    return pluginId != null
        && !pluginId.equals("braille_keyboard")
        && !pluginId.equals("vietnamese_keyboard");
  }

  public static boolean isDexFile(String name) {
    return name != null && name.matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex");
  }

  public static String encryptedName(String dexName) {
    return dexName + ENC_SUFFIX;
  }

  public static void sealDirectory(File dir) {
    if (dir == null || !dir.isDirectory()) return;
    synchronized (LOCK) {
      try {
        lockDir(dir, vaultKey());
      } catch (Exception ignored) {
      }
    }
  }

  public static byte[] decryptDexToMemory(File encFile) throws Exception {
    byte[] blob = readAll(encFile);
    if (blob.length < 4 + GCM_IV_LEN + 16) {
      throw new IllegalArgumentException("Invalid encrypted dex payload");
    }
    int ivLen = ByteBuffer.wrap(blob, 0, 4).getInt();
    if (ivLen != GCM_IV_LEN || 4 + ivLen >= blob.length) {
      throw new IllegalArgumentException("Invalid encrypted dex IV length");
    }
    byte[] iv = new byte[ivLen];
    System.arraycopy(blob, 4, iv, 0, ivLen);
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.DECRYPT_MODE, vaultKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
    return cipher.doFinal(blob, 4 + ivLen, blob.length - 4 - ivLen);
  }

  public static void ensureAllSealedAsync(Context context) {
    if (context == null) return;
    Context app = context.getApplicationContext();
    Context target = app != null ? app : context;
    SEAL_EXECUTOR.execute(() -> ensureAllSealed(target, false));
  }

  static void onVerifiedLicenseState(Context context, boolean active) {
    if (context == null) return;
    ensureAllSealed(context, true);
    if (!active) {
      PluginManager.evictProtectedLoaders();
    }
  }

  private static void ensureAllSealed(Context context, boolean forceScan) {
    synchronized (LOCK) {
      SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
      if (!forceScan && prefs.getInt(KEY_SEALED_VERSION, 0) >= CURRENT_SEALED_VERSION) {
        return;
      }
      try {
        SecretKey key = vaultKey();
        File[] roots = new File[] {
            new File(context.getFilesDir(), ROOT_DIR),
            new File(context.getNoBackupFilesDir(), ROOT_DIR)
        };
        for (File root : roots) {
          if (!root.isDirectory()) continue;
          File[] plugins = root.listFiles();
          if (plugins == null) continue;
          for (File pluginDir : plugins) {
            if (!pluginDir.isDirectory() || !isProtectedPlugin(pluginDir.getName())) continue;
            File[] versions = pluginDir.listFiles();
            if (versions == null) continue;
            for (File verDir : versions) {
              if (!verDir.isDirectory()) continue;
              lockDir(verDir, key);
            }
          }
        }
        prefs.edit().putInt(KEY_SEALED_VERSION, CURRENT_SEALED_VERSION).apply();
      } catch (Exception ignored) {
      }
    }
  }

  private static void lockDir(File dir, SecretKey key) throws Exception {
    File[] files = dir.listFiles();
    if (files == null) return;
    for (File f : files) {
      if (!f.isFile() || !isDexFile(f.getName())) continue;
      File out = new File(dir, f.getName() + ENC_SUFFIX);
      if (out.isFile() && out.length() >= 4 + GCM_IV_LEN + 16) {
        f.setWritable(true);
        f.delete();
        continue;
      }
      byte[] plain = readAll(f);
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key);
      byte[] iv = cipher.getIV();
      byte[] encrypted = cipher.doFinal(plain);
      File tmp = new File(dir, out.getName() + ".tmp");
      try (FileOutputStream fos = new FileOutputStream(tmp)) {
        fos.write(ByteBuffer.allocate(4 + iv.length).putInt(iv.length).put(iv).array());
        fos.write(encrypted);
        fos.getFD().sync();
      }
      tmp.setReadOnly();
      if (!tmp.renameTo(out)) {
        tmp.delete();
        continue;
      }
      out.setReadOnly();
      f.setWritable(true);
      f.delete();
    }
  }

  private static byte[] readAll(File f) throws Exception {
    byte[] data = new byte[(int) f.length()];
    try (FileInputStream fis = new FileInputStream(f)) {
      int pos = 0;
      while (pos < data.length) {
        int n = fis.read(data, pos, data.length - pos);
        if (n < 0) break;
        pos += n;
      }
    }
    return data;
  }
}
