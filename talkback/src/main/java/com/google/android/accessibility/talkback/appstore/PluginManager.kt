/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.appstore

import com.google.android.accessibility.talkback.taskassistant.AssistantRadioPlayback
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.annotation.Keep
import android.os.Build
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.talkback.licensing.PluginLicenseVault
import com.google.android.libraries.accessibility.utils.log.LogUtils
import dalvik.system.DexClassLoader
import dalvik.system.InMemoryDexClassLoader
import java.nio.ByteBuffer
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream
import org.json.JSONObject

/**
 * Manages independently downloadable Meridian plugin packages (`.mpk`).
 *
 * Each `.mpk` is a ZIP archive containing:
 * - `manifest.json` (schema 1): `id`, `versionCode`, `versionName`, `minHostApi`, `dex`,
 *   `dexSha256`, and optional `files` map of relative paths to SHA-256 checksums.
 * - `classes.dex` (compiled Dalvik bytecode)
 * - Optional `assets/...` and `lib/<abi>/...` files.
 *
 * Packages are installed into versioned directories (`filesDir/meridian-plugins/<id>/v<code/>`)
 * with A/B slot state (`active` + `previous`), marked read-only before loading (Android 14+
 * Safer Dynamic Code Loading compliance), and automatically rolled back to `previous` if a newly
 * installed version fails to load.
 */
@Keep
object PluginManager {
  const val HOST_API_VERSION = 24
  const val TYPE_KEYBOARD = "keyboard"
  const val TYPE_APP = "app"
  const val TYPE_FEATURE = "feature"
  const val TYPE_WEBAPP = "webapp"
  const val TYPE_SCRIPT = "script"

  private const val TAG = "PluginManager"
  private const val ROOT_DIR = "meridian-plugins"
  private const val STATE_FILE = "state.json"
  private const val MANIFEST_FILE = "manifest.json"
  private const val MAX_MANIFEST_BYTES = 64 * 1024
  private const val MAX_BOOT_FAILURES = 2

  private val sha256Pattern = Regex("[a-f0-9]{64}")
  private val pluginIdPattern = Regex("[a-z0-9_\\-]{2,64}")

  @Volatile private var appContext: Context? = null
  private data class LoadedPlugin(
    val version: Int,
    val visionVersion: Int,
    val loader: ClassLoader,
  )
  private val loaders = ConcurrentHashMap<String, LoadedPlugin>()
  private val lock = Any()
  private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
  private val loadExecutor =
    Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, "meridian-plugin-load").apply { isDaemon = true }
    }

  private val prefixToPluginId =
    mapOf(
      "com.Braille." to "braille_keyboard",
      "vn.ghiam.cuocgoi." to "meridian_recorder",
      "com.khiemthi.dienthoai." to "meridian_phone",
      "com.google.android.accessibility.talkback.vietnameseime." to "vietnamese_keyboard",
      "com.google.android.accessibility.talkback.menurules.VietnameseTextActionsMenu" to
        "vietnamese_keyboard",
    )

  data class CommandSpec(
    val id: String,
    val title: String,
    val actionClass: String,
    val voicePhrases: List<String> = emptyList(),
  )

  data class Manifest(
    val id: String,
    val versionCode: Int,
    val versionName: String,
    val minHostApi: Int,
    val dex: String,
    val dexSha256: String,
    val files: Map<String, String>,
    val type: String = TYPE_KEYBOARD,
    val name: String? = null,
    val entryClass: String? = null,
    val entryAsset: String? = null,
    val commands: List<CommandSpec> = emptyList(),
    val packagePrefixes: List<String> = emptyList(),
    val menuProviderClass: String? = null,
    val diagnosticsClass: String? = null,
  ) {
    var showOnHome: Boolean = false
      internal set
    var showInTools: Boolean = false
      internal set
  }

  private data class SlotState(
    val active: Int,
    val previous: Int,
    val bootFailures: Int,
  )

  @JvmStatic
  fun init(context: Context) {
    val app = context.applicationContext ?: context
    if (appContext == null) {
      appContext = app
    }
    if (app is Application) {
      MeridianReaderGate.installPluginActivityGuard(app)
    }
  }

  @JvmStatic
  fun installedPluginIds(context: Context): List<String> {
    init(context)
    val result = mutableListOf<String>()
    val dirs = listOf(File(context.filesDir, ROOT_DIR), File(context.noBackupFilesDir, ROOT_DIR))
    for (root in dirs) {
      root.listFiles()?.forEach { child ->
        if (child.isDirectory && isInstalled(context, child.name) && child.name !in result) {
          result.add(child.name)
        }
      }
    }
    return result
  }

  @JvmStatic
  fun launcherApps(context: Context): Map<String, String> = StoreApps.installed(context, true)

  @JvmStatic
  fun launcherIntent(context: Context, pluginId: String): android.content.Intent =
    PluginAppActivity.createIntent(context, pluginId)

  @JvmStatic
  fun pluginIdForClass(className: String): String? {
    for ((prefix, id) in prefixToPluginId) {
      if (className.startsWith(prefix)) return id
    }
    val ctx = appContext ?: return null
    for (id in installedPluginIds(ctx)) {
      val manifest = readManifest(ctx, id) ?: continue
      if (manifest.packagePrefixes.any { it.isNotEmpty() && className.startsWith(it) }) {
        return id
      }
      val entry = manifest.entryClass
      if (entry != null && entry.contains('.')) {
        val pkgPrefix = entry.substringBeforeLast('.') + "."
        if (className.startsWith(pkgPrefix)) return id
      }
    }
    return null
  }

  @JvmStatic
  fun isInstalled(context: Context, pluginId: String): Boolean {
    init(context)
    val manifest = readManifest(context, pluginId) ?: return false
    val dir = activePluginDir(context, pluginId) ?: return false
    return if (manifest.dex.isNotEmpty()) {
      File(dir, manifest.dex).isFile ||
        File(dir, PluginLicenseVault.encryptedName(manifest.dex)).isFile
    } else true
  }

  @JvmStatic
  fun installedVersion(context: Context, pluginId: String): Int {
    init(context)
    return readManifest(context, pluginId)?.versionCode ?: 0
  }

  @JvmStatic
  fun activePluginDir(context: Context, pluginId: String): File? {
    init(context)
    return resolveActivePluginDir(pluginDir(context, pluginId))
      ?: resolveActivePluginDir(alternatePluginDir(context, pluginId))
  }

  @JvmStatic
  fun readManifest(context: Context, pluginId: String): Manifest? {
    init(context)
    val dir = activePluginDir(context, pluginId) ?: return null
    val file = File(dir, MANIFEST_FILE)
    if (!file.isFile || file.length() > MAX_MANIFEST_BYTES) return null
    return runCatching { parseManifest(file.readText(Charsets.UTF_8)) }.getOrNull()
  }

  @JvmStatic
  fun listInstalledPlugins(context: Context): List<Manifest> {
    init(context)
    return listOf(context.filesDir, context.noBackupFilesDir)
      .flatMap { File(it, ROOT_DIR).listFiles().orEmpty().asList() }
      .filter(File::isDirectory)
      .map(File::getName)
      .distinct()
      .mapNotNull { readManifest(context, it) }
  }

  /**
   * Installs or updates a `.mpk` package into a new versioned slot.
   *
   * Existing plugins and the host app stay untouched; if an active version already exists, it is
   * preserved as `previous` for automatic rollback.
   */
  @JvmStatic
  @Throws(IOException::class)
  fun install(
    context: Context,
    expectedPluginId: String,
    mpkFile: File,
    expectedSha256: String? = null,
  ): Manifest {
    init(context)
    require(expectedPluginId.matches(pluginIdPattern)) { "Invalid plugin id: $expectedPluginId" }
    fun checkInstallLicense() {
      if (PluginLicenseVault.isProtectedPlugin(expectedPluginId) &&
        !isProtectedRuntimeAllowed(context, expectedPluginId)) {
        throw IOException("Cần bản quyền còn hạn để cài tiện ích.")
      }
    }
    checkInstallLicense()
    if (expectedSha256 != null) {
      val actual = sha256(mpkFile)
      if (!actual.equals(expectedSha256, ignoreCase = true)) {
        throw IOException("Package checksum mismatch for $expectedPluginId")
      }
    }

    val root = pluginDir(context, expectedPluginId)
    root.mkdirs()
    val staging = File(root, "staging-${UUID.randomUUID()}")
    staging.mkdirs()
    try {
      extractZipSafely(
        mpkFile,
        staging,
        if (expectedPluginId == VnspeakIntegration.PLUGIN_ID) 320L * 1024 * 1024 else 512L * 1024 * 1024,
      )
      val manifestFile = File(staging, MANIFEST_FILE)
      if (!manifestFile.isFile || manifestFile.length() > MAX_MANIFEST_BYTES) {
        throw IOException("Missing or oversized manifest.json in $expectedPluginId")
      }
      val manifest = parseManifest(manifestFile.readText(Charsets.UTF_8))
      if (manifest.id != expectedPluginId) {
        throw IOException("Package id mismatch: expected $expectedPluginId, got ${manifest.id}")
      }
      if (manifest.minHostApi > HOST_API_VERSION) {
        throw IOException(
          "Package ${manifest.id} requires host API ${manifest.minHostApi} (host is $HOST_API_VERSION)"
        )
      }
      if (expectedPluginId == VnspeakIntegration.PLUGIN_ID &&
        (manifest.type != TYPE_APP || manifest.minHostApi < 2 ||
          manifest.entryClass != VnspeakIntegration.ENTRY_CLASS ||
          manifest.dex != "classes.dex" || !manifest.files.keys.containsAll(VnspeakIntegration.voiceFiles))
      ) {
        throw IOException("Invalid vnSpeak engine package")
      }
      if (expectedPluginId == MeridianLauncherIntegration.PLUGIN_ID &&
        !MeridianLauncherIntegration.isLauncher(manifest)) {
        throw IOException("Invalid Meridian Launcher package")
      }
      if (expectedPluginId == MeridianSmsIntegration.PLUGIN_ID &&
        !MeridianSmsIntegration.isSms(manifest)) {
        throw IOException("Invalid Meridian SMS package")
      }
      if (manifest.dex.isNotEmpty()) {
        val dexFile = resolveSafe(staging, manifest.dex)
        if (!dexFile.isFile || !sha256(dexFile).equals(manifest.dexSha256, ignoreCase = true)) {
          throw IOException("DEX checksum mismatch for ${manifest.id}")
        }
      }
      for ((relPath, expectedHash) in manifest.files) {
        val target = resolveSafe(staging, relPath)
        if (!target.isFile || !sha256(target).equals(expectedHash, ignoreCase = true)) {
          throw IOException("Asset checksum mismatch for ${manifest.id}:$relPath")
        }
      }
      if (FeaturePlugins.hasIsolatedSdk(expectedPluginId)) {
        if (manifest.minHostApi < 5 || !manifest.files.containsKey("feature-resources.apk") ||
            staging.listFiles().orEmpty().any {
              it.name.matches(secondaryDexPattern) && !manifest.files.containsKey(it.name)
            }) {
          throw IOException("Invalid isolated SDK package for $expectedPluginId")
        }
      }
      // Android 14+ Safer Dynamic Code Loading requires DEX files to be read-only before loading.
      if (PluginLicenseVault.isProtectedPlugin(expectedPluginId)) {
        PluginLicenseVault.sealForInstall(staging, expectedPluginId)
      }
      markReadOnlyRecursive(staging)

      synchronized(lock) {
        checkInstallLicense()
        val targetDir = versionDir(context, expectedPluginId, manifest.versionCode)
        val oldState = readState(root)
        val previous =
          if (oldState != null && oldState.active > 0 && oldState.active != manifest.versionCode) {
            oldState.active
          } else {
            oldState?.previous ?: 0
          }
        val backup = File(root, "backup-" + UUID.randomUUID())
        val replaced = targetDir.exists()
        if (replaced && !targetDir.renameTo(backup)) throw IOException("Không thể giữ bản tiện ích cũ.")
        try {
          if (!staging.renameTo(targetDir)) throw IOException("Không thể cài tiện ích.")
          writeState(root, SlotState(active = manifest.versionCode, previous = previous, bootFailures = 0))
        } catch (e: Exception) {
          if (targetDir.exists()) {
            makeWritableRecursive(targetDir)
            targetDir.deleteRecursively()
          }
          if (replaced && !backup.renameTo(targetDir)) throw IOException("Không thể khôi phục tiện ích.", e)
          throw e
        }
        if (replaced) {
          makeWritableRecursive(backup)
          backup.deleteRecursively()
        }
        loaders.remove(expectedPluginId)
        if (expectedPluginId == "meridian_lyrics") PluginHostBridge.closeLyricsPanel()
        pruneOldVersions(root, keep = setOf(manifest.versionCode, previous))
        val legacyRoot = alternatePluginDir(context, expectedPluginId)
        if (legacyRoot.exists() && legacyRoot != root) {
          makeWritableRecursive(legacyRoot)
          legacyRoot.deleteRecursively()
        }
      }
      CasioPackage.notifyChanged(context, expectedPluginId)
      return manifest
    } catch (e: Exception) {
      makeWritableRecursive(staging)
      staging.deleteRecursively()
      throw if (e is IOException) e else IOException(e.message, e)
    }
  }

  @JvmStatic
  fun remove(context: Context, pluginId: String) {
    init(context)
    synchronized(lock) {
      loaders.remove(pluginId)
      if (pluginId == "meridian_lyrics") PluginHostBridge.closeLyricsPanel()
      PluginBootReceiver.unregister(context, pluginId)
      for (root in listOf(pluginDir(context, pluginId), alternatePluginDir(context, pluginId))) {
        if (root.exists()) {
          makeWritableRecursive(root)
          root.deleteRecursively()
        }
      }
    }
    CasioPackage.notifyChanged(context, pluginId)
  }

  @JvmStatic
  fun evictProtectedLoaders() {
    synchronized(lock) {
      val iter = loaders.keys.iterator()
      while (iter.hasNext()) {
        if (PluginLicenseVault.isProtectedPlugin(iter.next())) {
          iter.remove()
        }
      }
    }
  }

  private fun isProtectedRuntimeAllowed(context: Context, pluginId: String): Boolean =
    DeviceLicenseManager.allowsPlugin(context, pluginId, null) &&
      com.google.android.accessibility.talkback.licensing.AccountSession.hasValidLicense(context) &&
      (!com.google.android.accessibility.luamemory.LuaMemory.isAvailable ||
        com.google.android.accessibility.luamemory.LuaMemory.deriveRuntimeMask(0x3D6A8F1E94C27B55L) == 0x53CA3D4FAC2ADB6DL)

  @JvmStatic
  fun evictDisallowedLoaders(context: Context) {
    synchronized(lock) {
      val iter = loaders.keys.iterator()
      while (iter.hasNext()) {
        val id = iter.next()
        if (PluginLicenseVault.isProtectedPlugin(id) && !isProtectedRuntimeAllowed(context, id)) {
          iter.remove()
        }
      }
    }
  }

  @JvmStatic
  fun classLoaderFor(context: Context, pluginId: String): ClassLoader? {
    init(context)
    if (PendingPluginUpdates.isAwaiting(context, pluginId)) return null
    if (PluginLicenseVault.isProtectedPlugin(pluginId) && !isProtectedRuntimeAllowed(context, pluginId)) {
      synchronized(lock) { loaders.remove(pluginId) }
      return null
    }
    synchronized(lock) {
      val root = existingPluginRoot(context, pluginId)
      var state = readState(root) ?: return null
      if (state.active <= 0) return null
      fun visionVersion(): Int =
        FeaturePlugins.visionDependency(pluginId, readManifest(context, pluginId)?.minHostApi ?: 1)
          ?.let { installedVersion(context, it) } ?: 0
      val currentVisionVersion = visionVersion()
      loaders[pluginId]?.takeIf { it.version == state.active && it.visionVersion == currentVisionVersion }
        ?.let { return it.loader }
      val loader = createLoaderLocked(context, root, pluginId, state.active)
      if (loader != null) {
        loaders[pluginId] = LoadedPlugin(state.active, currentVisionVersion, loader)
        return loader
      }
      // Automatic A/B rollback if active slot failed to load.
      if (state.previous > 0 && state.previous != state.active) {
        LogUtils.w(TAG, "Rolling back plugin %s from v%d to v%d", pluginId, state.active, state.previous)
        state = SlotState(active = state.previous, previous = 0, bootFailures = 0)
        writeState(root, state)
        CasioPackage.notifyChanged(context, pluginId)
        val fallback = createLoaderLocked(context, root, pluginId, state.active)
        if (fallback != null) {
          loaders[pluginId] = LoadedPlugin(state.active, visionVersion(), fallback)
          return fallback
        }
      }
      return null
    }
  }

  @JvmStatic
  fun applicationContext(): Context? = appContext

  @JvmStatic
  fun loadClassOrNull(className: String): Class<*>? {
    val context = appContext ?: return null
    val pluginId = pluginIdForClass(className) ?: return null
    return loadClassOrNull(context, pluginId, className)
  }

  @JvmStatic
  fun isLoaderCached(pluginId: String): Boolean = loaders.containsKey(pluginId)

  @JvmStatic
  fun loadClassAsync(
    context: Context,
    pluginId: String,
    className: String,
    callback: java.util.function.Consumer<Class<*>?>,
  ) {
    val app = context.applicationContext ?: context
    loadExecutor.execute {
      val loaded = loadClassOrNull(app, pluginId, className)
      mainHandler.post { callback.accept(loaded) }
    }
  }

  @JvmStatic
  fun loadClassOrNull(context: Context, pluginId: String, className: String): Class<*>? {
    init(context)
    val loader = classLoaderFor(context, pluginId) ?: return null
    return try {
      Class.forName(className, true, loader)
    } catch (t: Throwable) {
      LogUtils.e(TAG, t, "Failed to load class %s from plugin %s", className, pluginId)
      if (recordFailureAndRollback(context, pluginId)) {
        val retryLoader = classLoaderFor(context, pluginId) ?: return null
        return runCatching { Class.forName(className, true, retryLoader) }.getOrNull()
      }
      null
    }
  }

  /**
   * Opens a plugin-bundled asset from the active `.mpk` directory, falling back to the host APK's
   * `AssetManager` (useful in unit tests).
   */
  @JvmStatic
  @Throws(IOException::class)
  fun openAsset(context: Context, pluginId: String, relativeAssetPath: String): InputStream {
    init(context)
    if (PluginLicenseVault.isProtectedPlugin(pluginId) && !isProtectedRuntimeAllowed(context, pluginId)) {
      throw IOException("Tiện ích chưa được cấp quyền sử dụng.")
    }
    val activeDir = activePluginDir(context, pluginId)
    if (activeDir != null) {
      val dir = File(activeDir, "assets")
      val candidate = resolveSafe(dir, relativeAssetPath)
      val encrypted = File(candidate.parentFile, candidate.name + PluginLicenseVault.ENC_SUFFIX)
      if (encrypted.isFile) {
        return try {
          java.io.ByteArrayInputStream(PluginLicenseVault.decryptBytesToMemory(encrypted))
        } catch (e: Exception) {
          throw IOException("Không thể giải mã tài nguyên tiện ích.", e)
        }
      }
      if (candidate.isFile) {
        return FileInputStream(candidate)
      }
    }
    return context.assets.open(relativeAssetPath)
  }

  fun hasModelAsset(context: Context, pluginId: String, relativeAssetPath: String, size: Long): Boolean {
    val dir = activePluginDir(context, pluginId) ?: return false
    if (PluginLicenseVault.isProtectedPlugin(pluginId) && !isProtectedRuntimeAllowed(context, pluginId)) return false
    return runCatching {
      val candidate = resolveSafe(File(dir, "assets"), relativeAssetPath)
      val encrypted = File(candidate.parentFile, candidate.name + PluginLicenseVault.ENC_SUFFIX)
      (candidate.isFile && candidate.length() == size) ||
        (encrypted.isFile && encrypted.length() == size + 32L)
    }.getOrDefault(false)
  }

  @JvmStatic
  fun resolveAssetFile(context: Context, pluginId: String, relativeAssetPath: String): File? {
    init(context)
    if (PluginLicenseVault.isProtectedPlugin(pluginId) && !isProtectedRuntimeAllowed(context, pluginId)) {
      return null
    }
    val dir = activePluginDir(context, pluginId) ?: return null
    val assetsRoot = File(dir, "assets")
    return try {
      val candidate = resolveSafe(assetsRoot, relativeAssetPath)
      if (candidate.isFile || candidate.isDirectory) return candidate
      val encrypted = File(candidate.parentFile, candidate.name + PluginLicenseVault.ENC_SUFFIX)
      if (encrypted.isFile) {
        PluginLicenseVault.materializeDecryptedAsset(context, pluginId, relativeAssetPath, encrypted)
      } else {
        null
      }
    } catch (_: Exception) {
      null
    }
  }

  private fun recordFailureAndRollback(context: Context, pluginId: String): Boolean {
    synchronized(lock) {
      val root = existingPluginRoot(context, pluginId)
      val state = readState(root) ?: return false
      val failures = state.bootFailures + 1
      if (failures >= MAX_BOOT_FAILURES && state.previous > 0 && state.previous != state.active) {
        LogUtils.w(TAG, "Auto-rolling back plugin %s from v%d to v%d after %d failures",
          pluginId, state.active, state.previous, failures)
        loaders.remove(pluginId)
        writeState(root, SlotState(active = state.previous, previous = 0, bootFailures = 0))
        CasioPackage.notifyChanged(context, pluginId)
        return true
      }
      writeState(root, state.copy(bootFailures = failures))
      return false
    }
  }

  private fun createLoaderLocked(
    context: Context,
    root: File,
    pluginId: String,
    versionCode: Int,
  ): ClassLoader? {
    val dir = File(root, "v$versionCode")
    return createLoader(context, pluginId, dir)
  }

  internal fun createLoader(context: Context, pluginId: String, dir: File): ClassLoader? {
    val isProtected = PluginLicenseVault.isProtectedPlugin(pluginId)
    if (isProtected && !isProtectedRuntimeAllowed(context, pluginId)) {
      return null
    }
    val primaryEnc = File(dir, PluginLicenseVault.encryptedName("classes.dex"))
    val primaryDex = File(dir, "classes.dex")
    if (!primaryEnc.isFile && !primaryDex.isFile) return null
    val abis =
      if (android.os.Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS
      else Build.SUPPORTED_32_BIT_ABIS
    val libPath = abis.map { File(dir, "lib/$it") }.firstOrNull { it.isDirectory }?.absolutePath
    val manifest = runCatching { parseManifest(File(dir, MANIFEST_FILE).readText()) }.getOrNull()
    val dependency = FeaturePlugins.visionDependency(pluginId, manifest?.minHostApi ?: 1)
    val parent =
      if (dependency == null) context.classLoader
      else classLoaderFor(context, dependency) ?: return null
    val childFirst = childFirstPackages(pluginId)
    if (primaryEnc.isFile) {
      val encFiles =
        listOf(primaryEnc) + dir.listFiles().orEmpty().filter {
          it.isFile && it.name.matches(secondaryEncryptedDexPattern)
        }.sortedBy {
          it.name.removePrefix("classes").removeSuffix(".dex" + PluginLicenseVault.ENC_SUFFIX).toInt()
        }
      return try {
        val buffers = encFiles.map { ByteBuffer.wrap(PluginLicenseVault.decryptDexToMemory(it)) }.toTypedArray()
        createInMemoryLoader(buffers, libPath, parent, childFirst, pluginId == FeaturePlugins.DICTATION)
      } catch (t: Throwable) {
        LogUtils.e(TAG, t, "InMemoryDexClassLoader creation failed for %s in %s", pluginId, dir.name)
        null
      }
    }
    if (isProtected) {
      PluginLicenseVault.ensureAllSealedAsync(context)
    }
    val dexFiles =
      listOf(primaryDex) + dir.listFiles().orEmpty().filter {
        it.isFile && it.name.matches(secondaryDexPattern)
      }.sortedBy { it.name.removePrefix("classes").removeSuffix(".dex").toInt() }
    if (dexFiles.any { it.canWrite() && !it.setReadOnly() }) return null
    val expectedDexSha = manifest?.dexSha256
    if (!expectedDexSha.isNullOrEmpty() && !sha256(primaryDex).equals(expectedDexSha, ignoreCase = true)) {
      return null
    }
    val dexPath = dexFiles.joinToString(File.pathSeparator) { it.absolutePath }
    return try {
      if (childFirst.isNotEmpty()) IsolatedSdkLoader(dexPath, libPath, parent, childFirst)
      else if (pluginId == FeaturePlugins.DICTATION) SpeechSdkLoader(dexPath, libPath, parent)
      else DexClassLoader(dexPath, null, libPath, parent)
    } catch (t: Throwable) {
      LogUtils.e(TAG, t, "DexClassLoader creation failed for %s in %s", pluginId, dir.name)
      null
    }
  }

  private fun createInMemoryLoader(
    buffers: Array<ByteBuffer>,
    libPath: String?,
    parent: ClassLoader,
    childFirst: List<String>,
    isDictation: Boolean,
  ): ClassLoader {
    val activeChildFirst =
      if (childFirst.isNotEmpty()) childFirst
      else if (isDictation) listOf("com.google.android.libraries.assistant.soda.")
      else emptyList()
    val effectiveParent =
      if (activeChildFirst.isNotEmpty()) ChildFirstFilterParent(parent, activeChildFirst)
      else parent
    val inMemory =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        InMemoryDexClassLoader(buffers, libPath, effectiveParent)
      } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        InMemoryDexClassLoader(buffers, effectiveParent)
      } else {
        InMemoryDexClassLoader(buffers[0], effectiveParent)
      }
    return if (activeChildFirst.isNotEmpty()) {
      ChildFirstFallbackLoader(inMemory, parent, activeChildFirst)
    } else {
      inMemory
    }
  }

  private val secondaryDexPattern = Regex("classes(?:[2-9]|[1-9][0-9]+)\\.dex")
  private val secondaryEncryptedDexPattern = Regex("classes(?:[2-9]|[1-9][0-9]+)\\.dex\\.menc")

  internal fun featureContext(context: Context, pluginId: String): Context? {
    val base = context.applicationContext
    if (!FeaturePlugins.hasIsolatedSdk(pluginId)) return base
    val loader = classLoaderFor(base, pluginId) ?: return null
    val directory = activePluginDir(base, pluginId) ?: return null
    val archive = File(directory, "feature-resources.apk")
    val manager = base.packageManager
    val info = manager.getPackageArchiveInfo(archive.path, 0)?.applicationInfo ?: return null
    info.sourceDir = archive.path
    info.publicSourceDir = archive.path
    val featureResources = try {
      manager.getResourcesForApplication(info)
    } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
      LogUtils.w(TAG, "Could not load resources for %s", pluginId)
      return null
    }
    return object : ContextWrapper(base) {
      override fun getApplicationContext(): Context = this
      override fun getClassLoader(): ClassLoader = loader
      override fun getResources(): Resources = featureResources
      override fun getAssets() = featureResources.assets
      override fun getPackageResourcePath(): String = archive.path
    }
  }

  private fun childFirstPackages(pluginId: String): List<String> =
    buildList {
      if (FeaturePlugins.hasIsolatedSdk(pluginId)) {
        addAll(
          listOf(
            "com.google.mlkit.",
            "com.google.android.gms.",
            "com.google.firebase.",
            "com.google.android.datatransport.",
            "androidx.activity.",
            "androidx.collection.",
            "androidx.core.graphics.drawable.",
          )
        )
      }
      if (pluginId == FeaturePlugins.GUIDED_PHOTO || pluginId == FeaturePlugins.OBJECT_FINDER) {
        add("com.google.protobuf.")
      }
      if (pluginId == FeaturePlugins.LOCAL_LLM) {
        add("kotlinx.coroutines.")
      }
      if (pluginId == "meridian_radio") {
        add("androidx.media3.")
      }
    }

  private class IsolatedSdkLoader(
    dexPath: String,
    libPath: String?,
    parent: ClassLoader,
    private val childFirst: List<String>,
  ) : DexClassLoader(dexPath, null, libPath, parent) {
    @Synchronized
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
      if (childFirst.any { name.startsWith(it) }) {
        findLoadedClass(name)?.let { return it }
        try {
          return findClass(name).also { if (resolve) resolveClass(it) }
        } catch (_: ClassNotFoundException) {
        }
      }
      return super.loadClass(name, resolve)
    }
  }

  private class SpeechSdkLoader(dexPath: String, libPath: String?, parent: ClassLoader) :
    DexClassLoader(dexPath, null, libPath, parent) {
    @Synchronized
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
      if (name.startsWith("com.google.android.libraries.assistant.soda.")) {
        findLoadedClass(name)?.let { return it }
        return findClass(name).also { if (resolve) resolveClass(it) }
      }
      return super.loadClass(name, resolve)
    }
  }

  private class ChildFirstFilterParent(
    parent: ClassLoader,
    private val childFirst: List<String>,
  ) : ClassLoader(parent) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
      if (childFirst.any { name.startsWith(it) }) {
        throw ClassNotFoundException(name)
      }
      return super.loadClass(name, resolve)
    }
  }

  private class ChildFirstFallbackLoader(
    private val primary: ClassLoader,
    private val fallback: ClassLoader,
    private val childFirst: List<String>,
  ) : ClassLoader(primary) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
      return try {
        primary.loadClass(name)
      } catch (e: ClassNotFoundException) {
        if (childFirst.any { name.startsWith(it) }) {
          fallback.loadClass(name)
        } else {
          throw e
        }
      }
    }
  }

  internal fun parseManifest(json: String): Manifest {
    val obj = JSONObject(json)
    require(obj.getInt("schema") == 1) { "Unsupported manifest schema" }
    val id = obj.getString("id")
    require(id.matches(pluginIdPattern)) { "Invalid plugin id: $id" }
    val versionCode = obj.getInt("versionCode")
    val versionName = obj.optString("versionName", versionCode.toString())
    val minHostApi = obj.optInt("minHostApi", 1)
    val type = obj.optString("type", TYPE_KEYBOARD).trim().ifEmpty { TYPE_KEYBOARD }
    require(type in setOf(TYPE_KEYBOARD, TYPE_APP, TYPE_WEBAPP, TYPE_SCRIPT, TYPE_FEATURE)) {
      "Unsupported plugin type for $id: $type"
    }
    val name = obj.optString("name", "").trim().ifEmpty { null }
    val entryClass = obj.optString("entryClass", "").trim().ifEmpty { null }
    val entryAsset = obj.optString("entryAsset", "").trim().ifEmpty { null }
    if (type == TYPE_FEATURE) {
      require(minHostApi >= 3 && entryClass != null) { "Invalid feature metadata for $id" }
    }
    val requiresDex = type in setOf(TYPE_KEYBOARD, TYPE_APP, TYPE_FEATURE)
    val dex = obj.optString("dex", if (requiresDex) "classes.dex" else "").trim()
    val dexSha256 = obj.optString("dexSha256", "").trim()
    require(versionCode > 0 && minHostApi >= 1) {
      "Invalid manifest fields for $id"
    }
    if (requiresDex || dex.isNotEmpty()) {
      require(dex.isNotEmpty() && dexSha256.matches(sha256Pattern)) {
        "Invalid dex manifest fields for $id"
      }
    }
    val files = mutableMapOf<String, String>()
    val filesObj = obj.optJSONObject("files")
    if (filesObj != null) {
      val keys = filesObj.keys()
      while (keys.hasNext()) {
        val key = keys.next()
        val hash = filesObj.getString(key)
        require(hash.matches(sha256Pattern)) { "Invalid file checksum for $key" }
        files[key] = hash
      }
    }
    val commands = mutableListOf<CommandSpec>()
    val cmdsArr = obj.optJSONArray("commands")
    if (cmdsArr != null) {
      for (i in 0 until cmdsArr.length()) {
        val item = cmdsArr.optJSONObject(i) ?: continue
        val cmdId = item.optString("id", "").trim()
        val cmdTitle = item.optString("title", "").trim()
        val actionClass = item.optString("actionClass", "").trim()
        val phrases = mutableListOf<String>()
        val pArr = item.optJSONArray("voicePhrases")
        if (pArr != null) {
          for (j in 0 until pArr.length()) {
            val ph = pArr.optString(j, "").trim()
            if (ph.isNotEmpty()) phrases.add(ph)
          }
        }
        if (cmdId.isNotEmpty() && cmdTitle.isNotEmpty() && actionClass.isNotEmpty()) {
          commands.add(CommandSpec(cmdId, cmdTitle, actionClass, phrases))
        }
      }
    }
    return Manifest(
      id = id,
      versionCode = versionCode,
      versionName = versionName,
      minHostApi = minHostApi,
      dex = dex,
      dexSha256 = dexSha256,
      files = files,
      type = type,
      name = name,
      entryClass = entryClass,
      entryAsset = entryAsset,
      commands = commands,
      packagePrefixes =
        obj.optJSONArray("packagePrefixes")?.let { arr ->
          (0 until arr.length()).mapNotNull { idx -> arr.optString(idx, "").trim().ifEmpty { null } }
        } ?: emptyList(),
      menuProviderClass = obj.optString("menuProviderClass", "").trim().ifEmpty { null },
      diagnosticsClass = obj.optString("diagnosticsClass", "").trim().ifEmpty { null },
    ).apply {
      val isRealApp = StoreApps.isStoreApp(id) && id != MeridianLauncherIntegration.PLUGIN_ID
      val standalone = (type == TYPE_APP && entryClass != null || type == TYPE_WEBAPP) &&
        !StoreApps.isUtility(id) &&
        id != MeridianLauncherIntegration.PLUGIN_ID && id != VnspeakIntegration.PLUGIN_ID
      val legacy = id in StoreApps.toolKeys || isRealApp
      showOnHome = standalone && (isRealApp || (obj.opt("showOnHome") ?: legacy) == true)
      showInTools = standalone && (isRealApp || (obj.opt("showInTools") ?: legacy) == true)
    }
  }


  private val dynamicMenuBindings = ConcurrentHashMap<Int, Pair<String, String>>()

  @JvmStatic
  fun executePluginCommand(context: Context, pluginId: String, commandId: String): Boolean {
    if (!MeridianReaderGate.canStart(context, pluginId)) return false
    val manifest = readManifest(context, pluginId) ?: return false
    val spec = manifest.commands.firstOrNull { it.id == commandId } ?: return false
    val cls = loadClassOrNull(context, pluginId, spec.actionClass) ?: return false
    return runCatching {
      val host = cls.getDeclaredConstructor().newInstance() as? PluginCommandHost ?: return false
      val msg = host.execute(context, null, null)
      if (!msg.isNullOrBlank() && !AssistantRadioPlayback.silenceLegacyShortcut(pluginId, commandId, msg)) {
        RecorderHostBridge.speak(msg, true)
      }
      true
    }.getOrDefault(false)
  }

  @JvmStatic
  fun findAndExecuteVoiceCommand(context: Context, spokenText: String?): Boolean {
    val q = spokenText?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
    if (q.isEmpty()) return false
    for (pluginId in installedPluginIds(context)) {
      val manifest = readManifest(context, pluginId) ?: continue
      for (cmd in manifest.commands) {
        if (cmd.voicePhrases.any { it.trim().lowercase(java.util.Locale.ROOT) == q }) {
          if (executePluginCommand(context, pluginId, cmd.id)) return true
        }
      }
    }
    return false
  }

  @JvmStatic
  fun clearDynamicMenuBindings() {
    dynamicMenuBindings.clear()
  }

  @JvmStatic
  fun registerDynamicMenuBinding(menuItemId: Int, pluginId: String, commandId: String) {
    dynamicMenuBindings[menuItemId] = pluginId to commandId
  }

  @JvmStatic
  fun handleDynamicMenuClick(context: Context, menuItemId: Int): Boolean {
    val binding = dynamicMenuBindings[menuItemId] ?: return false
    return executePluginCommand(context, binding.first, binding.second)
  }

  @JvmStatic
  fun collectContextMenuItems(context: Context): List<Pair<String, PluginMenuHost.MenuItemSpec>> {
    val items = mutableListOf<Pair<String, PluginMenuHost.MenuItemSpec>>()
    for (pluginId in installedPluginIds(context)) {
      if (!MeridianReaderGate.canStart(context, pluginId)) continue
      val providerClass = readManifest(context, pluginId)?.menuProviderClass ?: continue
      val cls = loadClassOrNull(context, pluginId, providerClass) ?: continue
      runCatching {
        val provider = cls.getDeclaredConstructor().newInstance() as? PluginMenuHost ?: return@runCatching
        for (spec in provider.getContextMenuItems(context)) {
          items.add(pluginId to spec)
        }
      }
    }
    return items
  }

  @JvmStatic
  fun collectDiagnostics(context: Context): String {
    val sb = StringBuilder()
    sb.append("== Installed plugins ==\n")
    for (pluginId in installedPluginIds(context)) {
      val manifest = readManifest(context, pluginId) ?: continue
      sb.append(pluginId).append(" version=").append(manifest.versionCode)
        .append(" minHostApi=").append(manifest.minHostApi).append('\n')
    }
    sb.append('\n')
    for (pluginId in installedPluginIds(context)) {
      val diagClass = readManifest(context, pluginId)?.diagnosticsClass ?: continue
      val cls = loadClassOrNull(context, pluginId, diagClass) ?: continue
      runCatching {
        val provider = cls.getDeclaredConstructor().newInstance() as? PluginDiagnosticsHost ?: return@runCatching
        val text = provider.exportDiagnostics(context)
        if (!text.isNullOrBlank()) {
          sb.append("== Plugin: ").append(pluginId).append(" ==\n").append(text).append("\n")
        }
      }
    }
    return sb.toString()
  }

  private fun extractZipSafely(zipFile: File, destDir: File, maxBytes: Long) {
    var totalBytes = 0L
    ZipInputStream(FileInputStream(zipFile)).use { zis ->
      val buffer = ByteArray(16384)
      while (true) {
        val entry = zis.nextEntry ?: break
        if (entry.isDirectory) {
          resolveSafe(destDir, entry.name).mkdirs()
          continue
        }
        val outFile = resolveSafe(destDir, entry.name)
        outFile.parentFile?.mkdirs()
        outFile.outputStream().use { out ->
          while (true) {
            val read = zis.read(buffer)
            if (read < 0) break
            totalBytes += read
            if (totalBytes > maxBytes) throw IOException("Plugin exceeds the extracted size limit")
            out.write(buffer, 0, read)
          }
        }
        zis.closeEntry()
      }
    }
  }

  private fun resolveSafe(baseDir: File, relativePath: String): File {
    val canonicalBase = baseDir.canonicalFile
    val target = File(canonicalBase, relativePath).canonicalFile
    val basePath = canonicalBase.path
    if (target.path != basePath && !target.path.startsWith(basePath + File.separator)) {
      throw IOException("Blocked path traversal entry: $relativePath")
    }
    return target
  }

  private fun markReadOnlyRecursive(file: File) {
    if (file.isDirectory) {
      file.listFiles()?.forEach { markReadOnlyRecursive(it) }
    } else {
      file.setReadOnly()
    }
  }

  private fun makeWritableRecursive(file: File) {
    if (file.isDirectory) {
      file.setWritable(true)
      file.listFiles()?.forEach { makeWritableRecursive(it) }
    } else {
      file.setWritable(true)
    }
  }

  private fun pruneOldVersions(root: File, keep: Set<Int>) {
    root.listFiles()?.forEach { child ->
      if (child.isDirectory && child.name.startsWith("v")) {
        val ver = child.name.removePrefix("v").toIntOrNull()
        if (ver != null && ver !in keep) {
          makeWritableRecursive(child)
          child.deleteRecursively()
        }
      }
    }
  }

  private fun pluginDir(context: Context, pluginId: String): File =
    File(
      File(
        if (FeaturePlugins.usesNoBackupStorage(pluginId)) context.noBackupFilesDir else context.filesDir,
        ROOT_DIR,
      ),
      pluginId,
    )

  private fun alternatePluginDir(context: Context, pluginId: String): File =
    File(
      File(
        if (FeaturePlugins.usesNoBackupStorage(pluginId)) context.filesDir else context.noBackupFilesDir,
        ROOT_DIR,
      ),
      pluginId,
    )

  private fun existingPluginRoot(context: Context, pluginId: String): File {
    val primary = pluginDir(context, pluginId)
    if (resolveActivePluginDir(primary) != null) return primary
    val alternate = alternatePluginDir(context, pluginId)
    if (resolveActivePluginDir(alternate) != null) return alternate
    return primary
  }

  private fun resolveActivePluginDir(root: File): File? {
    val state = readState(root) ?: return null
    if (state.active <= 0) return null
    val dir = File(root, "v${state.active}")
    return if (File(dir, MANIFEST_FILE).isFile) dir else null
  }

  private fun versionDir(context: Context, pluginId: String, versionCode: Int): File =
    File(pluginDir(context, pluginId), "v$versionCode")

  private fun readState(root: File): SlotState? {
    val file = File(root, STATE_FILE)
    if (!file.isFile) return null
    return runCatching {
      val obj = JSONObject(file.readText(Charsets.UTF_8))
      SlotState(
        active = obj.optInt("active", 0),
        previous = obj.optInt("previous", 0),
        bootFailures = obj.optInt("bootFailures", 0),
      )
    }.getOrNull()
  }

  private fun writeState(root: File, state: SlotState) {
    root.mkdirs()
    val tmp = File(root, "$STATE_FILE.tmp")
    val obj =
      JSONObject()
        .put("active", state.active)
        .put("previous", state.previous)
        .put("bootFailures", state.bootFailures)
    tmp.writeText(obj.toString(), Charsets.UTF_8)
    val target = File(root, STATE_FILE)
    if (!tmp.renameTo(target)) {
      target.writeText(obj.toString(), Charsets.UTF_8)
      tmp.delete()
    }
  }

  internal fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
      val buf = ByteArray(8192)
      while (true) {
        val count = input.read(buf)
        if (count < 0) break
        digest.update(buf, 0, count)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }
}
