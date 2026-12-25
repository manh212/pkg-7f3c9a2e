package com.google.android.accessibility.talkback.appstore

import android.content.Context
import android.content.Intent
import com.google.android.accessibility.talkback.licensing.PluginLicenseVault
import dalvik.system.InMemoryDexClassLoader
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

internal object CasioPackage {
  const val ID = "casio_calculator"
  const val ACTION_CHANGED = "com.google.android.accessibility.talkback.CASIO_PACKAGE_CHANGED"
  private const val ENTRY = "vn.sosang.calculator.CasioPluginApp"
  private const val DEX = "classes.dex"
  private const val MAX_BYTES = 8 * 1024 * 1024
  private val shaPattern = Regex("[a-fA-F0-9]{64}")
  private val secondaryDex = Regex("classes[0-9]+[.]dex")

  data class Revision(val code: Int, val sha256: String)

  private data class Slot(val revision: Revision, val dex: File)

  fun revision(context: Context): Revision? = slot(context)?.revision

  private fun slot(context: Context): Slot? {
    if (PendingPluginUpdates.isAwaiting(context, ID)) return null
    val manifest = PluginManager.readManifest(context, ID) ?: return null
    if (manifest.id != ID || manifest.type != PluginManager.TYPE_APP || manifest.entryClass != ENTRY ||
      manifest.dex != DEX || manifest.minHostApi > PluginManager.HOST_API_VERSION ||
      !manifest.dexSha256.matches(shaPattern)) return null
    val dir = PluginManager.activePluginDir(context, ID) ?: return null
    val entries = dir.list() ?: return null
    if (dir.name != "v${manifest.versionCode}" || entries.any(secondaryDex::matches) ||
      File(dir, "lib").exists()) return null
    val enc = File(dir, PluginLicenseVault.encryptedName(DEX))
    val target = if (enc.isFile) enc else File(dir, DEX)
    return Slot(Revision(manifest.versionCode, manifest.dexSha256.lowercase()), target)
  }

  internal fun verifiedBytes(dex: File, sha256: String): ByteArray? = runCatching {
    val bytes =
      if (dex.name.endsWith(PluginLicenseVault.ENC_SUFFIX)) {
        PluginLicenseVault.decryptDexToMemory(dex).also {
          require(it.size in 1..MAX_BYTES)
        }
      } else {
        val size = dex.length()
        require(size in 1L..MAX_BYTES.toLong())
        ByteArray(size.toInt()).also { buf ->
          DataInputStream(dex.inputStream()).use {
            it.readFully(buf)
            require(it.read() == -1)
          }
        }
      }
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    require(digest.joinToString("") { "%02x".format(it) } == sha256)
    bytes
  }.getOrNull()

  fun load(context: Context, expected: Revision): Class<out PluginAppHost>? {
    if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.allowsPlugin(context, ID, null)) {
      return null
    }
    val current = slot(context) ?: return null
    if (current.revision != expected) return null
    val bytes = verifiedBytes(current.dex, expected.sha256) ?: return null
    if (revision(context) != expected) return null
    return runCatching {
      val loader = InMemoryDexClassLoader(ByteBuffer.wrap(bytes), context.classLoader)
      Class.forName(ENTRY, true, loader).takeIf { it.classLoader === loader }
        ?.asSubclass(PluginAppHost::class.java)
    }.getOrNull()
  }

  fun notifyChanged(context: Context, pluginId: String) {
    if (pluginId != ID) return
    runCatching { context.sendBroadcast(Intent(ACTION_CHANGED).setPackage(context.packageName)) }
  }
}
