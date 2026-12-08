package com.google.android.accessibility.talkback.appstore;

import android.content.Context;
import androidx.annotation.Keep;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

@Keep
public interface PluginToolProvider {
  String catalog(Context context);
  void execute(Context context, String tool, String arguments, Consumer<String> completion);
  default void cancel() {}

  static String result(String status, String message, Object data) {
    try {
      return new JSONObject().put("status", status).put("message", message)
          .put("data", data == null ? JSONObject.NULL : data).toString();
    } catch (JSONException error) {
      throw new IllegalArgumentException(error);
    }
  }

  static JSONObject tool(String id, String title, String input, boolean important) {
    try {
      return new JSONObject().put("id", id).put("title", title).put("input", input)
          .put("important", important);
    } catch (JSONException error) {
      throw new IllegalArgumentException(error);
    }
  }
}
