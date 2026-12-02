package com.google.android.accessibility.talkback.appstore

import android.content.Context

internal object FeaturePlugins {
  const val LOCAL_LLM = "local_llm"
  const val QR_BARCODE = "live_qr_barcode"
  private const val PACKAGE = "com.google.android.accessibility.talkback.plugins"
  const val LOCAL_LLM_CLASS = "$PACKAGE.LocalLlmPluginEngine"
  const val QR_BARCODE_CLASS = "$PACKAGE.QrBarcodePluginEngine"

  fun usesNoBackupStorage(id: String): Boolean =
    id == VnspeakIntegration.PLUGIN_ID || id == LOCAL_LLM || id == QR_BARCODE

  fun load(context: Context, id: String, className: String): Class<*>? {
    val manifest = PluginManager.readManifest(context, id) ?: return null
    if (manifest.type != PluginManager.TYPE_FEATURE || manifest.entryClass != className) return null
    return PluginManager.loadClassOrNull(context, id, className)
  }
}
