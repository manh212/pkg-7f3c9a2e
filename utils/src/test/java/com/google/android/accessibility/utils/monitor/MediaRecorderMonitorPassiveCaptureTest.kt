package com.google.android.accessibility.utils.monitor

import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder.AudioSource
import android.os.Looper
import com.google.android.accessibility.utils.output.LowLatencyAudio
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioManager
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaRecorderMonitorPassiveCaptureTest {
  private lateinit var audio: ShadowAudioManager
  private lateinit var monitor: MediaRecorderMonitor
  private var registration: PassiveMicrophoneCapture.Registration? = null
  private val changes = mutableListOf<Boolean>()

  @Before fun setUp() {
    val app = RuntimeEnvironment.getApplication<android.app.Application>()
    audio = shadowOf(app.getSystemService(AudioManager::class.java))
    audio.setActiveRecordingConfigurations(emptyList(), false)
    monitor = MediaRecorderMonitor(app)
    monitor.setMicrophoneStateChangedListener(object : MediaRecorderMonitor.MicrophoneStateChangedListener {
      override fun onMicrophoneActivated() { changes += true }
      override fun onMicrophoneDeactivated() { changes += false }
    })
    monitor.onResumeInfrastructure()
  }

  @After fun tearDown() {
    monitor.onSuspendInfrastructure()
    registration?.close()
    ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
    PassiveMicrophoneCapture.isPassiveSession(0, AudioSource.VOICE_RECOGNITION)
  }

  private fun passive() {
    registration = checkNotNull(PassiveMicrophoneCapture.register(401, AudioSource.VOICE_RECOGNITION) {})
  }

  private fun config(session: Int, source: Int = AudioSource.VOICE_RECOGNITION) =
    audio.createActiveRecordingConfiguration(session, source, "same.app")

  private fun update(vararg configs: AudioRecordingConfiguration) {
    audio.setActiveRecordingConfigurations(configs.toList(), true)
    shadowOf(Looper.getMainLooper()).idle()
  }

  @Test fun wakeCaptureDoesNotMuteNavigationOrForceDirectTts() {
    passive()
    update(config(401))
    assertFalse(monitor.isMicrophoneActive)
    assertFalse(monitor.isVoiceRecognitionActive)
    assertFalse(LowLatencyAudio.isMicrophoneInUse())
    registration!!.close()
    update(config(401))
    update()
    assertTrue(changes.isEmpty())
  }

  @Test fun dictationFromTheSameAppStillActivatesWhileWakeCaptureExists() {
    passive()
    update(config(401))
    update(config(401), config(402))
    assertTrue(monitor.isMicrophoneActive)
    assertTrue(monitor.isVoiceRecognitionActive)
    assertTrue(LowLatencyAudio.isMicrophoneInUse())
    assertEquals(listOf(true), changes)
    update(config(402))
    assertEquals(listOf(true), changes)
    update(config(401))
    assertFalse(monitor.isMicrophoneActive)
    assertFalse(monitor.isVoiceRecognitionActive)
    assertEquals(listOf(true, false), changes)
  }

  @Test fun ordinaryRecordingAndRecognitionTransitionsRemainIndependent() {
    passive()
    update(config(401), config(403, AudioSource.MIC))
    assertTrue(monitor.isMicrophoneActive)
    assertFalse(monitor.isVoiceRecognitionActive)
    update(config(401), config(403, AudioSource.MIC), config(402))
    assertTrue(monitor.isVoiceRecognitionActive)
    update(config(401), config(403, AudioSource.MIC))
    assertFalse(monitor.isVoiceRecognitionActive)
    assertTrue(LowLatencyAudio.isMicrophoneInUse())
    assertEquals(listOf(true), changes)
    update(config(401))
    assertEquals(listOf(true, false), changes)
  }

  @Test fun infrastructureResumesWithoutTreatingAnExistingWakeCaptureAsDictation() {
    monitor.onSuspendInfrastructure()
    passive()
    audio.setActiveRecordingConfigurations(listOf(config(401)), false)
    monitor.onResumeInfrastructure()
    assertFalse(monitor.isMicrophoneActive)
    assertFalse(monitor.isVoiceRecognitionActive)
    assertFalse(LowLatencyAudio.isMicrophoneInUse())
  }

  @Test fun silencedRecognitionDoesNotSuppressTextFeedback() {
    val silenced = config(402)
    ReflectionHelpers.setField(silenced, "mClientSilenced", true)
    update(silenced)
    assertFalse(monitor.isMicrophoneActive)
    assertFalse(monitor.isVoiceRecognitionActive)
    assertTrue(changes.isEmpty())
  }
}
