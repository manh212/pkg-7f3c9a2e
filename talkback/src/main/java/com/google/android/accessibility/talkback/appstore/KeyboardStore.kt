package com.google.android.accessibility.talkback.appstore

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.WorkerThread
import androidx.lifecycle.MutableLiveData
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.notifications.NotificationReader
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import com.google.android.libraries.accessibility.utils.log.LogUtils

internal object KeyboardStore {
  enum class Stage {
    IDLE,
    DOWNLOADING,
    INSTALLING,
    REMOVING,
  }

  data class StoreUpdate(
    val release: KeyboardCatalog.PluginRelease,
    val displayName: String,
    val installedRevision: Int,
  )

  data class State(
    val releases: Map<KeyboardModule, KeyboardCatalog.Release> = emptyMap(),
    val pluginReleases: Map<String, KeyboardCatalog.PluginRelease> = emptyMap(),
    val feedback: Map<String, StoreFeedbackClient.Summary> = emptyMap(),
    val fetching: Boolean = false,
    val unavailable: Boolean = false,
    val working: KeyboardModule? = null,
    val workingPluginId: String? = null,
    val stage: Stage = Stage.IDLE,
    val progress: Int? = null,
    val failure: Boolean = false,
  )

  val state = MutableLiveData(State())
  private val executor = Executors.newSingleThreadExecutor()
  private val mainHandler = Handler(Looper.getMainLooper())
  private val resuming = AtomicBoolean()

  @JvmStatic
  fun resumePendingHostUpdates(context: Context) {
    if (!resuming.compareAndSet(false, true)) return
    val app = context.applicationContext
    executor.execute {
      try {
        for (release in PendingPluginUpdates.ready(app)) {
          try {
            if (PluginManager.installedVersion(app, release.id) < release.revision) {
              installPluginBlocking(app, release)
            }
            PendingPluginUpdates.completed(app, release.id, release.revision)
          } catch (error: Exception) {
            LogUtils.e("KeyboardStore", "Cannot resume selected update %s: %s", release.id, error)
            state.postValue((state.value ?: State()).copy(failure = true))
          }
        }
      } finally {
        resuming.set(false)
      }
    }
  }

  fun clearFeedback() {
    val current = state.value ?: return
    if (current.feedback.isNotEmpty()) state.value = current.copy(feedback = emptyMap())
  }

  fun refresh(context: Context) {
    val current = state.value ?: State()
    if (current.fetching || current.workingPluginId != null) return
    val app = context.applicationContext
    state.value = current.copy(feedback = emptyMap(), fetching = true, unavailable = false, failure = false)
    executor.execute {
      val fetched = runCatching { KeyboardCatalog(app).fetchAll(includeIncompatible = true) }
      val allPlugins = fetched.getOrDefault(current.pluginReleases)
      val feedback = if (fetched.isSuccess) runCatching { StoreFeedbackClient.summaries(app) }.getOrDefault(emptyMap()) else emptyMap()
      val keyboardReleases =
        allPlugins.values.mapNotNull { pr -> pr.toKeyboardRelease()?.let { pr.module!! to it } }.toMap()
      state.postValue(
        current.copy(
          releases = keyboardReleases,
          pluginReleases = allPlugins,
          feedback = feedback,
          fetching = false,
          unavailable = fetched.isFailure,
        )
      )
    }
  }

  fun install(context: Context, release: KeyboardCatalog.Release) {
    val pr =
      KeyboardCatalog.PluginRelease(
        id = release.module.splitName,
        type = PluginManager.TYPE_KEYBOARD,
        module = release.module,
        revision = release.revision,
        versionName = release.versionName,
        minHostApi = release.minHostApi,
        fileName = release.fileName,
        bytes = release.bytes,
        sha256 = release.sha256,
        name = release.name,
        author = release.author,
        summary = release.summary,
        description = release.description,
        highlights = release.highlights,
        changelog = release.changelog,
      )
    installPlugin(context, pr)
  }

  @WorkerThread
  fun fetchAvailableUpdates(context: Context): List<StoreUpdate> {
    val app = context.applicationContext
    val installedPlugins = PluginManager.listInstalledPlugins(app)
    val hasInstalledModule = KeyboardModule.values().any { it.isInstalled(app) }
    if (!hasInstalledModule && installedPlugins.isEmpty()) {
      return emptyList()
    }
    val allPlugins = KeyboardCatalog(app).fetchAll(includeIncompatible = true)
    val feedback = runCatching { StoreFeedbackClient.summaries(app) }.getOrDefault(emptyMap())
    val keyboardReleases =
      allPlugins.values.mapNotNull { pr -> pr.toKeyboardRelease()?.let { pr.module!! to it } }.toMap()
    val current = state.value ?: State()
    state.postValue(
      current.copy(
        releases = keyboardReleases,
        pluginReleases = allPlugins,
        feedback = feedback,
        unavailable = false,
      )
    )
    val updates = mutableListOf<StoreUpdate>()
    val seen = HashSet<String>()
    for (mod in KeyboardModule.values()) {
      if (!mod.isInstalled(app)) continue
      val id = mod.splitName
      seen += id
      val installedRev = mod.revision(app)
      val release = allPlugins[id] ?: continue
      if (release.revision > installedRev) {
        val name = release.name ?: app.getString(mod.titleRes)
        updates += StoreUpdate(release, name, installedRev)
      }
    }
    for (manifest in installedPlugins) {
      val id = manifest.id
      if (!seen.add(id)) continue
      val installedRev = PluginManager.installedVersion(app, id)
      val release = allPlugins[id] ?: continue
      if (release.revision > installedRev) {
        val name = release.name ?: manifest.name?.ifBlank { id } ?: id
        updates += StoreUpdate(release, name, installedRev)
      }
    }
    return updates
  }

  @WorkerThread
  fun installPluginBlocking(
    context: Context,
    release: KeyboardCatalog.PluginRelease,
    onStage: (Stage, Int?) -> Unit = { _, _ -> },
  ) {
    val app = context.applicationContext
    val cached = state.value?.pluginReleases ?: emptyMap()
    try {
      performInstallBlocking(app, release, cached, onStage)
      PendingPluginUpdates.completed(app, release.id, release.revision)
    } finally {
      syncIntegrations(app)
    }
  }

  private fun performInstallBlocking(
    app: Context,
    release: KeyboardCatalog.PluginRelease,
    cachedReleases: Map<String, KeyboardCatalog.PluginRelease>,
    onStage: (Stage, Int?) -> Unit,
  ) {
    if (!release.isCompatible) throw IOException("The package requires a newer Meridian host")
    val catalog = KeyboardCatalog(app)
    val dependency = FeaturePlugins.packageDependency(release.id, release.minHostApi)
    if (dependency != null) {
      val installedDep = PluginManager.isInstalled(app, dependency)
      val required =
        cachedReleases[dependency]
          ?: if (installedDep) {
            runCatching { catalog.fetchAll(includeIncompatible = true)[dependency] }.getOrNull()
          } else {
            catalog.fetchAll(includeIncompatible = true)[dependency]
          }
      val needsInstall =
        !installedDep ||
          (required != null &&
            required.isCompatible &&
            PluginManager.installedVersion(app, dependency) < required.revision)
      if (needsInstall) {
        if (required == null || !required.isCompatible) {
          throw IOException("Missing required feature package")
        }
        val requiredFile = catalog.downloadPlugin(required) {}
        try {
          PluginManager.install(app, required.id, requiredFile, required.sha256)
        } finally {
          requiredFile.delete()
        }
      }
    }
    var previous = -1
    val file =
      catalog.downloadPlugin(release) { bytes ->
        val percent =
          if (release.bytes > 0L) (bytes * 100 / release.bytes).toInt().coerceIn(0, 100) else -1
        if (percent != previous) {
          previous = percent
          onStage(Stage.DOWNLOADING, if (percent >= 0) percent else null)
        }
      }
    try {
      onStage(Stage.INSTALLING, null)
      val mod = release.module
      if (mod != null) {
        KeyboardInstaller.install(app, mod, file, release.sha256)
      } else {
        PluginManager.install(app, release.id, file, release.sha256)
      }
    } finally {
      file.delete()
    }
  }

  private fun syncIntegrations(context: Context) {
    KeyboardModule.syncComponents(context)
    VnspeakIntegration.syncService(context)
    MeridianLauncherIntegration.syncLauncher(context)
    MeridianSmsIntegration.syncSms(context)
    DocBaoShareActivity.syncComponent(context)
    MusicOpenActivity.syncComponent(context)
    RecorderIntegration.syncRecorder(context)
    PhoneIntegration.syncPhone(context)
    AppEnhancementIntegration.sync(context)
    MeridianAssistantIntegration.syncAssistant(context)
    com.google.android.accessibility.talkback.taskassistant.AssistantRuntimeBridge.refresh(context)
    com.google.android.accessibility.talkback.translation.OnDeviceTranslations.refresh()
  }

  fun installPlugin(context: Context, release: KeyboardCatalog.PluginRelease) {
    val displayName =
      release.name ?: release.module?.let { context.getString(it.titleRes) } ?: release.id
    runPlugin(context, release.id, release.module, displayName, Stage.DOWNLOADING) { app, pending ->
      performInstallBlocking(app, release, pending.pluginReleases) { stage, pct ->
        state.postValue(pending.copy(stage = stage, progress = pct))
      }
      PendingPluginUpdates.completed(app, release.id, release.revision)
    }
  }

  private val autoReplacedOnce = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

  fun autoReplaceIncompatiblePlugin(context: Context, pluginId: String, forceReplace: Boolean = false) {
    val app = context.applicationContext
    if (!autoReplacedOnce.add(pluginId)) return
    executor.execute {
      var replaced = false
      runCatching {
        val allPlugins = KeyboardCatalog(app).fetchAll(includeIncompatible = false)
        val release = allPlugins[pluginId] ?: return@runCatching
        val installed = PluginManager.installedVersion(app, pluginId)
        val runtimeBroken = forceReplace || (pluginId == FeaturePlugins.ASSISTANT &&
          com.google.android.accessibility.talkback.taskassistant.AssistantRuntimeBridge.available(app) == null)
        if (release.revision > installed || runtimeBroken) {
          performInstallBlocking(app, release, allPlugins) { _, _ -> }
          PendingPluginUpdates.completed(app, release.id, release.revision)
          replaced = true
          mainHandler.post {
            MeridianAssistantIntegration.syncAssistant(app)
            com.google.android.accessibility.talkback.taskassistant.AssistantRuntimeBridge.refresh(app)
            com.google.android.accessibility.talkback.translation.OnDeviceTranslations.refresh()
          }
        }
      }.onFailure {
        autoReplacedOnce.remove(pluginId)
      }
      if (!replaced) {
        autoReplacedOnce.remove(pluginId)
      }
    }
  }

  fun isBusy(): Boolean = state.value?.let { it.workingPluginId != null || it.fetching } == true

  fun installPluginById(
    context: Context,
    pluginId: String,
    displayName: String,
    forceRefresh: Boolean = false,
    onFinished: ((Boolean) -> Unit)? = null,
  ) {
    val module = KeyboardModule.values().firstOrNull { it.splitName == pluginId }
    runPlugin(context, pluginId, module, displayName, Stage.DOWNLOADING, onFinished) { app, pending ->
      var allPlugins = pending.pluginReleases
      var release = if (forceRefresh) null else allPlugins[pluginId]?.takeIf { it.isCompatible }
      if (release == null) {
        allPlugins = KeyboardCatalog(app).fetchAll(includeIncompatible = false)
        release = allPlugins[pluginId]
          ?: throw IOException("Không tìm thấy gói tương thích cho $pluginId trên máy chủ")
      }
      performInstallBlocking(app, release, allPlugins) { stage, pct ->
        state.postValue(pending.copy(pluginReleases = allPlugins, stage = stage, progress = pct))
      }
      PendingPluginUpdates.completed(app, release.id, release.revision)
    }
  }

  fun remove(context: Context, module: KeyboardModule) =
    removePlugin(context, module.splitName, context.getString(module.titleRes), module)

  fun removePlugin(
    context: Context,
    pluginId: String,
    displayName: String,
    module: KeyboardModule? = KeyboardModule.values().firstOrNull { it.splitName == pluginId },
  ) {
    runPlugin(context, pluginId, module, displayName, Stage.REMOVING) { app, _ ->
      if (module != null) {
        KeyboardInstaller.remove(app, module)
      } else {
        if (PluginManager.listInstalledPlugins(app).any {
              FeaturePlugins.packageDependency(it.id, it.minHostApi) == pluginId
            }) {
          throw java.io.IOException("An installed feature needs this package")
        }
        PluginManager.remove(app, pluginId)
      }
      PendingPluginUpdates.cancel(app, pluginId)
    }
  }

  private fun runPlugin(
    context: Context,
    pluginId: String,
    module: KeyboardModule?,
    displayName: String,
    initialStage: Stage,
    onFinished: ((Boolean) -> Unit)? = null,
    operation: (Context, State) -> Unit,
  ) {
    val current = state.value ?: State()
    if (current.workingPluginId != null || current.fetching) {
      onFinished?.invoke(false)
      return
    }
    val pending =
      current.copy(
        working = module,
        workingPluginId = pluginId,
        stage = initialStage,
        progress = null,
        failure = false,
      )
    state.value = pending
    val app = context.applicationContext
    executor.execute {
      val ok =
        runCatching { operation(app, pending) }
          .onFailure { KeyboardModule.syncComponents(app) }
          .isSuccess
      mainHandler.post {
        completePlugin(app, ok, displayName, initialStage == Stage.REMOVING)
        onFinished?.invoke(ok)
      }
    }
  }

  private fun completePlugin(
    context: Context,
    success: Boolean,
    displayName: String?,
    removed: Boolean,
  ) {
    KeyboardModule.syncComponents(context)
    VnspeakIntegration.syncService(context)
    MeridianLauncherIntegration.syncLauncher(context)
    MeridianSmsIntegration.syncSms(context)
    DocBaoShareActivity.syncComponent(context)
    MusicOpenActivity.syncComponent(context)
    RecorderIntegration.syncRecorder(context)
    PhoneIntegration.syncPhone(context)
    AppEnhancementIntegration.sync(context)
    MeridianAssistantIntegration.syncAssistant(context)
    com.google.android.accessibility.talkback.taskassistant.AssistantRuntimeBridge.refresh(context)
    com.google.android.accessibility.talkback.translation.OnDeviceTranslations.refresh()
    if (removed && success) {
      PluginStateCleaner.pruneUninstalled(context)
    }
    val current = state.value ?: State()
    state.value =
      current.copy(
        working = null,
        workingPluginId = null,
        stage = Stage.IDLE,
        progress = null,
        failure = !success,
      )
    if (success) refresh(context)
    if (!success) {
      val message = context.getString(R.string.keyboard_store_failed)
      NotificationReader.announceOwnToast(context, message)
      Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    } else if (!displayName.isNullOrEmpty()) {
      val msgRes =
        if (removed) R.string.keyboard_store_done_removed else R.string.keyboard_store_done_installed
      val message = context.getString(msgRes, displayName)
      NotificationReader.announceOwnToast(context, message)
      Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
  }
}
