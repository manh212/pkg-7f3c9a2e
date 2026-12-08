/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.utils.monitor;

import static android.media.MediaRecorder.AudioSource.CAMCORDER;
import static android.media.MediaRecorder.AudioSource.DEFAULT;
import static android.media.MediaRecorder.AudioSource.MIC;
import static android.media.MediaRecorder.AudioSource.UNPROCESSED;
import static android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION;
import static android.media.MediaRecorder.AudioSource.VOICE_PERFORMANCE;
import static android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION;

import android.content.Context;
import android.media.AudioManager;
import android.media.AudioManager.AudioRecordingCallback;
import android.media.AudioRecordingConfiguration;
import android.os.Build;
import androidx.annotation.VisibleForTesting;
import com.google.android.accessibility.utils.output.LowLatencyAudio;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.List;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Monitors usage of microphone. */
public class MediaRecorderMonitor {
  private static final String TAG = "MediaRecorderMonitor";
  /** Listens the microphone state changed event and callback. */
  public interface MicrophoneStateChangedListener {
    // Callbacks when microphone just activated.
    void onMicrophoneActivated();

    // Callbacks when microphone just de-activated.
    void onMicrophoneDeactivated();
  }

  private final @Nullable AudioManager audioManager;
  private final AudioRecordingCallback audioRecordingCallback;

  private @Nullable MicrophoneStateChangedListener listener;
  private volatile boolean isRecording = false;
  private volatile boolean isVoiceRecognitionActive = false;
  private boolean hasPassiveCapture;

  public MediaRecorderMonitor(Context context) {
    audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    audioRecordingCallback =
        new AudioRecordingCallback() {
          @Override
          public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
            super.onRecordingConfigChanged(configs);
            updateRecordingState(configs, true);
          }
        };
  }

  public boolean isMicrophoneActive() {
    return isRecording;
  }

  public boolean isVoiceRecognitionActive() {
    return isVoiceRecognitionActive;
  }

  public void onResumeInfrastructure() {
    if (audioManager != null) {
      audioManager.registerAudioRecordingCallback(audioRecordingCallback, null);
      updateRecordingState(audioManager.getActiveRecordingConfigurations(), false);
    }
  }

  public void onSuspendInfrastructure() {
    if (audioManager != null) {
      audioManager.unregisterAudioRecordingCallback(audioRecordingCallback);
    }
    isRecording = false;
    isVoiceRecognitionActive = false;
    hasPassiveCapture = false;
    LowLatencyAudio.setMicrophoneInUse(false);
  }

  public void setMicrophoneStateChangedListener(MicrophoneStateChangedListener listener) {
    this.listener = listener;
  }

  private void updateRecordingState(List<AudioRecordingConfiguration> configs, boolean notify) {
    boolean wasRecording = isRecording;
    boolean wasRecognizing = isVoiceRecognitionActive;
    boolean hadPassiveCapture = hasPassiveCapture;
    isVoiceRecognitionActive = containsAudioSourceVoiceRecognition(configs);
    isRecording = containsAudioSources(configs);
    hasPassiveCapture = configs != null && configs.stream().anyMatch(MediaRecorderMonitor::isPassiveCapture);
    LowLatencyAudio.setMicrophoneInUse(isRecording);
    if (wasRecording != isRecording || wasRecognizing != isVoiceRecognitionActive
        || hadPassiveCapture != hasPassiveCapture) {
      LogUtils.d(TAG, "Recording active=%b voice=%b passive=%b",
          isRecording, isVoiceRecognitionActive, hasPassiveCapture);
    }
    if (notify && listener != null && wasRecording != isRecording) {
      if (isRecording) {
        listener.onMicrophoneActivated();
      } else {
        listener.onMicrophoneDeactivated();
      }
    }
  }

  private static boolean isPassiveCapture(AudioRecordingConfiguration config) {
    return PassiveMicrophoneCapture.isPassiveSession(
        config.getClientAudioSessionId(), config.getClientAudioSource());
  }

  private static boolean containsAudioSources(List<AudioRecordingConfiguration> configs) {
    if (configs == null) {
      return false;
    }
    for (AudioRecordingConfiguration config : configs) {
      boolean silenced =
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && config.isClientSilenced();
      if (!isPassiveCapture(config) && recordsMicrophone(config.getClientAudioSource(), silenced)) {
        return true;
      }
    }
    return false;
  }

  @VisibleForTesting
  static boolean recordsMicrophone(int source, boolean silenced) {
    if (silenced) {
      return false;
    }
    return switch (source) {
      case DEFAULT,
          MIC,
          CAMCORDER,
          VOICE_RECOGNITION,
          VOICE_COMMUNICATION,
          UNPROCESSED,
          VOICE_PERFORMANCE ->
          true;
      default -> false;
    };
  }

  private static boolean containsAudioSourceVoiceRecognition(
      List<AudioRecordingConfiguration> configs) {
    if (configs == null) {
      return false;
    }
    for (AudioRecordingConfiguration config : configs) {
      boolean silenced =
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && config.isClientSilenced();
      if (!isPassiveCapture(config) && !silenced
          && config.getClientAudioSource() == VOICE_RECOGNITION) {
        return true;
      }
    }
    return false;
  }
}
