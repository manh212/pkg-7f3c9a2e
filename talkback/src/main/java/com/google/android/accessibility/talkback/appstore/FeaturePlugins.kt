package com.google.android.accessibility.talkback.appstore

import android.content.Context
import com.google.android.accessibility.talkback.imagecaption.OcrRecognizerPlugin

internal object FeaturePlugins {
  const val LOCAL_LLM = "local_llm"
  const val QR_BARCODE = "live_qr_barcode"
  const val OCR = "offline_ocr"
  private const val PACKAGE = "com.google.android.accessibility.talkback.plugins"
  const val LOCAL_LLM_CLASS = "$PACKAGE.LocalLlmPluginEngine"
  const val QR_BARCODE_CLASS = "$PACKAGE.QrBarcodePluginEngine"
  private const val OCR_CLASS = "$PACKAGE.TesseractPluginEngine"
  private var ocrClass: Class<*>? = null
  private var ocr: OcrRecognizerPlugin? = null

  fun usesNoBackupStorage(id: String): Boolean =
    id == VnspeakIntegration.PLUGIN_ID || id == LOCAL_LLM || id == QR_BARCODE || id == OCR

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
    if (manifest.type != PluginManager.TYPE_FEATURE || manifest.entryClass != className) return null
    return PluginManager.loadClassOrNull(context, id, className)
  }
}
