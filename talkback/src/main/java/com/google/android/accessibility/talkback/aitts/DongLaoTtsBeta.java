package com.google.android.accessibility.talkback.aitts;

import android.app.ActivityManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.PlaybackParams;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.Voice;
import android.util.Log;
import com.google.android.accessibility.talkback.update.Updater;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech;
import com.google.android.accessibility.utils.output.InternalDongLaoTts;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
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
import org.json.JSONArray;
import org.json.JSONObject;

public final class DongLaoTtsBeta implements InternalDongLaoTts.Provider {
  private static final int RATE = DongLaoPcmOutput.SOURCE_RATE;
  private static final DongLaoPlaybackStats stats = new DongLaoPlaybackStats();

  public static String playbackDiagnostics() {
    return stats.snapshot();
  }
  private static final int AUDIO_TIMEOUT_MS = 15000;
  private static final int MAX_CHUNK_CODEPOINTS = 160;
  private static final int FIRST_CHUNK_MIN_CODEPOINTS = 18;
  private static final int FIRST_CHUNK_MAX_CODEPOINTS = 64;
  private static final int IDLE_RELEASE_MS = 180000;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
      1, 1, 10, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1));
  private static final String TAG = "DongLaoTtsBeta";
  private String lastStatus = "";
  private long lastStatusAt;
  private volatile Job current;
  private DongLaoTeacherRuntime runtime;
  private String runtimeSha256;
  private final DongLaoAudioCache audioCache = new DongLaoAudioCache();
  private final Object trackLock = new Object();
  private AudioTrack pooledTrack;
  private boolean useSourceRate;
  private int pooledStream = Integer.MIN_VALUE;
  private volatile boolean preparing;
  private Runnable delayedPrepare;
  private final Runnable releaseIdle = () -> {
    try {
      executor.execute(() -> {
        if (current == null && !preparing) {
          releasePooledTrack();
          if (runtime != null) {
            runtime.close();
            runtime = null;
          }
        }
      });
    } catch (RejectedExecutionException ignored) {}
  };
  private List<Voice> catalogue;
  private long catalogueRevision = -1;
  private final Map<String, String> labels = new HashMap<>();

  public DongLaoTtsBeta() { executor.allowCoreThreadTimeOut(true); }

  public static void register() {
    InternalDongLaoTts.register(new DongLaoTtsBeta());
  }

  static int preferredRate(String outputRate) {
    return "48000".equals(outputRate) ? DongLaoPcmOutput.DOUBLE_RATE : RATE;
  }

  static boolean discardTrack(boolean interrupted, boolean failure, boolean outputError) {
    return outputError || (failure && !interrupted);
  }

  private AudioTrack acquireTrack(Context context, int stream) throws IOException {
    synchronized (trackLock) {
      if (pooledTrack != null && pooledStream == stream
          && pooledTrack.getState() == AudioTrack.STATE_INITIALIZED) {
        stats.track(pooledTrack.getSampleRate(), pooledTrack.getPerformanceMode(), true);
        return pooledTrack;
      }
      releasePooledTrackLocked();
      AudioManager manager = context.getSystemService(AudioManager.class);
      int outputRate = useSourceRate || manager == null ? RATE
          : preferredRate(manager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE));
      try {
        pooledTrack = openTrack(stream, outputRate);
      } catch (RuntimeException | IOException e) {
        if (outputRate == RATE) throw e;
        useSourceRate = true;
        pooledTrack = openTrack(stream, RATE);
      }
      pooledStream = stream;
      stats.track(pooledTrack.getSampleRate(), pooledTrack.getPerformanceMode(), false);
      return pooledTrack;
    }
  }

  private AudioTrack openTrack(int stream, int outputRate) throws IOException {
    int min = AudioTrack.getMinBufferSize(outputRate,
        AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
    if (min <= 0) throw new IOException("Unsupported sample rate");
    int buffer = Math.max(outputRate / 5 * 2, min);
    AudioTrack track = new AudioTrack.Builder()
        .setAudioAttributes(new AudioAttributes.Builder()
            .setUsage(FailoverTextToSpeech.audioUsageForStream(stream))
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(new AudioFormat.Builder().setSampleRate(outputRate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(buffer)
        .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build();
    if (track.getState() != AudioTrack.STATE_INITIALIZED || track.getSampleRate() != outputRate) {
      track.release();
      throw new IOException("Audio unavailable");
    }
    return track;
  }

  private void releasePooledTrack() {
    synchronized (trackLock) {
      releasePooledTrackLocked();
    }
  }

  private void releasePooledTrackLocked() {
    if (pooledTrack != null) {
      try { pooledTrack.pause(); pooledTrack.flush(); } catch (RuntimeException ignored) {}
      try { pooledTrack.release(); } catch (RuntimeException ignored) {}
      pooledTrack = null;
      pooledStream = Integer.MIN_VALUE;
    }
  }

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

  private DongLaoTeacherRuntime loadRuntime(Context context, String voice) {
    synchronized (DongLaoTeacherPack.INSTANCE) {
      DongLaoTeacherRuntime model = loadInstalledRuntime(context);
      model.preparePrompt(context, voice);
      return model;
    }
  }

  private DongLaoTeacherRuntime loadInstalledRuntime(Context context) {
    String sha = DongLaoTeacherPack.installedSha256(context);
    if (sha == null) throw new IllegalStateException("Missing model checksum");
    if (runtime != null && sha.equals(runtimeSha256)) return runtime;
    if (runtime != null) {
      runtime.close();
      runtime = null;
    }
    if (!sha.equals(runtimeSha256)) {
      audioCache.clear();
      releasePooledTrack();
    }
    ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
    ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
    if (manager != null) manager.getMemoryInfo(memory);
    boolean extraMemory = manager != null && !manager.isLowRamDevice() && !memory.lowMemory
        && memory.availMem >= 1024L * 1024 * 1024;
    int processors = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors()));
    runtime = new DongLaoTeacherRuntime(DongLaoTeacherPack.directory(context), processors, extraMemory);
    runtimeSha256 = sha;
    return runtime;
  }

  @Override public synchronized void prepare(Context context) {
    if (current != null || preparing || !allowed(context) || !DongLaoTeacherPack.isInstalled(context)) return;
    Context app = context.getApplicationContext();
    preparing = true;
    main.removeCallbacks(releaseIdle);
    try {
      executor.execute(() -> {
        try {
          if (current == null && allowed(app)) {
            loadRuntime(app, "bich-tinh").warmUp(() -> current == null && allowed(app));
          }
        } catch (InterruptedException ignored) {
          Thread.interrupted();
        } catch (OutOfMemoryError e) {
          if (runtime != null) { runtime.close(); runtime = null; }
          status("Offline preparation unavailable: " + e.getClass().getSimpleName());
        } catch (Exception | LinkageError e) {
          status("Offline preparation unavailable: " + e.getClass().getSimpleName());
        } finally {
          preparing = false;
          if (current == null) {
            main.removeCallbacks(releaseIdle);
            main.postDelayed(releaseIdle, IDLE_RELEASE_MS);
          }
        }
      });
    } catch (RejectedExecutionException e) {
      preparing = false;
    }
  }

  private synchronized void schedulePrepare(Context context) {
    if (delayedPrepare != null) main.removeCallbacks(delayedPrepare);
    delayedPrepare = () -> prepare(context);
    main.postDelayed(delayedPrepare, 2000);
  }

  static float tempoParameter(float value) {
    return Math.max(0.1f, Math.min(8f, value));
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
    try { return Updater.isDevBuildsEnabled(c); }
    catch (RuntimeException e) { return false; }
  }

  @Override public synchronized List<Voice> voices(Context c) {
    long revision = DongLaoVoices.revision();
    if (catalogue != null && catalogueRevision == revision) return catalogue;
    labels.clear();
    List<Voice> result = new ArrayList<>();
    try (InputStream stream = c.getAssets().open("donglao-beta/voices.json")) {
      for (AiVoiceRegistry.VoiceEntry entry : DongLaoVoices.list(c)) {
        labels.put(entry.getId(), entry.getLabel());
        result.add(new Voice(entry.getId(), Locale.forLanguageTag("vi-VN"), Voice.QUALITY_HIGH,
            Voice.LATENCY_HIGH, false, Collections.emptySet()));
      }
      JSONArray entries = new JSONObject(new String(readBounded(stream, 200000),
          StandardCharsets.UTF_8)).getJSONArray("voices");
      for (int i = 0; i < entries.length(); i++) {
        JSONObject v = entries.getJSONObject(i);
        if (!"vi".equals(v.getString("lang")) || !"bac".equals(v.getString("region"))) continue;
        String id = v.getString("id");
        if (!id.matches("[a-z0-9-]{1,64}")) continue;
        labels.put(id, v.getString("name") + ", " + v.getString("desc"));
        result.add(new Voice(id, Locale.forLanguageTag("vi-VN"), Voice.QUALITY_HIGH,
            Voice.LATENCY_HIGH, false, Collections.emptySet()));
      }
    } catch (Exception e) {
      result.clear();
      labels.clear();
    }
    catalogueRevision = revision;
    catalogue = Collections.unmodifiableList(result);
    return catalogue;
  }

  @Override public synchronized String label(Context c, String id) {
    voices(c);
    return labels.getOrDefault(id, id);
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

  static List<String> splitTextForPlayback(String text) {
    int totalCodePoints = text.codePointCount(0, text.length());
    if (totalCodePoints <= FIRST_CHUNK_MAX_CODEPOINTS) {
      return splitText(text);
    }
    int maxEnd = text.offsetByCodePoints(0, FIRST_CHUNK_MAX_CODEPOINTS);
    int minEnd = text.offsetByCodePoints(0, FIRST_CHUNK_MIN_CODEPOINTS);
    int sentence = -1;
    int clause = -1;
    for (int pos = maxEnd; pos > minEnd;) {
      int cp = text.codePointBefore(pos);
      if (cp == '.' || cp == '!' || cp == '?' || cp == ';' || cp == '\n') {
        sentence = pos;
        break;
      }
      if (clause < 0 && (cp == ',' || cp == ':')) {
        clause = pos;
      }
      pos -= Character.charCount(cp);
    }
    int splitAt = sentence > 0 ? sentence : clause;
    if (splitAt > 0 && splitAt < text.length()) {
      List<String> chunks = new ArrayList<>();
      chunks.add(text.substring(0, splitAt));
      chunks.addAll(splitText(text.substring(splitAt)));
      return chunks;
    }
    return splitText(text);
  }

  @Override public synchronized boolean speak(Context c, String text, String voice, float rate, float pitch,
      float volume, int stream, Runnable started, BiConsumer<Boolean, Integer> completed) {
    if (!allowed(c)) return fallback("developer role unavailable");
    if (text.trim().isEmpty()) return false;
    if (!DongLaoTeacherPack.isInstalled(c)) return fallback("offline model not installed");
    if (!validPlaybackParameters(rate, 1f)) rate = 1f;
    if (!validPlaybackParameters(1f, pitch)) pitch = 1f;
    if (voice == null || voice.isEmpty()) voice = "bich-tinh";
    voices(c);
    if (DongLaoVoices.custom(voice) && !labels.containsKey(voice)) voice = "bich-tinh";
    if (!labels.containsKey(voice)) return fallback("unknown voice");
    if (current != null) return fallback("previous utterance active");
    main.removeCallbacks(releaseIdle);
    if (delayedPrepare != null) main.removeCallbacks(delayedPrepare);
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
    if (delayedPrepare != null) main.removeCallbacks(delayedPrepare);
    Job job = current;
    if (job != null) {
      current = null;
      main.removeCallbacks(job.timeout);
      executor.remove(job);
      job.cancel();
      main.removeCallbacks(releaseIdle);
      main.postDelayed(releaseIdle, IDLE_RELEASE_MS);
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
    if (success) schedulePrepare(job.context);
    main.removeCallbacks(releaseIdle);
    main.postDelayed(releaseIdle, IDLE_RELEASE_MS);
  }

  private static byte[] readBounded(InputStream stream, int max) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[8192];
    for (int n; (n = stream.read(buffer)) != -1; ) {
      if (out.size() + n > max) throw new IOException("Catalogue too large");
      out.write(buffer, 0, n);
    }
    return out.toByteArray();
  }

  private final class Job implements Runnable {
    final Context context;
    final String text, voice;
    final float rate, pitch, volume;
    final int stream;
    final Runnable started;
    final BiConsumer<Boolean, Integer> completed;
    final Runnable timeout;
    volatile AudioTrack track;
    volatile boolean cancelled;
    volatile long deadline;
    volatile boolean waitingForAudio;
    volatile int completedChars;
    volatile String failure = "audio timeout";
    private Thread runner;
    private boolean announced;
    private volatile boolean outputError;
    private boolean resetParams;
    private final long requestedAt = SystemClock.elapsedRealtime();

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
      failure = "audio timeout";
      deadline = SystemClock.elapsedRealtime() + AUDIO_TIMEOUT_MS;
      waitingForAudio = true;
      main.removeCallbacks(timeout);
      main.postDelayed(timeout, AUDIO_TIMEOUT_MS);
    }

    void endWait() {
      waitingForAudio = false;
      main.removeCallbacks(timeout);
    }

    synchronized void cancel() {
      cancelled = true;
      endWait();
      if (runner != null) runner.interrupt();
      AudioTrack a = track;
      if (a != null) {
        try { a.pause(); } catch (RuntimeException e) { outputError = true; }
      }
    }

    private synchronized void startTrack(AudioTrack a, int written) {
      if (!active()) throw new IllegalStateException("Speech interrupted");
      if (Build.VERSION.SDK_INT >= 31) {
        try { a.setStartThresholdInFrames(Math.min(written, a.getSampleRate() * 12 / 1000)); }
        catch (RuntimeException ignored) {}
      }
      try {
        a.play();
      } catch (RuntimeException e) {
        outputError = true;
        throw e;
      }
    }

    private boolean playChunk(DongLaoTeacherRuntime model, AudioTrack a, String chunk) throws Exception {
      if (!active() || !allowed(context)) return false;
      final int outputRate = a.getSampleRate();
      final DongLaoPcmOutput output = DongLaoPcmOutput.forSpeech(outputRate);
      final short[] cached = audioCache.get(voice, chunk);
      final long[] firstBlockAt = {-1};
      final int[] firstGap = {0};
      final long startHead = a.getPlaybackHeadPosition() & 0xFFFFFFFFL;
      final int[] written = {0};
      final boolean[] playing = {a.getPlayState() == AudioTrack.PLAYSTATE_PLAYING};
      final float gain = Math.max(0f, Math.min(1f, volume));
      final DongLaoPlaybackStats.Signal signal = new DongLaoPlaybackStats.Signal();
      a.setVolume(gain);
      VoiceTempo processor = null;
      float playbackRate = 1f;
      try {
        processor = new VoiceTempo(tempoParameter(rate), tempoParameter(pitch), RATE);
        if (resetParams) {
          a.setPlaybackParams(new PlaybackParams().setSpeed(1f).setPitch(1f));
          resetParams = false;
        }
      } catch (RuntimeException e) {
        processor = null;
        playbackRate = applyPlaybackParameters(a, rate, pitch);
        resetParams = rate != 1f || pitch != 1f;
      }
      final VoiceTempo tempo = processor;
      BiConsumer<short[], Boolean> writeSamples = (source, last) -> {
        if (!last && source.length == 0) return;
        if (!last && firstBlockAt[0] != -2) {
          long now = SystemClock.elapsedRealtime();
          if (firstBlockAt[0] == -1) firstBlockAt[0] = now;
          else {
            firstGap[0] = (int) (now - firstBlockAt[0]);
            firstBlockAt[0] = -2;
          }
        }
        signal.afterTempo.add(source, 0, source.length);
        short[] samples = output.process(source, last);
        if (samples.length == 0) return;
        if (!active() || !allowed(context)) throw new IllegalStateException("Speech interrupted");
        endWait();
        int position = 0;
        long lastWrite = SystemClock.elapsedRealtime();
        while (position < samples.length && active() && allowed(context)) {
          int n = a.write(samples, position, samples.length - position, AudioTrack.WRITE_NON_BLOCKING);
          if (n < 0) {
            outputError = true;
            throw new IllegalStateException("Audio write failed");
          }
          if (n == 0) {
            if (SystemClock.elapsedRealtime() - lastWrite >= AUDIO_TIMEOUT_MS) {
              outputError = true;
              throw new IllegalStateException("Audio write timeout");
            }
            try { Thread.sleep(8); }
            catch (InterruptedException e) { throw new IllegalStateException(e); }
          } else {
            lastWrite = SystemClock.elapsedRealtime();
            signal.written.add(samples, position, n);
            position += n;
            written[0] += n;
            if (!playing[0]) {
              startTrack(a, written[0]);
              playing[0] = true;
            }
          }
          if (!announced && written[0] > 0) {
            announced = true;
            stats.start(model.backendName(), cached != null,
                SystemClock.elapsedRealtime() - requestedAt, written[0]);
            main.post(() -> {
              if (active()) {
                status("Offline playback started");
                started.run();
              }
            });
          }
        }
        if (active()) beginWait();
      };
      try {
        if (cached != null) {
          for (int off = 0; off < cached.length && active() && allowed(context); off += 1920) {
            int len = Math.min(1920, cached.length - off);
            short[] slice = (off == 0 && len == cached.length)
                ? cached : Arrays.copyOfRange(cached, off, off + len);
            signal.source.add(slice, 0, slice.length);
            writeSamples.accept(tempo == null ? slice : tempo.process(slice, false), false);
          }
        } else {
          final boolean cacheable = DongLaoAudioCache.Companion.isCacheableText(chunk);
          final ArrayList<short[]> recorded = cacheable ? new ArrayList<>() : null;
          final int[] recordedSamples = {0};
          final boolean[] recordOverflow = {false};
          model.synthesize(chunk, voice, () -> active() && allowed(context), samples -> {
            signal.source.add(samples, 0, samples.length);
            if (recorded != null && !recordOverflow[0]) {
              if (recordedSamples[0] + samples.length <= DongLaoAudioCache.MAX_ENTRY_SAMPLES) {
                recorded.add(samples);
                recordedSamples[0] += samples.length;
              } else {
                recorded.clear();
                recordOverflow[0] = true;
              }
            }
            writeSamples.accept(tempo == null ? samples : tempo.process(samples, false), false);
          });
          if (recorded != null && !recordOverflow[0] && recordedSamples[0] > 0
              && active() && allowed(context)) {
            short[] combined = new short[recordedSamples[0]];
            int dst = 0;
            for (short[] part : recorded) {
              System.arraycopy(part, 0, combined, dst, part.length);
              dst += part.length;
            }
            audioCache.put(voice, chunk, combined);
          }
        }
        short[] tail = tempo == null ? new short[0] : tempo.process(new short[0], true);
        writeSamples.accept(tail, true);
        endWait();
        if (written[0] == 0) return false;
        long until = SystemClock.elapsedRealtime() + 3000 +
            (long) (written[0] * 1000.0 / outputRate / playbackRate);
        while (active() && allowed(context)
            && ((a.getPlaybackHeadPosition() & 0xFFFFFFFFL) - startHead) < written[0]
            && SystemClock.elapsedRealtime() < until) Thread.sleep(15);
        return active() && ((a.getPlaybackHeadPosition() & 0xFFFFFFFFL) - startHead) >= written[0];
      } finally {
        stats.audio(output, firstGap[0]);
        long played = -1;
        int deviceType = -1;
        try {
          played = (a.getPlaybackHeadPosition() & 0xFFFFFFFFL) - startHead;
          android.media.AudioDeviceInfo device = a.getRoutedDevice();
          if (device != null) deviceType = device.getType();
        } catch (RuntimeException ignored) {}
        stats.record(model.backendName(), cached != null, signal, gain, played, deviceType, !active());
      }
    }

    @Override public void run() {
      synchronized (this) {
        if (cancelled) return;
        runner = Thread.currentThread();
      }
      boolean success = false;
      AudioTrack activeTrack = null;
      boolean trackFailed = false;
      int underrunsBefore = 0;
      try {
        DongLaoTeacherRuntime model = loadRuntime(context, voice);
        if (!active()) return;
        activeTrack = acquireTrack(context, stream);
        underrunsBefore = activeTrack.getUnderrunCount();
        track = activeTrack;
        for (String chunk : splitTextForPlayback(text)) {
          if (!active() || !allowed(context)) return;
          if (!chunk.trim().isEmpty()) {
            if (!waitingForAudio) beginWait();
            if (!playChunk(model, activeTrack, chunk)) return;
          }
          completedChars += chunk.length();
        }
        success = active();
      } catch (Exception | LinkageError | OutOfMemoryError e) {
        failure = e.getClass().getSimpleName();
        trackFailed = true;
        if (active() && !outputError && runtime != null) { runtime.close(); runtime = null; }
      } finally {
        synchronized (this) { track = null; }
        int underruns = 0;
        if (activeTrack != null) {
          try {
            underruns = activeTrack.getUnderrunCount() - underrunsBefore;
            if (activeTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) activeTrack.pause();
            activeTrack.flush();
          } catch (RuntimeException e) {
            outputError = true;
          }
          if (outputError && activeTrack.getSampleRate() == DongLaoPcmOutput.DOUBLE_RATE) {
            useSourceRate = true;
          }
        }
        boolean interrupted = cancelled || !active();
        stats.finish(interrupted, !interrupted && !success, underruns);
        if (resetParams || discardTrack(interrupted, trackFailed, outputError)) {
          releasePooledTrack();
        }
        Thread.interrupted();
        endWait();
        synchronized (this) { runner = null; }
        boolean played = success;
        main.post(() -> finish(this, played));
      }
    }
  }
}
