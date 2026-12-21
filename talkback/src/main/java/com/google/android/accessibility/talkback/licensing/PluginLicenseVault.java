package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class PluginLicenseVault {
  private static final String PREFS = "meridian.plugin.vault";
  private static final String KEY_UNLOCKED = "unlocked";
  private static final String KEY_ALIAS = "meridian.plugin.vault.v1";
  private static final String ROOT_DIR = "meridian-plugins";
  private static final String ENC_SUFFIX = ".menc";
  private static final int GCM_IV_LEN = 12;
  private static final int GCM_TAG_BITS = 128;
  private static final Object LOCK = new Object();

  private PluginLicenseVault() {}

  private static SecretKey vaultKey() throws Exception {
    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    store.load(null);
    if (store.containsAlias(KEY_ALIAS)) {
      return (SecretKey) store.getKey(KEY_ALIAS, null);
    }
    KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
    gen.initialize(new KeyGenParameterSpec.Builder(
        KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build());
    return gen.generateKey();
  }

  private static boolean isProtectedPlugin(String pluginId) {
    return pluginId != null
        && !pluginId.equals("braille_keyboard")
        && !pluginId.equals("vietnamese_keyboard");
  }

  private static boolean isDexFile(String name) {
    return name.matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex");
  }

  static void onVerifiedLicenseState(Context context, boolean active) {
    if (context == null) return;
    synchronized (LOCK) {
      SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
      boolean unlocked = prefs.getBoolean(KEY_UNLOCKED, true);
      if (unlocked == active) return;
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
              if (active) {
                unlockDir(verDir, key);
              } else {
                lockDir(verDir, key);
              }
            }
          }
        }
        prefs.edit().putBoolean(KEY_UNLOCKED, active).apply();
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
      if (!tmp.renameTo(out)) {
        tmp.delete();
        continue;
      }
      f.setWritable(true);
      f.delete();
    }
  }

  private static void unlockDir(File dir, SecretKey key) throws Exception {
    File[] files = dir.listFiles();
    if (files == null) return;
    for (File f : files) {
      if (!f.isFile() || !f.getName().endsWith(ENC_SUFFIX)) continue;
      String plainName = f.getName().substring(0, f.getName().length() - ENC_SUFFIX.length());
      if (!isDexFile(plainName)) continue;
      File out = new File(dir, plainName);
      byte[] blob = readAll(f);
      if (blob.length < 4 + GCM_IV_LEN + 16) continue;
      int ivLen = ByteBuffer.wrap(blob, 0, 4).getInt();
      if (ivLen != GCM_IV_LEN || 4 + ivLen >= blob.length) continue;
      byte[] iv = new byte[ivLen];
      System.arraycopy(blob, 4, iv, 0, ivLen);
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
      byte[] plain = cipher.doFinal(blob, 4 + ivLen, blob.length - 4 - ivLen);
      File tmp = new File(dir, out.getName() + ".tmp");
      try (FileOutputStream fos = new FileOutputStream(tmp)) {
        fos.write(plain);
        fos.getFD().sync();
      }
      tmp.setReadOnly();
      if (!tmp.renameTo(out)) {
        tmp.delete();
        continue;
      }
      out.setReadOnly();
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
