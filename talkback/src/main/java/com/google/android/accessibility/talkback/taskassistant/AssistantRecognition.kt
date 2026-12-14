package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.content.Context
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.dictation.SpeechTranscriber
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import java.io.File

internal object AssistantRecognition {
  internal fun modelDirectory(root: File?): File? = root?.takeIf { directory ->
    ZipformerModels.Part.entries.all { File(directory, it.fileName).length() == it.sizeBytes }
  }

  fun voiceActivityModel(context: Context): File? =
    FeaturePlugins.bundledAsset(context, FeaturePlugins.ASSISTANT, "silero-vad-v1/silero_vad.onnx")
      ?.takeIf { it.isFile && it.length() > 0L }

  fun directory(context: Context): File? = modelDirectory(
    FeaturePlugins.bundledAsset(context, FeaturePlugins.ASSISTANT, "zipformer-vi-v1"))

  fun ready(context: Context): Boolean = FeaturePlugins.isInstalled(context, FeaturePlugins.ASSISTANT) && directory(context) != null &&
    AssistantRuntimeBridge.available(context) != null

  fun newEngine(context: Context): SpeechTranscriber? {
    if (!MeridianReaderGate.isEnabled(context)) return null
    val directory = directory(context) ?: return null
    return FeaturePlugins.newEngine(context, FeaturePlugins.ASSISTANT, FeaturePlugins.ZIPFORMER_CLASS,
      SpeechTranscriber::class.java, arrayOf(File::class.java), directory)
  }
}
