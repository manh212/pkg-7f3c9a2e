package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AssistantRecognitionTest {
  @get:Rule val temporary = TemporaryFolder()

  @Test fun recognitionRequiresACompleteModelInTheAssistantPackage() {
    val readerModel = temporary.newFolder("reader")
    val assistantModel = temporary.newFolder("assistant")
    for (part in ZipformerModels.Part.entries) {
      RandomAccessFile(File(readerModel, part.fileName), "rw").use { it.setLength(part.sizeBytes) }
    }
    assertNull(AssistantRecognition.modelDirectory(null))
    assertNull(AssistantRecognition.modelDirectory(assistantModel))
    for (part in ZipformerModels.Part.entries) {
      RandomAccessFile(File(assistantModel, part.fileName), "rw").use { it.setLength(part.sizeBytes) }
    }
    assertEquals(assistantModel, AssistantRecognition.modelDirectory(assistantModel))
    File(assistantModel, ZipformerModels.Part.TOKENS.fileName).writeText("partial")
    assertNull(AssistantRecognition.modelDirectory(assistantModel))
  }

  @Test fun onlyTheAssistantPackageCanExposeItsSecondarySpeechEngine() {
    assertTrue(FeaturePlugins.acceptsEngine(FeaturePlugins.ASSISTANT, FeaturePlugins.ASSISTANT_CLASS, FeaturePlugins.ZIPFORMER_CLASS))
    assertTrue(FeaturePlugins.acceptsEngine(FeaturePlugins.ASSISTANT, FeaturePlugins.ASSISTANT_CLASS, "com.google.android.accessibility.talkback.plugins.runtime.AssistantRuntime"))
    assertFalse(FeaturePlugins.acceptsEngine("other", FeaturePlugins.ASSISTANT_CLASS, FeaturePlugins.ZIPFORMER_CLASS))
    assertFalse(FeaturePlugins.acceptsEngine(FeaturePlugins.ASSISTANT, FeaturePlugins.ASSISTANT_CLASS, FeaturePlugins.SODA_CLASS))
    assertTrue(FeaturePlugins.acceptsEngine(FeaturePlugins.DICTATION, FeaturePlugins.ZIPFORMER_CLASS, FeaturePlugins.SODA_CLASS))
  }
}
