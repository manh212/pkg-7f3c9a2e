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
        PluginPackager.packageFromFile(
            apk, "sample_plugin.apk", "sample_plugin", 3, "1.0.3", 1, outDir);

    assertEquals("sample_plugin", result.id);
    assertEquals("app", result.type);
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
    assertEquals(
        PluginPackager.sha256Bytes(lexicon),
        manifest.getJSONObject("files").getString("assets/lexicon.txt"));
  }

  @Test
  public void acceptsWebappMpkWithoutDex() throws Exception {
    File mpk = temp.newFile("note_web-2.mpk");
    JSONObject manifest = new JSONObject();
    manifest.put("schema", 1);
    manifest.put("id", "note_web");
    manifest.put("type", "webapp");
    manifest.put("name", "Ghi chú nhanh");
    manifest.put("versionCode", 2);
    manifest.put("versionName", "1.2.0");
    manifest.put("minHostApi", 1);
    manifest.put("entryAsset", "index.html");
    try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(mpk))) {
      zos.putNextEntry(new ZipEntry("manifest.json"));
      zos.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
      zos.closeEntry();
      zos.putNextEntry(new ZipEntry("assets/index.html"));
      zos.write("<html><title>Ghi chú</title></html>".getBytes(StandardCharsets.UTF_8));
      zos.closeEntry();
    }

    PluginPackager.InspectedMetadata inspected = PluginPackager.inspectFile(mpk, "note_web-2.mpk");
    assertEquals("note_web", inspected.id);
    assertEquals("webapp", inspected.type);
    assertEquals("Ghi chú nhanh", inspected.name);
    assertEquals(2, inspected.versionCode);
    assertEquals("1.2.0", inspected.versionName);

    File outDir = temp.newFolder("out-web");
    PluginPackager.PackagedPlugin packaged =
        PluginPackager.packageFromFile(mpk, "note_web-2.mpk", "note_web", 2, "1.2.0", 1, outDir);
    assertEquals("webapp", packaged.type);
    assertEquals("note_web-2.mpk", packaged.fileName);
  }

  @Test
  public void inspectsGradleSourceZipMetadataAutomatically() throws Exception {
    File zip = temp.newFile("my-tool.zip");
    try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zip))) {
      zos.putNextEntry(new ZipEntry("my-tool/app/build.gradle"));
      zos.write(
          ("android { defaultConfig { applicationId 'vn.example.smartcalc'\n"
                  + "versionCode 5\n"
                  + "versionName '2.1.0' } }")
              .getBytes(StandardCharsets.UTF_8));
      zos.closeEntry();
      zos.putNextEntry(new ZipEntry("my-tool/app/src/main/res/values/strings.xml"));
      zos.write(
          "<resources><string name=\"app_name\">Máy tính thông minh</string></resources>"
              .getBytes(StandardCharsets.UTF_8));
      zos.closeEntry();
    }

    PluginPackager.InspectedMetadata inspected = PluginPackager.inspectFile(zip, "my-tool.zip");
    assertTrue(inspected.isSourceZip);
    assertEquals("app", inspected.type);
    assertEquals("smartcalc", inspected.id);
    assertEquals("Máy tính thông minh", inspected.name);
    assertEquals(5, inspected.versionCode);
    assertEquals("2.1.0", inspected.versionName);
  }
}
