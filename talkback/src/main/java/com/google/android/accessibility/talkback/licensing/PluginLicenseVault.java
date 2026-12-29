package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.core.os.UserManagerCompat;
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
  private static final int CURRENT_SEALED_VERSION = 3;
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
        && !pluginId.equals("vietnamese_keyboard")
        && !pluginId.equals("vnspeak_tts")
        && !pluginId.equals("meridian_vnspeak");
  }

  public static boolean isAssetSealablePlugin(String pluginId) {
    return isProtectedPlugin(pluginId) && !"meridian_vnspeak".equals(pluginId);
  }

  public static boolean isDexFile(String name) {
    return name != null && name.matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex");
  }

  public static boolean isProtectedAssetFile(String name) {
    if (name == null) return false;
    String lower = name.toLowerCase(java.util.Locale.ROOT);
    if (lower.endsWith(ENC_SUFFIX) || lower.equals("manifest.json")) return false;
    return lower.endsWith(".tflite") || lower.endsWith(".wav") || lower.endsWith(".json");
  }

  public static String encryptedName(String fileName) {
    return fileName + ENC_SUFFIX;
  }

  public static void sealDirectory(File dir) {
    sealDirectory(dir, null);
  }

  public static void sealDirectory(File dir, String pluginId) {
    if (dir == null || !dir.isDirectory()) return;
    synchronized (LOCK) {
      try {
        lockDir(dir, vaultKey(), pluginId);
      } catch (Exception ignored) {
      }
    }
  }

  public static void sealForInstall(File dir, String pluginId) throws java.io.IOException {
    synchronized (LOCK) {
      try {
        lockDir(dir, vaultKey(), pluginId);
      } catch (Exception failure) {
        throw new java.io.IOException("Không thể bảo vệ dữ liệu tiện ích.", failure);
      }
    }
  }

  public static byte[] decryptDexToMemory(File encFile) throws Exception {
    return decryptBytesToMemory(encFile);
  }

  public static byte[] decryptBytesToMemory(File encFile) throws Exception {
    byte[] blob = readAll(encFile);
    if (blob.length < 4 + GCM_IV_LEN + 16) {
      throw new IllegalArgumentException("Invalid encrypted payload");
    }
    int ivLen = ByteBuffer.wrap(blob, 0, 4).getInt();
    if (ivLen != GCM_IV_LEN || 4 + ivLen >= blob.length) {
      throw new IllegalArgumentException("Invalid encrypted IV length");
    }
    byte[] iv = new byte[ivLen];
    System.arraycopy(blob, 4, iv, 0, ivLen);
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.DECRYPT_MODE, vaultKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
    return cipher.doFinal(blob, 4 + ivLen, blob.length - 4 - ivLen);
  }

  public static File materializeDecryptedAsset(
      Context context, String pluginId, String relativePath, File encFile) throws Exception {
    File cacheRoot = new File(context.getCacheDir(), "meridian-asset-vault").getCanonicalFile();
    File out = new File(new File(cacheRoot, pluginId), relativePath).getCanonicalFile();
    if (!out.getPath().startsWith(cacheRoot.getPath() + File.separator)) {
      throw new IllegalArgumentException("Invalid asset path");
    }
    if (out.isFile() && out.length() > 0L && out.lastModified() >= encFile.lastModified()) {
      return out;
    }
    File parent = out.getParentFile();
    if (parent != null) parent.mkdirs();
    byte[] plain = decryptBytesToMemory(encFile);
    File tmp = File.createTempFile("asset-", ".tmp", parent);
    try {
      try (FileOutputStream fos = new FileOutputStream(tmp)) {
        fos.write(plain);
        fos.getFD().sync();
      }
      if (!tmp.renameTo(out)) throw new IllegalStateException("Failed to stage decrypted asset");
    } finally {
      tmp.delete();
    }
    return out;
  }

  private static boolean isUserUnlocked(Context context) {
    if (context == null) return false;
    Context app = context.getApplicationContext();
    return UserManagerCompat.isUserUnlocked(app != null ? app : context);
  }

  public static void clearDecryptedAssetCache(Context context) {
    if (!isUserUnlocked(context)) return;
    try {
      deleteRecursive(new File(context.getCacheDir(), "meridian-asset-vault"));
    } catch (IllegalStateException ignored) {
    }
  }

  private static void deleteRecursive(File target) {
    if (target == null || !target.exists()) return;
    if (target.isDirectory()) {
      File[] children = target.listFiles();
      if (children != null) {
        for (File child : children) deleteRecursive(child);
      }
    }
    target.setWritable(true);
    target.delete();
  }

  public static void ensureAllSealedAsync(Context context) {
    if (context == null) return;
    Context app = context.getApplicationContext();
    Context target = app != null ? app : context;
    if (!isUserUnlocked(target)) return;
    SEAL_EXECUTOR.execute(() -> ensureAllSealed(target, false));
  }

  static void onVerifiedLicenseState(Context context, boolean active) {
    if (!isUserUnlocked(context)) return;
    ensureAllSealed(context, true);
    if (!active) {
      PluginManager.evictProtectedLoaders();
      clearDecryptedAssetCache(context);
      purgeUnlicensedDownloadedModelsAsync(context);
    } else {
      PluginManager.evictDisallowedLoaders(context);
    }
  }

  private static void purgeUnlicensedDownloadedModelsAsync(Context context) {
    Context app = context.getApplicationContext();
    Context target = app != null ? app : context;
    SEAL_EXECUTOR.execute(() -> purgeUnlicensedDownloadedModels(target));
  }

  private static void purgeUnlicensedDownloadedModels(Context context) {
    if (!isUserUnlocked(context)) return;
    if (AccountSession.hasValidLicense(context)) return;
    for (File root : new File[] {context.getNoBackupFilesDir(), context.getFilesDir()}) {
      if (root == null || AccountSession.hasValidLicense(context)) return;
      purgeManagedFiles(root);
    }
  }

  static void purgeManagedFiles(File root) {
    String[] files = {
        "assistant_voice/kokoro_vi.onnx", "assistant_voice/sea_g2p.bin",
        "offline-ocr-v1/inference.onnx", "offline-ocr-v1/tessdata/vie.traineddata",
        "vietocr-v1/encoder.onnx", "vietocr-v1/decoder.onnx", "vietocr-v1/vietocr.json",
        "recognition-models-v1/currency.tflite", "recognition-models-v1/objects.tflite",
        "recognition-models-v1/guided-objects-lite2.tflite",
        "meridian-native-cache/libopencv_java4.so",
        "models/demucs-4stems-49fcb820b3fa39937e955dda5cef1ad35dec1f7c.onnx",
        "models/UVR-MDX-NET-Voc_FT-2ea6124-fp16acc.tflite",
        "models/melband-roformer-kim-d9d3f27-int8.onnx",
        "models/scnet-small-8b5c0b0-T476-f16w.onnx"
    };
    for (String path : files) {
      for (String suffix : new String[] {"", ".tmp", ".part", ENC_SUFFIX, ENC_SUFFIX + ".tmp"}) {
        File file = new File(root, path + suffix);
        if (file.isFile()) file.delete();
      }
    }
    deleteRecursive(new File(root, "assistant_greetings_cache"));
    File[] models = new File(root, "local-tts").listFiles();
    if (models == null) return;
    for (File model : models) {
      File[] versions = model.listFiles();
      if (versions == null) continue;
      for (File version : versions) {
        if (version.getName().matches("remote-[0-9]+-[a-f0-9]{24}")
            && new File(version, "installed").isFile() && new File(version, "release.json").isFile()) {
          deleteRecursive(version);
        }
      }
    }
  }

  public static void sealRecognitionModel(Context context, File model) throws Exception {
    if (!model.getParentFile().equals(new File(context.getNoBackupFilesDir(), "recognition-models-v1"))
        || !model.getName().endsWith(".tflite") || model.length() > 8L * 1024 * 1024) return;
    if (!AccountSession.hasValidLicense(context)) {
      model.delete();
      throw new java.io.IOException("Bản quyền đã hết hạn.");
    }
    encryptSingleFile(model, vaultKey());
  }

  private static void ensureAllSealed(Context context, boolean forceScan) {
    if (!isUserUnlocked(context)) return;
    synchronized (LOCK) {
      try {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!forceScan && prefs.getInt(KEY_SEALED_VERSION, 0) >= CURRENT_SEALED_VERSION) {
          return;
        }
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
              lockDir(verDir, key, pluginDir.getName());
            }
          }
        }
        prefs.edit().putInt(KEY_SEALED_VERSION, CURRENT_SEALED_VERSION).apply();
      } catch (Exception ignored) {
      }
    }
  }

  private static void lockDir(File dir, SecretKey key, String pluginId) throws Exception {
    File[] files = dir.listFiles();
    if (files == null) return;
    for (File f : files) {
      if (!f.isFile() || !isDexFile(f.getName())) continue;
      encryptSingleFile(f, key);
    }
    if (pluginId == null || isAssetSealablePlugin(pluginId)) {
      File assetsDir = new File(dir, "assets");
      if (assetsDir.isDirectory()) {
        lockAssetsTree(assetsDir, key);
      }
    }
  }

  private static void lockAssetsTree(File dir, SecretKey key) throws Exception {
    File[] files = dir.listFiles();
    if (files == null) return;
    for (File f : files) {
      if (f.isDirectory()) {
        lockAssetsTree(f, key);
      } else if (f.isFile() && isProtectedAssetFile(f.getName())) {
        encryptSingleFile(f, key);
      }
    }
  }

  private static void encryptSingleFile(File f, SecretKey key) throws Exception {
    File dir = f.getParentFile();
    if (dir == null) return;
    File out = new File(dir, f.getName() + ENC_SUFFIX);
    byte[] plain = readAll(f);
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.ENCRYPT_MODE, key);
    byte[] iv = cipher.getIV();
    byte[] encrypted = cipher.doFinal(plain);
    File tmp = new File(dir, out.getName() + ".tmp");
    try {
      try (FileOutputStream fos = new FileOutputStream(tmp)) {
        fos.write(ByteBuffer.allocate(4 + iv.length).putInt(iv.length).put(iv).array());
        fos.write(encrypted);
        fos.getFD().sync();
      }
      tmp.setReadOnly();
      if (!tmp.renameTo(out)) throw new java.io.IOException("Không thể lưu tệp tiện ích.");
    } finally {
      tmp.delete();
    }
    out.setReadOnly();
    f.setWritable(true);
    if (!f.delete()) throw new java.io.IOException("Không thể bảo vệ tệp tiện ích.");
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
