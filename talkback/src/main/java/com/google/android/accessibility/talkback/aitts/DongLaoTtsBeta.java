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
import android.util.Log;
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
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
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
      1, 1, 10, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1));
  private static final String TAG = "DongLaoTtsBeta";
  private String lastStatus = "";
  private long lastStatusAt;
  private volatile Job current;
  private volatile long retryAfter;
  private List<Voice> catalogue;
  private final Map<String, String> labels = new HashMap<>();

  public DongLaoTtsBeta() { executor.allowCoreThreadTimeOut(true); }

  public static void register() { InternalDongLaoTts.register(new DongLaoTtsBeta()); }

  private synchronized void status(String reason) {
    long now = SystemClock.elapsedRealtime();
    if (!reason.equals(lastStatus) || now - lastStatusAt >= 15000) {
      Log.i(TAG, reason);
      lastStatus = reason;
      lastStatusAt = now;
    }
  }

  private boolean fallback(String reason) {
    status("Local fallback: " + reason);
    return false;
  }

  static boolean validPlaybackParameters(float rate, float pitch) {
    return Float.isFinite(rate) && rate > 0f && Float.isFinite(pitch) && pitch > 0f;
  }

  static float boundedPlaybackParameter(float value) {
    return Math.max(0.5f, Math.min(2f, value));
  }

  private static float applyPlaybackParameters(AudioTrack track, float rate, float pitch) {
    if (rate == 1f && pitch == 1f) return 1f;
    try {
      track.setPlaybackParams(new PlaybackParams().setSpeed(rate).setPitch(pitch)
          .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_FAIL));
      return rate;
    } catch (IllegalArgumentException e) {
      float boundedRate = boundedPlaybackParameter(rate);
      track.setPlaybackParams(new PlaybackParams().setSpeed(boundedRate)
          .setPitch(boundedPlaybackParameter(pitch))
          .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_FAIL));
      return boundedRate;
    }
  }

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
      return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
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

  @Override public synchronized boolean speak(Context c, String text, String voice, float rate, float pitch,
      float volume, int stream, Runnable started, Consumer<Boolean> completed) {
    if (!allowed(c)) return fallback("developer role unavailable");
    if (text.trim().isEmpty()) return false;
    if (text.codePointCount(0, text.length()) > 240) return fallback("text limit");
    if (!validPlaybackParameters(rate, pitch)) return fallback("invalid speed or pitch");
    if (!isOnline(c)) return fallback("network unavailable");
    if (!canSendFocusedSpeech()) return fallback("protected focus");
    if (SystemClock.elapsedRealtime() < retryAfter) return fallback("retry cooldown");
    if (voice == null || voice.isEmpty()) voice = "bich-tinh";
    voices(c);
    if (!labels.containsKey(voice)) return fallback("unknown voice");
    if (current != null) return fallback("previous utterance active");
    Job job = new Job(c.getApplicationContext(), text, voice, rate, pitch, volume, stream,
        started, completed);
    current = job;
    try { executor.execute(job); }
    catch (RejectedExecutionException e) { current = null; return fallback("worker busy"); }
    main.postDelayed(job.timeout, REQUEST_TIMEOUT_MS);
    return true;
  }

  @Override public synchronized void stop() {
    Job job = current;
    if (job != null) {
      current = null;
      main.removeCallbacks(job.timeout);
      executor.remove(job);
      job.cancel();
    }
  }

  private synchronized void finish(Job job, boolean success) {
    if (current != job) return;
    current = null;
    main.removeCallbacks(job.timeout);
    if (!success) {
      retryAfter = SystemClock.elapsedRealtime() + job.retryDelayMs;
      status("Local fallback: " + job.failure);
    }
    executor.remove(job);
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
    volatile long retryDelayMs = 2000;
    volatile String failure = "request timeout";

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
        if (!active()) return;
        if (!allowed(context) || !isOnline(context)) {
          failure = "role or network unavailable";
          return;
        }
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
        if (status != 200) {
          failure = "HTTP " + status;
          retryDelayMs = status == 401 || status == 403 ? 10000 : 2000;
          return;
        }
        String contentType = c.getContentType();
        if (contentType == null || !"audio/wav".equalsIgnoreCase(contentType.split(";", 2)[0].trim())) {
          failure = "unexpected response format";
          return;
        }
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
        float playbackRate = applyPlaybackParameters(a, rate, pitch);
        if (playbackRate != rate) status("Online playback speed limited by device");
        if (!active() || !allowed(context)) return;
        main.removeCallbacks(timeout);
        a.play();
        if (!active() || !allowed(context)) return;
        main.post(() -> {
          if (active()) {
            status("Online playback started");
            started.run();
          }
        });
        failure = "playback interrupted";
        long until = SystemClock.elapsedRealtime() + 2000 + (long) (samples.length * 1000.0 / RATE / playbackRate);
        while (active() && allowed(context) && a.getPlaybackHeadPosition() < samples.length
            && SystemClock.elapsedRealtime() < until) Thread.sleep(15);
        success = active() && a.getPlaybackHeadPosition() >= samples.length;
      } catch (Exception e) {
        failure = e.getClass().getSimpleName();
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
