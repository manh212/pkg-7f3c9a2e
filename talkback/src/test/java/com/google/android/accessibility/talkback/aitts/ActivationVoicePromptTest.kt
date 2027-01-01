package com.google.android.accessibility.talkback.aitts

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ActivationVoicePromptTest {
  @get:Rule val temp = TemporaryFolder()

  @Test fun onlyOnePromptForAnInstallationEvenAcrossAccounts() {
    val marker = File(temp.root, "prompted")
    assertTrue(ActivationVoicePrompt.claim(marker, false, false, false))
    assertFalse(ActivationVoicePrompt.claim(marker, false, false, false))
    assertTrue(marker.delete())
    assertTrue(ActivationVoicePrompt.claim(marker, false, false, false))
  }

  @Test fun installedOrPreviouslyPromptedNeverAsksAgain() {
    val ready = File(temp.root, "ready")
    assertFalse(ActivationVoicePrompt.claim(ready, false, true, false))
    assertFalse(ActivationVoicePrompt.claim(ready, false, false, false))
    val legacy = File(temp.root, "legacy")
    assertFalse(ActivationVoicePrompt.claim(legacy, true, false, false))
    assertFalse(ActivationVoicePrompt.claim(legacy, false, false, false))
  }

  @Test fun activeDownloadDoesNotConsumeThePrompt() {
    val marker = File(temp.root, "downloading")
    assertFalse(ActivationVoicePrompt.claim(marker, false, false, true))
    assertFalse(marker.exists())
    assertTrue(ActivationVoicePrompt.claim(marker, false, false, false))
  }
}
