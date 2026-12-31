package com.google.android.libraries.accessibility.utils.log;

import androidx.annotation.WorkerThread;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.checkerframework.checker.nullness.qual.Nullable;

final class AsyncLogFileWriter {
  private static final long FLUSH_DELAY_MS = 200;
  private static final long ERROR_LOG_MAX_BYTES = 5L * 1024 * 1024;
  static final long ERROR_RETENTION_MS = 7L * 24 * 60 * 60 * 1000;
  private static final int TIMESTAMP_PREFIX_LENGTH = 23;

  private final Object submissionLock = new Object();
  private final ScheduledExecutorService executor;
  private final Consumer<IOException> errorHandler;
  private final long maxBytes;
  private final SimpleDateFormat timestampFormat =
      new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);

  private volatile @Nullable File configuredFile;
  private boolean enabled;
  private @Nullable File file;
  private @Nullable File oldFile;
  private @Nullable File errorFile;
  private @Nullable OutputStream stream;
  private @Nullable OutputStream errorStream;
  private @Nullable ScheduledFuture<?> pendingFlush;
  private long bytesWritten;
  private long errorBytesWritten;

  AsyncLogFileWriter(
      long maxBytes, ScheduledExecutorService executor, Consumer<IOException> errorHandler) {
    this.maxBytes = maxBytes;
    this.executor = executor;
    this.errorHandler = errorHandler;
    this.timestampFormat.setLenient(false);
  }

  void setFile(@Nullable File nextFile) {
    synchronized (submissionLock) {
      configuredFile = nextFile;
      executor.execute(
          () -> {
            closeVerboseStream();
            closeErrorStream();
            file = nextFile;
            oldFile = nextFile == null ? null : oldFileFor(nextFile);
            errorFile = nextFile == null ? null : errorFileFor(nextFile);
            pruneExpiredErrors(System.currentTimeMillis());
          });
    }
  }

  @Nullable File getFile() {
    return configuredFile;
  }

  @Nullable File getOldFile() {
    File current = configuredFile;
    return current == null ? null : oldFileFor(current);
  }

  @Nullable File getErrorFile() {
    File current = configuredFile;
    return current == null ? null : errorFileFor(current);
  }

  private static File oldFileFor(File file) {
    return new File(file.getParentFile(), LogUtils.LOG_OLD_FILE_NAME);
  }

  private static File errorFileFor(File file) {
    return new File(file.getParentFile(), LogUtils.ERROR_LOG_FILE_NAME);
  }

  void setEnabled(boolean nextEnabled) {
    synchronized (submissionLock) {
      enabled = nextEnabled;
      if (!nextEnabled) {
        executor.execute(
            () -> {
              deleteVerboseFiles();
              pruneExpiredErrors(System.currentTimeMillis());
            });
      }
    }
  }

  void append(long timestamp, char priority, String tag, String message) {
    append(timestamp, priority, Thread.currentThread().getName(), tag, message, false);
  }

  void append(
      long timestamp,
      char priority,
      @Nullable String threadName,
      String tag,
      String message,
      boolean forceWrite) {
    synchronized (submissionLock) {
      if ((!enabled && !forceWrite) || configuredFile == null) {
        return;
      }
      boolean writeVerbose = enabled;
      boolean writeError = forceWrite;
      String safeThread =
          (threadName == null || threadName.isEmpty()) ? "unknown" : threadName;
      executor.execute(
          () -> write(timestamp, priority, safeThread, tag, message, writeVerbose, writeError));
    }
  }

  @WorkerThread
  boolean flush() {
    return await(
        () -> {
          boolean flushed = flushStreams();
          pruneExpiredErrors(System.currentTimeMillis());
          return flushed;
        },
        false);
  }

  @WorkerThread
  boolean clear() {
    return await(
        () -> {
          boolean deletedVerbose = deleteVerboseFiles();
          closeErrorStream();
          boolean deletedError = errorFile != null && errorFile.delete();
          return deletedVerbose || deletedError;
        },
        false);
  }

  @WorkerThread
  private <T> T await(Callable<T> task, T failureValue) {
    Future<T> future;
    synchronized (submissionLock) {
      future = executor.submit(task);
    }
    try {
      return future.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (ExecutionException e) {
      errorHandler.accept(new IOException("Cannot finish the debug log operation", e.getCause()));
    }
    return failureValue;
  }

  private void write(
      long timestamp,
      char priority,
      String threadName,
      String tag,
      String message,
      boolean writeVerbose,
      boolean writeError) {
    if (file == null) {
      return;
    }
    timestampFormat.setTimeZone(TimeZone.getDefault());
    String line =
        timestampFormat.format(new Date(timestamp))
            + " ["
            + threadName
            + "] "
            + priority
            + "/"
            + tag
            + ": "
            + message
            + "\n";
    byte[] bytes = line.getBytes(StandardCharsets.UTF_8);

    if (writeVerbose) {
      try {
        if (stream == null) {
          openVerboseStream();
        }
        if (bytesWritten > maxBytes) {
          closeVerboseStream();
          if (oldFile != null) {
            oldFile.delete();
            if (!file.renameTo(oldFile)) {
              throw new IOException("Cannot rotate the debug log file");
            }
          }
          openVerboseStream();
        }
        stream.write(bytes);
        bytesWritten += bytes.length;
      } catch (IOException e) {
        closeVerboseStream();
        errorHandler.accept(e);
      }
    }

    if (writeError && errorFile != null) {
      try {
        if (errorStream == null) {
          openErrorStream();
        }
        if (errorBytesWritten > ERROR_LOG_MAX_BYTES) {
          pruneExpiredErrors(timestamp);
          if (errorFile.exists() && errorFile.length() > ERROR_LOG_MAX_BYTES) {
            errorFile.delete();
          }
          openErrorStream();
        }
        errorStream.write(bytes);
        errorBytesWritten += bytes.length;
      } catch (IOException e) {
        closeErrorStream();
        errorHandler.accept(e);
      }
    }

    if (pendingFlush == null && (stream != null || errorStream != null)) {
      pendingFlush =
          executor.schedule(
              () -> {
                pendingFlush = null;
                flushStreams();
              },
              FLUSH_DELAY_MS,
              TimeUnit.MILLISECONDS);
    }
  }

  private boolean deleteVerboseFiles() {
    closeVerboseStream();
    boolean deleted = file != null && file.delete();
    return (oldFile != null && oldFile.delete()) || deleted;
  }

  private void pruneExpiredErrors(long nowMs) {
    if (errorFile == null || !errorFile.exists() || errorFile.length() == 0) {
      return;
    }
    closeErrorStream();
    long cutoffMs = nowMs - ERROR_RETENTION_MS;
    if (errorFile.lastModified() > 0 && errorFile.lastModified() < cutoffMs) {
      errorFile.delete();
      return;
    }
    File temp = new File(errorFile.getParentFile(), LogUtils.ERROR_LOG_FILE_NAME + ".tmp");
    boolean droppedAny = false;
    boolean keptAny = false;
    timestampFormat.setTimeZone(TimeZone.getDefault());
    try (BufferedReader reader =
            new BufferedReader(
                new InputStreamReader(new FileInputStream(errorFile), StandardCharsets.UTF_8));
        BufferedWriter writer =
            new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(temp, false), StandardCharsets.UTF_8))) {
      boolean keepCurrentEntry = true;
      String line;
      while ((line = reader.readLine()) != null) {
        Long parsedMs = parseTimestampPrefix(line);
        if (parsedMs != null) {
          keepCurrentEntry = parsedMs >= cutoffMs;
        }
        if (keepCurrentEntry) {
          writer.write(line);
          writer.write('\n');
          keptAny = true;
        } else {
          droppedAny = true;
        }
      }
    } catch (IOException e) {
      temp.delete();
      errorHandler.accept(e);
      return;
    }
    if (!droppedAny) {
      temp.delete();
      return;
    }
    if (!keptAny) {
      temp.delete();
      errorFile.delete();
      return;
    }
    if (!temp.renameTo(errorFile)) {
      errorFile.delete();
      if (!temp.renameTo(errorFile)) {
        temp.delete();
      }
    }
  }

  private @Nullable Long parseTimestampPrefix(String line) {
    if (line.length() < TIMESTAMP_PREFIX_LENGTH) {
      return null;
    }
    if (line.charAt(4) != '-' || line.charAt(7) != '-' || line.charAt(10) != ' ') {
      return null;
    }
    try {
      Date parsed = timestampFormat.parse(line.substring(0, TIMESTAMP_PREFIX_LENGTH));
      return parsed == null ? null : parsed.getTime();
    } catch (ParseException e) {
      return null;
    }
  }

  private void openVerboseStream() throws IOException {
    File parent = file.getParentFile();
    if (parent != null) {
      parent.mkdirs();
    }
    stream = new BufferedOutputStream(new FileOutputStream(file, true));
    bytesWritten = file.length();
  }

  private void openErrorStream() throws IOException {
    File parent = errorFile.getParentFile();
    if (parent != null) {
      parent.mkdirs();
    }
    errorStream = new BufferedOutputStream(new FileOutputStream(errorFile, true));
    errorBytesWritten = errorFile.length();
  }

  private boolean flushStreams() {
    cancelPendingFlush();
    boolean ok = true;
    try {
      if (stream != null) {
        stream.flush();
      }
    } catch (IOException e) {
      closeVerboseStream();
      errorHandler.accept(e);
      ok = false;
    }
    try {
      if (errorStream != null) {
        errorStream.flush();
      }
    } catch (IOException e) {
      closeErrorStream();
      errorHandler.accept(e);
      ok = false;
    }
    return ok;
  }

  private void closeVerboseStream() {
    cancelPendingFlush();
    if (stream != null) {
      try {
        stream.close();
      } catch (IOException e) {
        errorHandler.accept(e);
      }
      stream = null;
    }
  }

  private void closeErrorStream() {
    cancelPendingFlush();
    if (errorStream != null) {
      try {
        errorStream.close();
      } catch (IOException e) {
        errorHandler.accept(e);
      }
      errorStream = null;
    }
  }

  private void cancelPendingFlush() {
    if (pendingFlush != null) {
      pendingFlush.cancel(false);
      pendingFlush = null;
    }
  }
}
