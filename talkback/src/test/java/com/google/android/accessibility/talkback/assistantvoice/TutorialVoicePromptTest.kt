package com.google.android.accessibility.talkback.assistantvoice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TutorialVoicePromptTest {
  @Test fun missingVoiceIsOfferedAgainUnlessAlreadyDownloading() {
    assertTrue(TutorialVoicePrompt.shouldOffer(true, true, false, false))
    assertTrue(TutorialVoicePrompt.shouldOffer(true, true, false, false))
    assertFalse(TutorialVoicePrompt.shouldOffer(true, true, true, false))
    assertFalse(TutorialVoicePrompt.shouldOffer(true, true, false, true))
    assertFalse(TutorialVoicePrompt.shouldOffer(false, true, false, false))
    assertFalse(TutorialVoicePrompt.shouldOffer(true, false, false, false))
  }
}
