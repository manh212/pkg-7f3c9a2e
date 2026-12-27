package com.google.android.accessibility.talkback.aitts;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.PlaybackParams;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.Voice;
import android.view.accessibility.AccessibilityNodeInfo;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy;
import com.google.android.accessibility.talkback.licensing.AccountSession;
import com.google.android.accessibility.talkback.update.Updater;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech;
import com.google.android.accessibility.utils.output.InternalDongLaoTts;
import io.meridian.licensing.VpsTlsPinning;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

public final class DongLaoTtsBeta implements InternalDongLaoTts.Provider {
  private static final int RATE = 24000;
  private static final int MAX_AUDIO = RATE * 2 * 30 + 44;
  private static final int REQUEST_TIMEOUT_MS = 3500;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
      0, 1, 10, TimeUnit.SECONDS, new SynchronousQueue<>());
  private volatile Job current;
  private volatile long retryAfter;
  private List<Voice> catalogue;
  private final Map<String, String> labels = new HashMap<>();

  public static void register() { InternalDongLaoTts.register(new DongLaoTtsBeta()); }

  @Override public boolean allowed(Context c) {
    try { return Updater.isVerifiedDeveloper(c); }
    catch (RuntimeException e) { return false; }
  }

  @Override public synchronized List<Voice> voices(Context c) {
    if (catalogue != null) return catalogue;
    List<Voice> result = new ArrayList<>();
    try (InputStream stream = c.getAssets().open("donglao-beta/voices.json")) {
      JSONArray entries = new JSONObject(new String(readBounded(stream, 200000),
          StandardCharsets.UTF_8)).getJSONArray("voices");
      for (int i = 0; i < entries.length(); i++) {
        JSONObject v = entries.getJSONObject(i);
        if (!"vi".equals(v.getString("lang")) || !"bac".equals(v.getString("region"))) continue;
        String id = v.getString("id");
        if (!id.matches("[a-z0-9-]{1,64}")) continue;
        labels.put(id, v.getString("name") + ", " + v.getString("desc"));
        result.add(new Voice(id, Locale.forLanguageTag("vi-VN"), Voice.QUALITY_HIGH,
            Voice.LATENCY_HIGH, true, Collections.emptySet()));
      }
    } catch (Exception e) {
      result.clear();
      labels.clear();
    }
    catalogue = Collections.unmodifiableList(result);
    return catalogue;
  }

  @Override public synchronized String label(Context c, String id) {
    voices(c);
    return labels.getOrDefault(id, id);
  }

  static boolean isOnline(Context context) {
    try {
      ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
      if (manager == null) return false;
      Network active = manager.getActiveNetwork();
      if (active == null) return false;
      NetworkCapabilities capabilities = manager.getNetworkCapabilities(active);
      return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
          && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    } catch (RuntimeException e) {
      return false;
    }
  }

  private static boolean canSendFocusedSpeech() {
    TalkBackService service = TalkBackService.getInstance();
    if (service == null) return false;
    try {
      for (int focus : new int[] {AccessibilityNodeInfo.FOCUS_ACCESSIBILITY, AccessibilityNodeInfo.FOCUS_INPUT}) {
        AccessibilityNodeInfo node = service.findFocus(focus);
        if (node == null) continue;
        try {
          if (node.isPassword() || node.isEditable()
              || (Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive())) return false;
        } finally {
          node.recycle();
        }
      }
      return true;
    } catch (RuntimeException e) {
      return false;
    }
  }

  @Override public boolean speak(Context c, String text, String voice, float rate, float pitch,
      float volume, int stream, Runnable started, Consumer<Boolean> completed) {
    if (Looper.myLooper() != Looper.getMainLooper() || !allowed(c)
        || SystemClock.elapsedRealtime() < retryAfter || text.trim().isEmpty()
        || text.codePointCount(0, text.length()) > 240 || rate < 0.5f || rate > 2f
        || pitch < 0.5f || pitch > 2f || !isOnline(c) || !canSendFocusedSpeech()) return false;
    if (voice == null || voice.isEmpty()) voice = "bich-tinh";
    voices(c);
    if (!labels.containsKey(voice) || current != null) return false;
    Job job = new Job(c.getApplicationContext(), text, voice, rate, pitch, volume, stream,
        started, completed);
    current = job;
    try { executor.execute(job); }
    catch (RejectedExecutionException e) { current = null; return false; }
    main.postDelayed(job.timeout, REQUEST_TIMEOUT_MS);
    return true;
  }

  @Override public void stop() {
    Job job = current;
    if (job != null) {
      current = null;
      main.removeCallbacks(job.timeout);
      job.cancel();
    }
  }

  private void finish(Job job, boolean success) {
    if (current != job) return;
    current = null;
    main.removeCallbacks(job.timeout);
    if (!success) retryAfter = SystemClock.elapsedRealtime() + 10000;
    job.cancel();
    job.completed.accept(success);
  }

  private static byte[] readBounded(InputStream stream, int max) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[8192];
    for (int n; (n = stream.read(buffer)) != -1; ) {
      if (out.size() + n > max) throw new IOException("Audio too large");
      out.write(buffer, 0, n);
    }
    return out.toByteArray();
  }

  static short[] pcm(byte[] wav) throws IOException {
    if (wav.length < 46 || wav.length > MAX_AUDIO || (wav.length - 44) % 2 != 0)
      throw new IOException("Invalid WAV");
    ByteBuffer b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
    if (b.getInt(0) != 0x46464952 || b.getInt(8) != 0x45564157
        || b.getInt(4) != wav.length - 8 || b.getInt(12) != 0x20746d66
        || b.getInt(16) != 16 || b.getShort(20) != 1 || b.getShort(22) != 1
        || b.getInt(24) != RATE || b.getInt(28) != RATE * 2
        || b.getShort(32) != 2 || b.getShort(34) != 16
        || b.getInt(36) != 0x61746164 || b.getInt(40) != wav.length - 44)
      throw new IOException("Invalid PCM");
    short[] samples = new short[(wav.length - 44) / 2];
    b.position(44);
    b.asShortBuffer().get(samples);
    return samples;
  }

  private final class Job implements Runnable {
    final Context context;
    final String text, voice;
    final float rate, pitch, volume;
    final int stream;
    final Runnable started;
    final Consumer<Boolean> completed;
    final Runnable timeout;
    volatile HttpsURLConnection connection;
    volatile AudioTrack track;
    volatile boolean cancelled;

    Job(Context c, String text, String voice, float rate, float pitch, float volume,
        int stream, Runnable started, Consumer<Boolean> completed) {
      this.context = c; this.text = text; this.voice = voice; this.rate = rate;
      this.pitch = pitch; this.volume = volume; this.stream = stream;
      this.started = started; this.completed = completed;
      timeout = () -> finish(this, false);
    }

    boolean active() { return current == this && !cancelled; }

    void cancel() {
      cancelled = true;
      HttpsURLConnection c = connection;
      if (c != null) VpsAiProxy.runAsync(c::disconnect);
      AudioTrack a = track;
      if (a != null) {
        try { a.pause(); a.flush(); } catch (RuntimeException ignored) {}
      }
    }

    @Override public void run() {
      boolean success = false;
      try {
        String token = VpsAiProxy.bearer(context);
        if (!active() || !allowed(context) || !isOnline(context)) return;
        JSONObject body = new JSONObject().put("service", "donglao-tts-beta")
            .put("text", text).put("voice", voice);
        byte[] request = body.toString().getBytes(StandardCharsets.UTF_8);
        HttpsURLConnection c = (HttpsURLConnection) new URL(VpsAiProxy.proxyUrl(context)).openConnection();
        connection = c;
        VpsTlsPinning.apply(c);
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(2000);
        c.setReadTimeout(REQUEST_TIMEOUT_MS);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Accept", "audio/wav");
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setFixedLengthStreamingMode(request.length);
        if (!active()) return;
        try (OutputStream out = c.getOutputStream()) { out.write(request); }
        int status = c.getResponseCode();
        AccountSession.protectedResponse(context, token, status,
            c.getHeaderField("X-Meridian-License-Recheck"), false);
        if (status == 403) VpsAiProxy.runAsync(() -> Updater.refreshVerifiedDeveloper(context, true));
        if (status != 200 || !"audio/wav".equals(c.getContentType())) throw new IOException("TTS unavailable");
        short[] samples;
        try (InputStream in = c.getInputStream()) { samples = pcm(readBounded(in, MAX_AUDIO)); }
        if (!active() || !allowed(context)) return;
        AudioTrack a = new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(FailoverTextToSpeech.audioUsageForStream(stream))
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.length * 2).build();
        track = a;
        if (a.getState() == AudioTrack.STATE_UNINITIALIZED
            || a.write(samples, 0, samples.length) != samples.length) throw new IOException("Audio unavailable");
        a.setVolume(Math.max(0f, Math.min(1f, volume)));
        a.setPlaybackParams(new PlaybackParams().setSpeed(rate).setPitch(pitch));
        if (!active() || !allowed(context)) return;
        main.removeCallbacks(timeout);
        a.play();
        if (!active() || !allowed(context)) return;
        main.post(() -> { if (active()) started.run(); });
        long until = SystemClock.elapsedRealtime() + 2000 + (long) (samples.length * 1000.0 / RATE / rate);
        while (active() && allowed(context) && a.getPlaybackHeadPosition() < samples.length
            && SystemClock.elapsedRealtime() < until) Thread.sleep(15);
        success = active() && a.getPlaybackHeadPosition() >= samples.length;
      } catch (Exception ignored) {
      } finally {
        HttpsURLConnection c = connection;
        connection = null;
        if (c != null) c.disconnect();
        AudioTrack a = track;
        track = null;
        if (a != null) {
          try { a.stop(); } catch (RuntimeException ignored) {}
          a.release();
        }
        boolean played = success;
        main.post(() -> finish(this, played));
      }
    }
  }
}
