package com.google.android.accessibility.talkback.appstore

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.google.android.accessibility.talkback.imagecaption.OcrRecognizerPlugin
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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
  const val ASSISTANT = "meridian_assistant"
  const val DOCUMENT_LABEL = "live_document_label"
  const val LOTTERY = "live_lottery"
  const val PEOPLE = "live_people"
  const val DOORS = "live_doors"
  const val STANDALONE_API = 7
  private const val PACKAGE = "com.google.android.accessibility.talkback.plugins"
  const val ASSISTANT_CLASS = "$PACKAGE.MeridianAssistantPlugin"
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
  private val ocrEngines = mutableMapOf<String, Pair<Class<*>, OcrRecognizerPlugin>>()

  fun usesNoBackupStorage(id: String): Boolean =
    id in packagesInPrivateStorage || id.startsWith("a11y_")

  private val packagesInPrivateStorage = setOf(
    VnspeakIntegration.PLUGIN_ID, MeridianLauncherIntegration.PLUGIN_ID, RecorderIntegration.PLUGIN_ID, PhoneIntegration.PLUGIN_ID, MeridianAssistantIntegration.PLUGIN_ID, LOCAL_LLM, QR_BARCODE, OCR, GUIDED_PHOTO,
    OFFLINE_TRANSLATION, VISION, CURRENCY, OBJECT_FINDER, COLOR, LIGHT,
    DICTATION, DOCUMENT_LABEL, LOTTERY, PEOPLE, DOORS,
  ) + AppEnhancementIntegration.ALL_PLUGIN_IDS

  fun visionDependency(id: String, minimumApi: Int): String? =
    VISION.takeIf { minimumApi == 6 && id in setOf(GUIDED_PHOTO, CURRENCY, OBJECT_FINDER) }

  fun packageDependency(id: String, minimumApi: Int): String? =
    if (id == DOCUMENT_LABEL && minimumApi == 6) OCR else visionDependency(id, minimumApi)

  fun isStandalone(context: Context, id: String): Boolean =
    (PluginManager.readManifest(context, id)?.minHostApi ?: 0) >= STANDALONE_API

  fun bundledAsset(context: Context, id: String, relativePath: String): File? =
    PluginManager.resolveAssetFile(context, id, relativePath)

  @JvmStatic
  fun ocrSource(context: Context, featureId: String): String =
    when (featureId) {
      DOCUMENT_LABEL, QR_BARCODE -> if (isStandalone(context, featureId)) featureId else OCR
      else -> OCR
    }

  private val recognitionEngines = setOf(
    QR_BARCODE, OCR, GUIDED_PHOTO, VISION, CURRENCY, OBJECT_FINDER, COLOR, LIGHT,
    DOCUMENT_LABEL, LOTTERY, PEOPLE, DOORS,
  )

  fun isContractCompatible(implClass: Class<*>, contract: Class<*>): Boolean {
    if (!contract.isAssignableFrom(implClass)) return false
    return contract.methods.all { required ->
      !java.lang.reflect.Modifier.isAbstract(required.modifiers) || runCatching {
        val concrete = implClass.getMethod(required.name, *required.parameterTypes)
        !java.lang.reflect.Modifier.isAbstract(concrete.modifiers) &&
          required.returnType.isAssignableFrom(concrete.returnType)
      }.getOrDefault(false)
    }
  }

  fun <T> newEngine(
    context: Context,
    id: String,
    className: String,
    contract: Class<T>,
    constructorTypes: Array<Class<*>> = emptyArray(),
    vararg arguments: Any,
  ): T? {
    val entry = load(context, id, className) ?: return null
    if (!isContractCompatible(entry, contract)) {
      android.util.Log.w(
        "FeaturePlugins",
        "Plugin $id (${entry.name}) is ABI-incompatible with ${contract.name}; triggering auto-replace",
      )
      KeyboardStore.autoReplaceIncompatiblePlugin(context, id, forceReplace = true)
      return null
    }
    return runCatching { contract.cast(entry.getConstructor(*constructorTypes).newInstance(*arguments)) }
      .onFailure {
        if (it is NoSuchMethodException || it is LinkageError) {
          android.util.Log.w("FeaturePlugins", "Plugin $id failed instantiation due to ABI mismatch", it)
          KeyboardStore.autoReplaceIncompatiblePlugin(context, id, forceReplace = true)
        }
      }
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
  fun isOcrAvailable(context: Context, featureId: String): Boolean =
    isInstalled(context, ocrSource(context, featureId))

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
  @JvmOverloads
  @Synchronized
  fun loadOcr(context: Context, featureId: String = OCR): OcrRecognizerPlugin? {
    if (!MeridianReaderGate.isEnabled(context)) return null
    val id = ocrSource(context, featureId)
    val activeClass = if (id == OCR) load(context, id, OCR_CLASS)
      else PluginManager.loadClassOrNull(context, id, OCR_CLASS)
    val cached = ocrEngines[id]
    if (cached != null && cached.first == activeClass) return cached.second
    ocrEngines.remove(id)
    if (activeClass == null) return null
    if (!isContractCompatible(activeClass, OcrRecognizerPlugin::class.java)) {
      KeyboardStore.autoReplaceIncompatiblePlugin(context, id, forceReplace = true)
      return null
    }
    val engine = try {
      activeClass.getConstructor().newInstance() as? OcrRecognizerPlugin
    } catch (_: LinkageError) {
      KeyboardStore.autoReplaceIncompatiblePlugin(context, id, forceReplace = true)
      null
    } catch (_: NoSuchMethodException) {
      KeyboardStore.autoReplaceIncompatiblePlugin(context, id, forceReplace = true)
      null
    } catch (_: Throwable) {
      null
    }
    if (engine != null) {
      ocrEngines[id] = activeClass to engine
    }
    return engine
  }

  internal fun acceptsEngine(id: String, entryClass: String?, requestedClass: String): Boolean =
    entryClass == requestedClass ||
      id == DICTATION && entryClass == ZIPFORMER_CLASS && requestedClass == SODA_CLASS ||
      id == ASSISTANT && entryClass == ASSISTANT_CLASS && requestedClass in setOf(ZIPFORMER_CLASS, "com.google.android.accessibility.talkback.plugins.runtime.AssistantRuntime")

  fun load(context: Context, id: String, className: String): Class<*>? {
    if (id in recognitionEngines && !MeridianReaderGate.isEnabled(context)) return null
    val manifest = PluginManager.readManifest(context, id) ?: return null
    if (manifest.type != PluginManager.TYPE_FEATURE || !acceptsEngine(id, manifest.entryClass, className)) {
      return null
    }
    return PluginManager.loadClassOrNull(context, id, className)
  }
}
