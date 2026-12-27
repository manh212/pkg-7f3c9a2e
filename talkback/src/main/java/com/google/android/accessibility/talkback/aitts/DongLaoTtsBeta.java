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
import java.util.function.BiConsumer;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

public final class DongLaoTtsBeta implements InternalDongLaoTts.Provider {
  private static final int RATE = 24000;
  private static final int MAX_AUDIO = RATE * 2 * 30 + 44;
  private static final int REQUEST_TIMEOUT_MS = 15000;
  private static final int MAX_CHUNK_CODEPOINTS = 160;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
      1, 1, 10, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1));
  private static final String TAG = "DongLaoTtsBeta";
  private String lastStatus = "";
  private long lastStatusAt;
  private volatile Job current;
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
    } catch (RuntimeException e) {
      float boundedRate = boundedPlaybackParameter(rate);
      try {
        track.setPlaybackParams(new PlaybackParams().setSpeed(boundedRate)
            .setPitch(boundedPlaybackParameter(pitch))
            .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_FAIL));
        return boundedRate;
      } catch (RuntimeException unsupported) {
        try {
          track.setPlaybackParams(new PlaybackParams().setSpeed(1f).setPitch(1f));
        } catch (RuntimeException ignored) {}
        return 1f;
      }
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

  static List<String> splitText(String text) {
    List<String> chunks = new ArrayList<>();
    int start = 0;
    while (start < text.length()) {
      int end = start;
      int count = 0;
      while (end < text.length() && count < MAX_CHUNK_CODEPOINTS) {
        end += Character.charCount(text.codePointAt(end));
        count++;
      }
      if (end < text.length()) {
        int minimum = text.offsetByCodePoints(start, count / 2);
        int whitespace = -1;
        int sentence = -1;
        for (int pos = end; pos > minimum;) {
          int cp = text.codePointBefore(pos);
          if (whitespace < 0 && Character.isWhitespace(cp)) whitespace = pos;
          if (cp == '.' || cp == '!' || cp == '?' || cp == ';' || cp == '\n') {
            sentence = pos;
            break;
          }
          pos -= Character.charCount(cp);
        }
        if (sentence > start) end = sentence;
        else if (whitespace > start) end = whitespace;
      }
      chunks.add(text.substring(start, end));
      start = end;
    }
    return chunks;
  }

  @Override public synchronized boolean speak(Context c, String text, String voice, float rate, float pitch,
      float volume, int stream, Runnable started, BiConsumer<Boolean, Integer> completed) {
    if (!allowed(c)) return fallback("developer role unavailable");
    if (text.trim().isEmpty()) return false;
    if (!isOnline(c)) return fallback("network unavailable");
    if (!canSendFocusedSpeech()) return fallback("protected focus");
    if (!validPlaybackParameters(rate, 1f)) rate = 1f;
    if (!validPlaybackParameters(1f, pitch)) pitch = 1f;
    if (voice == null || voice.isEmpty()) voice = "bich-tinh";
    voices(c);
    if (!labels.containsKey(voice)) return fallback("unknown voice");
    if (current != null) return fallback("previous utterance active");
    Job job = new Job(c.getApplicationContext(), text, voice, rate, pitch, volume, stream,
        started, completed);
    current = job;
    job.beginWait();
    try { executor.execute(job); }
    catch (RejectedExecutionException e) {
      current = null;
      job.endWait();
      return fallback("worker busy");
    }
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
    if (!success) status("Local fallback: " + job.failure);
    executor.remove(job);
    job.cancel();
    job.completed.accept(success, job.completedChars);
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
    final BiConsumer<Boolean, Integer> completed;
    final Runnable timeout;
    volatile HttpsURLConnection connection;
    volatile AudioTrack track;
    volatile boolean cancelled;
    volatile long deadline;
    volatile boolean waitingForAudio;
    volatile int completedChars;
    volatile String failure = "request timeout";
    private Thread runner;
    private boolean announced;

    Job(Context c, String text, String voice, float rate, float pitch, float volume,
        int stream, Runnable started, BiConsumer<Boolean, Integer> completed) {
      this.context = c; this.text = text; this.voice = voice; this.rate = rate;
      this.pitch = pitch; this.volume = volume; this.stream = stream;
      this.started = started; this.completed = completed;
      timeout = () -> {
        if (waitingForAudio && SystemClock.elapsedRealtime() >= deadline) finish(this, false);
      };
    }

    boolean active() { return current == this && !cancelled; }

    void beginWait() {
      failure = "request timeout";
      deadline = SystemClock.elapsedRealtime() + REQUEST_TIMEOUT_MS;
      waitingForAudio = true;
      main.removeCallbacks(timeout);
      main.postDelayed(timeout, REQUEST_TIMEOUT_MS);
    }

    void endWait() {
      waitingForAudio = false;
      main.removeCallbacks(timeout);
    }

    synchronized void cancel() {
      cancelled = true;
      endWait();
      if (runner != null) runner.interrupt();
      HttpsURLConnection c = connection;
      if (c != null) VpsAiProxy.runAsync(c::disconnect);
      AudioTrack a = track;
      if (a != null) {
        try { a.pause(); a.flush(); } catch (RuntimeException ignored) {}
      }
    }

    private short[] requestChunk(String chunk) throws Exception {
      while (active() && SystemClock.elapsedRealtime() < deadline) {
        if (!allowed(context) || !isOnline(context)) {
          failure = "role or network unavailable";
          return null;
        }
        HttpsURLConnection c = null;
        try {
          String token = VpsAiProxy.bearer(context);
          long remaining = deadline - SystemClock.elapsedRealtime();
          if (!active() || remaining <= 0) return null;
          JSONObject body = new JSONObject().put("service", "donglao-tts-beta")
              .put("text", chunk).put("voice", voice);
          byte[] request = body.toString().getBytes(StandardCharsets.UTF_8);
          c = (HttpsURLConnection) new URL(VpsAiProxy.proxyUrl(context)).openConnection();
          connection = c;
          VpsTlsPinning.apply(c);
          c.setInstanceFollowRedirects(false);
          c.setConnectTimeout((int) Math.min(5000L, Math.max(1L, remaining)));
          c.setReadTimeout((int) Math.max(1L, remaining));
          c.setRequestMethod("POST");
          c.setDoOutput(true);
          c.setRequestProperty("Content-Type", "application/json");
          c.setRequestProperty("Accept", "audio/wav");
          c.setRequestProperty("Authorization", "Bearer " + token);
          c.setFixedLengthStreamingMode(request.length);
          if (!active()) return null;
          try (OutputStream out = c.getOutputStream()) { out.write(request); }
          int status = c.getResponseCode();
          AccountSession.protectedResponse(context, token, status,
              c.getHeaderField("X-Meridian-License-Recheck"), false);
          if (status == 403) VpsAiProxy.runAsync(() -> Updater.refreshVerifiedDeveloper(context, true));
          if (status == 200) {
            String contentType = c.getContentType();
            if (contentType == null || !"audio/wav".equalsIgnoreCase(contentType.split(";", 2)[0].trim())) {
              failure = "unexpected response format";
              return null;
            }
            try (InputStream in = c.getInputStream()) { return pcm(readBounded(in, MAX_AUDIO)); }
          }
          failure = "HTTP " + status;
          if (status != 429 && status != 502 && status != 503 && status != 504) return null;
        } catch (IOException e) {
          failure = e.getClass().getSimpleName();
        } finally {
          connection = null;
          if (c != null) c.disconnect();
        }
        long remaining = deadline - SystemClock.elapsedRealtime();
        if (!active() || remaining <= 0) return null;
        Thread.sleep(Math.min(500L, remaining));
      }
      return null;
    }

    private boolean playChunk(short[] samples) throws Exception {
      if (!active() || !allowed(context)) return false;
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
      try {
        if (a.getState() == AudioTrack.STATE_UNINITIALIZED
            || a.write(samples, 0, samples.length) != samples.length) throw new IOException("Audio unavailable");
        a.setVolume(Math.max(0f, Math.min(1f, volume)));
        float playbackRate = applyPlaybackParameters(a, rate, pitch);
        if (playbackRate != rate) status("Online playback speed limited by device");
        if (!active() || !allowed(context)) return false;
        endWait();
        a.play();
        if (!active() || !allowed(context)) return false;
        if (!announced) {
          announced = true;
          main.post(() -> {
            if (active()) {
              status("Online playback started");
              started.run();
            }
          });
        }
        failure = "playback interrupted";
        long until = SystemClock.elapsedRealtime() + 2000 + (long) (samples.length * 1000.0 / RATE / playbackRate);
        while (active() && allowed(context) && a.getPlaybackHeadPosition() < samples.length
            && SystemClock.elapsedRealtime() < until) Thread.sleep(15);
        return active() && a.getPlaybackHeadPosition() >= samples.length;
      } finally {
        track = null;
        try { a.stop(); } catch (RuntimeException ignored) {}
        a.release();
      }
    }

    @Override public void run() {
      synchronized (this) {
        if (cancelled) return;
        runner = Thread.currentThread();
      }
      boolean success = false;
      try {
        for (String chunk : splitText(text)) {
          if (!active()) return;
          if (!chunk.trim().isEmpty()) {
            if (!waitingForAudio) beginWait();
            short[] samples = requestChunk(chunk);
            if (samples == null || !playChunk(samples)) return;
          }
          completedChars += chunk.length();
        }
        success = active();
      } catch (Exception e) {
        failure = e.getClass().getSimpleName();
      } finally {
        endWait();
        synchronized (this) { runner = null; }
        boolean played = success;
        main.post(() -> finish(this, played));
      }
    }
  }
}
