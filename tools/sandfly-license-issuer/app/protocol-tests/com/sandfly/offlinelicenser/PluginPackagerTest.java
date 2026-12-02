package com.sandfly.offlinelicenser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class PluginPackagerTest {
  @Rule public final TemporaryFolder temp = new TemporaryFolder();

  @Test
  public void packagesApkIntoValidMpkWithManifestAndAssets() throws Exception {
    File apk = temp.newFile("sample_plugin.apk");
    byte[] dex = "fake-dex-bytes".getBytes(StandardCharsets.UTF_8);
    byte[] lexicon = "xin chao".getBytes(StandardCharsets.UTF_8);
    try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(apk))) {
      zos.putNextEntry(new ZipEntry("classes.dex"));
      zos.write(dex);
      zos.closeEntry();
      zos.putNextEntry(new ZipEntry("assets/lexicon.txt"));
      zos.write(lexicon);
      zos.closeEntry();
      zos.putNextEntry(new ZipEntry("AndroidManifest.xml"));
      zos.write("ignored".getBytes(StandardCharsets.UTF_8));
      zos.closeEntry();
    }

    File outDir = temp.newFolder("out");
    PluginPackager.PackagedPlugin result =
        PluginPackager.packageFromFile(apk, "sample_plugin.apk", "sample_plugin", 3, "1.0.3", 1, outDir);

    assertEquals("sample_plugin", result.id);
    assertEquals(3, result.versionCode);
    assertEquals("1.0.3", result.versionName);
    assertEquals("sample_plugin-3.mpk", result.fileName);
    assertEquals(64, result.sha256.length());
    assertTrue(result.file.isFile());

    JSONObject manifest = null;
    boolean hasDex = false;
    boolean hasAsset = false;
    try (ZipInputStream zis = new ZipInputStream(new FileInputStream(result.file))) {
      ZipEntry entry;
      while ((entry = zis.getNextEntry()) != null) {
        if ("manifest.json".equals(entry.getName())) {
          manifest = new JSONObject(new String(zis.readAllBytes(), StandardCharsets.UTF_8));
        } else if ("classes.dex".equals(entry.getName())) {
          hasDex = true;
        } else if ("assets/lexicon.txt".equals(entry.getName())) {
          hasAsset = true;
        }
        zis.closeEntry();
      }
    }
    assertTrue(hasDex);
    assertTrue(hasAsset);
    assertEquals("sample_plugin", manifest.getString("id"));
    assertEquals(3, manifest.getInt("versionCode"));
    assertEquals(PluginPackager.sha256Bytes(dex), manifest.getString("dexSha256"));
    assertEquals(PluginPackager.sha256Bytes(lexicon), manifest.getJSONObject("files").getString("assets/lexicon.txt"));
  }
}
