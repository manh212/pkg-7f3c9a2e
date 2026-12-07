package com.google.android.accessibility.talkback.actor.voicecommands

import android.app.Application
import android.app.assist.AssistContent
import android.content.ClipboardManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.google.android.accessibility.talkback.taskassistant.AssistantConversationActivity
import com.google.android.accessibility.talkback.taskassistant.MeridianAssistContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceCommandDeviceCompletionTest {
  @Before fun clearBefore() { MeridianAssistContext.clear() }
  @After fun clearAfter() { MeridianAssistContext.clear() }

  @Test fun missingPageContextReportsFailureWithoutClaimingACopy() {
    val context: Application = RuntimeEnvironment.getApplication()
    val outcomes = mutableListOf<Boolean>()
    val completion = VoiceCommandCompletion({ outcomes.add(it) }, { true })
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard.setPrimaryClip(ClipData.newPlainText("Existing", "unchanged"))

    assertTrue(VoiceCommandDeviceActions.tryHandleWithCompletion(context, "Sao chép link này", {}, completion))
    assertEquals(listOf(false), outcomes)
    assertEquals("unchanged", clipboard.primaryClip!!.getItemAt(0).text.toString())
  }

  @Test fun copyingAFreshPageReportsTheVerifiedClipboardResultOnce() {
    val context: Application = RuntimeEnvironment.getApplication()
    val uri = Uri.parse("https://example.com/page")
    MeridianAssistContext.updateAssist(null, AssistContent().apply { webUri = uri })
    val outcomes = mutableListOf<Boolean>()
    val completion = VoiceCommandCompletion({ outcomes.add(it) }, { true })

    assertTrue(VoiceCommandDeviceActions.tryHandleWithCompletion(context, "Sao chép link này", {}, completion))
    assertEquals(uri.toString(), context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
    completion.finish(false)
    assertEquals(listOf(true), outcomes)
  }

  @Test fun launchingASearchOnceDoesNotProveItsResultsAreReadyForAChain() {
    val context: Application = RuntimeEnvironment.getApplication()
    val outcomes = mutableListOf<Boolean>()
    val completion = VoiceCommandCompletion({ outcomes.add(it) }, { true }, Handler(Looper.getMainLooper()), true)
    val launch = Intent(context, AssistantConversationActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val method = VoiceCommandDeviceActions::class.java.getDeclaredMethod("launchSearch",
      Context::class.java, List::class.java, VoiceCommandCompletion::class.java).apply { isAccessible = true }

    assertEquals(true, method.invoke(VoiceCommandDeviceActions, context, listOf(launch), completion))
    assertEquals(listOf(false), outcomes)
    assertEquals(launch.component, shadowOf(context).nextStartedActivity.component)
    assertNull(shadowOf(context).nextStartedActivity)
  }
}
