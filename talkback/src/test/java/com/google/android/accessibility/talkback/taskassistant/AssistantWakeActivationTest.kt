package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.appstore.selectMeridianReader
import android.app.KeyguardManager
import android.provider.Settings
import com.google.android.accessibility.talkback.TalkBackService
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["com.google.android.accessibility.talkback.licensing"],
  shadows = [TaskAssistantEntryTest.LicenseShadow::class, AssistantWakeActivationTest.ReaderShadow::class])
class AssistantWakeActivationTest {
  @Implements(value = TalkBackService::class, isInAndroidSdk = false)
  class ReaderShadow {
    @Implementation fun startAssistantVoiceListening(): Boolean {
      starts++
      return accepted
    }
    companion object {
      var reader: TalkBackService? = null
      var active = true
      var accepted = true
      var starts = 0
      @Implementation @JvmStatic fun getInstance(): TalkBackService? = reader
      @Implementation @JvmStatic fun isServiceActive(): Boolean = active
    }
  }

  private val app: android.app.Application get() = RuntimeEnvironment.getApplication()
  private var previousAssistant: String? = null
  private var previousInteraction: String? = null
  private var previousActive: Any? = null
  private fun activeService() = MeridianVoiceInteractionService::class.java.getDeclaredField("active").apply { isAccessible = true }

  @Before fun setUp() {
    selectMeridianReader(true)
    ReaderShadow.reader = Robolectric.buildService(TalkBackService::class.java).get()
    ReaderShadow.active = true
    ReaderShadow.accepted = true
    ReaderShadow.starts = 0
    previousActive = activeService().get(null)
    activeService().set(null, null)
    previousAssistant = Settings.Secure.getString(app.contentResolver, "assistant")
    previousInteraction = Settings.Secure.getString(app.contentResolver, "voice_interaction_service")
    Settings.Secure.putString(app.contentResolver, "assistant",
      android.content.ComponentName(app, MeridianAssistActivity::class.java).flattenToShortString())
    Settings.Secure.putString(app.contentResolver, "voice_interaction_service", null)
    shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
  }

  @After fun tearDown() {
    activeService().set(null, previousActive)
    Settings.Secure.putString(app.contentResolver, "assistant", previousAssistant)
    Settings.Secure.putString(app.contentResolver, "voice_interaction_service", previousInteraction)
    ReaderShadow.reader = null
    MeridianAssistContext.clear()
  }

  @Test fun staleActiveReaderAndPausedReaderCannotWakeAssistant() {
    selectMeridianReader(false)
    assertFalse(MeridianVoiceInteractionService.wake(app))
    selectMeridianReader(true)
    val pause = com.google.android.accessibility.talkback.pause.PauseController::class.java
      .getDeclaredField("pausedNow").apply { isAccessible = true }
    val original = pause.getBoolean(null)
    try {
      pause.setBoolean(null, true)
      assertTrue(com.google.android.accessibility.talkback.appstore.MeridianReaderGate.isEnabled(app))
      assertFalse(MeridianVoiceInteractionService.wake(app))
      assertEquals(0, ReaderShadow.starts)
    } finally {
      pause.setBoolean(null, original)
    }
  }

  @Test fun selectedAssistActivityStartsListeningWithoutABoundVoiceInteractionService() {
    assertTrue(MeridianVoiceInteractionService.isDefaultAssistant(app))
    assertTrue(MeridianVoiceInteractionService.wake(app))
    assertEquals(1, ReaderShadow.starts)
    assertNull(shadowOf(app).nextStartedActivity)
  }

  @Test fun unavailableDirectListeningOpensTheConversationInsteadOfDroppingTheWake() {
    ReaderShadow.accepted = false
    assertTrue(MeridianVoiceInteractionService.wake(app))
    assertEquals(1, ReaderShadow.starts)
    val intent = shadowOf(app).nextStartedActivity
    assertEquals(AssistantConversationActivity::class.java.name, intent.component?.className)
    assertTrue(intent.getBooleanExtra("listen", false))
    assertTrue(intent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK != 0)
  }

  @Test fun lockedWakeOpensThePrivacyAwareConversationWithoutStartingUnlockedCommands() {
    shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
    assertTrue(MeridianVoiceInteractionService.wake(app))
    assertEquals(0, ReaderShadow.starts)
    assertEquals(AssistantConversationActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
  }

  @Test fun wakeIsRejectedAfterAnotherAssistantIsSelectedOrTheScreenReaderStops() {
    Settings.Secure.putString(app.contentResolver, "assistant", "other.app/.Assistant")
    assertFalse(MeridianVoiceInteractionService.wake(app))
    Settings.Secure.putString(app.contentResolver, "assistant",
      android.content.ComponentName(app, MeridianAssistActivity::class.java).flattenToShortString())
    ReaderShadow.active = false
    assertFalse(MeridianVoiceInteractionService.wake(app))
    assertEquals(0, ReaderShadow.starts)
    assertNull(shadowOf(app).nextStartedActivity)
  }

  @Test fun unbindingTheSystemVoiceServiceDoesNotStopTheSeparateWakeListener() {
    val stopped = mutableListOf<String?>()
    val service = Robolectric.buildService(MeridianVoiceInteractionService::class.java).get()
    val context = object : android.content.ContextWrapper(app) {
      override fun stopService(intent: android.content.Intent): Boolean {
        stopped += intent.component?.className
        return true
      }
    }
    org.robolectric.util.ReflectionHelpers.setField(service, "mBase", context)
    service.onShutdown()
    assertFalse(stopped.contains(AssistantWakeService::class.java.name))
  }

  @Test fun enabledSwitchDoesNotClaimThatAFailedBackgroundServiceIsRunning() {
    val prefs = com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(app)
    prefs.edit().putBoolean(AssistantWakeSettings.ENABLED, true).putString(AssistantWakeService.STATE, "failed").apply()
    assertEquals("Chưa khởi động được nghe nền", AssistantWakeService.status(app))
    assertTrue(AssistantWakeService.diagnostics(app).contains("wake_running=false"))
    prefs.edit().putBoolean(AssistantWakeSettings.ENABLED, false).apply()
    assertEquals("", AssistantWakeService.status(app))
  }
}
