package com.google.android.accessibility.talkback.clipboard;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;

public final class FavoriteTexts {
  private static final List<String> entries = new ArrayList<>();
  private static final List<Runnable> listeners = new ArrayList<>();
  private static AtomicFile store;
  private static boolean readable;

  private FavoriteTexts() {}

  public static synchronized void init(File directory) {
    entries.clear();
    store = directory == null ? null : new AtomicFile(new File(directory, "favorite-texts.json"));
    readable = store != null;
    if (store == null) {
      return;
    }
    try {
      JSONArray values = new JSONArray(new String(store.readFully(), StandardCharsets.UTF_8));
      for (int i = 0; i < values.length(); i++) {
        String value = values.optString(i, "");
        if (!value.trim().isEmpty() && !entries.contains(value)) {
          entries.add(value);
        }
      }
    } catch (FileNotFoundException e) {
      readable = !store.getBaseFile().exists();
    } catch (IOException | JSONException | RuntimeException e) {
      entries.clear();
      readable = false;
    }
  }

  public static synchronized List<String> getEntries() {
    return new ArrayList<>(entries);
  }

  public static synchronized boolean add(CharSequence text) {
    if (text == null || text.toString().trim().isEmpty()) {
      return false;
    }
    String value = text.toString();
    if (entries.contains(value)) {
      return true;
    }
    List<String> updated = new ArrayList<>(entries);
    updated.add(0, value);
    return save(updated);
  }

  /** Updates a favorite without changing its position or duplicating another favorite. */
  public static synchronized boolean replace(String original, CharSequence replacement) {
    if (original == null || replacement == null || replacement.toString().trim().isEmpty()) {
      return false;
    }
    String value = replacement.toString();
    int index = entries.indexOf(original);
    if (index < 0 || (!original.equals(value) && entries.contains(value))) {
      return false;
    }
    if (original.equals(value)) {
      return true;
    }
    List<String> updated = new ArrayList<>(entries);
    updated.set(index, value);
    return save(updated);
  }

  public static synchronized boolean remove(String text) {
    List<String> updated = new ArrayList<>(entries);
    updated.remove(text);
    return save(updated);
  }

  public static synchronized boolean clear() {
    return save(new ArrayList<>());
  }

  /** The favorite texts as the settings backup carries them, or null before first unlock. */
  public static synchronized String backupJson(Context context) {
    if (store == null) {
      init(context.getFilesDir());
      if (store == null) {
        return null;
      }
    }
    JSONArray values = new JSONArray();
    for (String entry : entries) {
      values.put(entry);
    }
    return values.toString();
  }

  /**
   * Replaces the favorite texts with the ones in a settings backup. Returns false if the
   * backup's texts cannot be read, and then changes nothing.
   */
  public static synchronized boolean restoreBackup(Context context, String json) {
    List<String> restored = new ArrayList<>();
    try {
      JSONArray stored = new JSONArray(json);
      for (int i = 0; i < stored.length(); i++) {
        String value = stored.optString(i, "");
        if (!value.trim().isEmpty() && !restored.contains(value)) {
          restored.add(value);
        }
      }
    } catch (JSONException | RuntimeException e) {
      return false;
    }
    if (store == null) {
      init(context.getFilesDir());
      if (store == null) {
        return false;
      }
    }
    // A backup overwrites the store even when its file could not be read.
    readable = true;
    return save(restored);
  }

  private static boolean save(List<String> updated) {
    if (store == null || !readable) {
      return false;
    }
    FileOutputStream output = null;
    try {
      JSONArray values = new JSONArray();
      for (String entry : updated) {
        values.put(entry);
      }
      byte[] data = values.toString().getBytes(StandardCharsets.UTF_8);
      output = store.startWrite();
      output.write(data);
      store.finishWrite(output);
      output = null;
      if (!Arrays.equals(data, store.readFully())) {
        return false;
      }
      entries.clear();
      entries.addAll(updated);
      notifyListeners();
      return true;
    } catch (IOException | RuntimeException e) {
      if (output != null) {
        store.failWrite(output);
      }
      return false;
    }
  }

  public static void addListener(Runnable listener) {
    synchronized (listeners) {
      if (!listeners.contains(listener)) {
        listeners.add(listener);
      }
    }
  }

  public static void removeListener(Runnable listener) {
    synchronized (listeners) {
      listeners.remove(listener);
    }
  }

  private static void notifyListeners() {
    List<Runnable> snapshot;
    synchronized (listeners) {
      if (listeners.isEmpty()) {
        return;
      }
      snapshot = new ArrayList<>(listeners);
    }
    new Handler(Looper.getMainLooper())
        .post(
            () -> {
              for (Runnable listener : snapshot) {
                listener.run();
              }
            });
  }
}
