package com.google.android.accessibility.talkback.appstore

import android.content.Context
import androidx.annotation.VisibleForTesting
import java.util.concurrent.ConcurrentHashMap
import com.google.android.accessibility.talkback.imagecaption.OcrRecognizerPlugin

internal object FeaturePlugins {
  const val LOCAL_LLM = "local_llm"
  const val QR_BARCODE = "live_qr_barcode"
  const val OCR = "offline_ocr"
  const val GUIDED_PHOTO = "guided_photo"
  const val OFFLINE_TRANSLATION = "offline_translation"
  const val GUIDED_PHOTO_CLASS = "com.google.android.accessibility.talkback.plugins.GuidedPhotoPluginEngine"
  const val OFFLINE_TRANSLATION_CLASS = "com.google.android.accessibility.talkback.plugins.OfflineTranslationPlugin"
  const val VISION = "vision_runtime"
  const val CURRENCY = "currency_reader"
  const val OBJECT_FINDER = "object_finder"
  const val COLOR = "live_color"
  const val LIGHT = "live_light"
  const val DICTATION = "offline_dictation"
  const val DOCUMENT_LABEL = "live_document_label"
  const val LOTTERY = "live_lottery"
  const val PEOPLE = "live_people"
  const val DOORS = "live_doors"
  private const val PACKAGE = "com.google.android.accessibility.talkback.plugins"
  const val CURRENCY_CLASS = "$PACKAGE.CurrencyReaderPluginEngine"
  const val OBJECT_FINDER_CLASS = "$PACKAGE.ObjectFinderPluginEngine"
  const val COLOR_CLASS = "$PACKAGE.LiveColorPluginEngine"
  const val LIGHT_CLASS = "$PACKAGE.LiveLightPluginEngine"
  const val ZIPFORMER_CLASS = "$PACKAGE.ZipformerPluginEngine"
  const val SODA_CLASS = "$PACKAGE.SodaPluginEngine"
  const val DOCUMENT_LABEL_CLASS = "$PACKAGE.DocumentLabelPluginEngine"
  const val LOTTERY_CLASS = "$PACKAGE.LotteryPluginEngine"
  const val PEOPLE_CLASS = "$PACKAGE.PeoplePluginEngine"
  const val DOORS_CLASS = "$PACKAGE.DoorsPluginEngine"
  const val LOCAL_LLM_CLASS = "$PACKAGE.LocalLlmPluginEngine"
  const val QR_BARCODE_CLASS = "$PACKAGE.QrBarcodePluginEngine"
  private const val OCR_CLASS = "$PACKAGE.TesseractPluginEngine"
  private var ocrClass: Class<*>? = null
  private var ocr: OcrRecognizerPlugin? = null

  fun usesNoBackupStorage(id: String): Boolean =
    id in packagesInPrivateStorage

  private val packagesInPrivateStorage = setOf(
    VnspeakIntegration.PLUGIN_ID, LOCAL_LLM, QR_BARCODE, OCR, GUIDED_PHOTO,
    OFFLINE_TRANSLATION, VISION, CURRENCY, OBJECT_FINDER, COLOR, LIGHT,
    DICTATION, DOCUMENT_LABEL, LOTTERY, PEOPLE, DOORS,
  )

  fun visionDependency(id: String, minimumApi: Int): String? =
    VISION.takeIf { minimumApi >= 6 && id in setOf(GUIDED_PHOTO, CURRENCY, OBJECT_FINDER) }

  fun packageDependency(id: String, minimumApi: Int): String? =
    if (id == DOCUMENT_LABEL && minimumApi >= 6) OCR else visionDependency(id, minimumApi)

  fun <T> newEngine(
    context: Context,
    id: String,
    className: String,
    contract: Class<T>,
    constructorTypes: Array<Class<*>> = emptyArray(),
    vararg arguments: Any,
  ): T? {
    val entry = load(context, id, className) ?: return null
    return runCatching { contract.cast(entry.getConstructor(*constructorTypes).newInstance(*arguments)) }
      .getOrNull()
  }

  private val testOverrides = ConcurrentHashMap<String, Boolean>()

  fun isInstalled(context: Context?, id: String): Boolean =
    testOverrides[id] ?: (context != null && PluginManager.isInstalled(context, id))

  @JvmStatic
  fun isOfflineDictationInstalled(context: Context?): Boolean = isInstalled(context, DICTATION)

  @JvmStatic
  fun isOfflineOcrInstalled(context: Context?): Boolean = isInstalled(context, OCR)

  @JvmStatic
  @VisibleForTesting
  fun setInstalledForTest(id: String, installed: Boolean?) {
    if (installed == null) testOverrides.remove(id) else testOverrides[id] = installed
  }

  @JvmStatic
  @VisibleForTesting
  fun clearTestOverrides() = testOverrides.clear()

  fun hasIsolatedSdk(id: String): Boolean = id == GUIDED_PHOTO || id == OFFLINE_TRANSLATION

  @JvmStatic
  @Synchronized
  fun loadOcr(context: Context): OcrRecognizerPlugin? {
    val activeClass = load(context, OCR, OCR_CLASS)
    if (ocrClass != activeClass) {
      ocrClass = activeClass
      ocr = runCatching { activeClass?.getConstructor()?.newInstance() as? OcrRecognizerPlugin }
        .getOrNull()
    }
    return ocr
  }

  fun load(context: Context, id: String, className: String): Class<*>? {
    val manifest = PluginManager.readManifest(context, id) ?: return null
    if (manifest.type != PluginManager.TYPE_FEATURE ||
        (manifest.entryClass != className &&
          !(id == DICTATION && manifest.entryClass == ZIPFORMER_CLASS && className == SODA_CLASS))) {
      return null
    }
    return PluginManager.loadClassOrNull(context, id, className)
  }
}
