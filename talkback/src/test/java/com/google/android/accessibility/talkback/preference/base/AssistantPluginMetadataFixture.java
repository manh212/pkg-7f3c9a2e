package com.google.android.accessibility.talkback.preference.base;

import android.content.Context;
import com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONException;
import org.json.JSONObject;

final class AssistantPluginMetadataFixture {
  private AssistantPluginMetadataFixture() {}

  static void declareInstalled(Context context) throws IOException, JSONException {
    String pluginId = MeridianAssistantIntegration.PLUGIN_ID;
    Path root = context.getNoBackupFilesDir().toPath().resolve("meridian-plugins").resolve(pluginId);
    Path slot = Files.createDirectories(root.resolve("v1"));
    JSONObject manifest = new JSONObject()
        .put("schema", 1)
        .put("id", pluginId)
        .put("versionCode", 1)
        .put("minHostApi", 3)
        .put("type", "feature")
        .put("entryClass", MeridianAssistantIntegration.ENTRY_CLASS)
        .put("dexSha256", "0".repeat(64));
    Files.writeString(slot.resolve("manifest.json"), manifest.toString());
    Files.createFile(slot.resolve("classes.dex"));
    Files.writeString(root.resolve("state.json"), "{\"active\":1}");
  }
}
