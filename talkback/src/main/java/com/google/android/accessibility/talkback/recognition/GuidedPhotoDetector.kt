package com.google.android.accessibility.talkback.recognition

import android.content.Context
import android.graphics.Bitmap
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.imagecaption.OfflineModels

internal class GuidedPhotoDetector(private val context: Context) : AutoCloseable {
  private val frames = GuidedPhotoFrameAnalyzer(context.getString(R.string.guided_photo_document))
  private val extension = loadExtension()

  private fun loadExtension(): GuidedPhotoPlugin {
    val id = FeaturePlugins.GUIDED_PHOTO
    val resources = PluginManager.featureContext(context, id)
      ?: throw IllegalStateException("Guided photo resources unavailable")
    return FeaturePlugins.newEngine(
      context, id, FeaturePlugins.GUIDED_PHOTO_CLASS, GuidedPhotoPlugin::class.java,
      arrayOf(Context::class.java, String::class.java),
      resources, context.getString(R.string.guided_photo_face),
    ) ?: throw IllegalStateException("Guided photo package unavailable")
  }

  fun analyze(bitmap: Bitmap): PhotoObservation {
    val foundFaces = extension.detectFaces(bitmap)
    return frames.analyze(bitmap, foundFaces) {
      val assets = if (FeaturePlugins.isStandalone(context, FeaturePlugins.GUIDED_PHOTO)) {
        listOf(OfflineModels.guidedObjects)
      } else {
        listOf(OfflineModels.guidedObjects, OfflineModels.objects)
      }
      val models = assets.mapNotNull { asset ->
        OfflineModels.file(context, asset).takeIf { it.isFile && it.length() == asset.size }
      }
      extension.detectObjects(bitmap, models.toTypedArray())
    }
  }

  override fun close() = extension.close()
}
