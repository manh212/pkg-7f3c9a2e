package com.google.android.accessibility.talkback.appstore

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.lifecycle.MutableLiveData
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import java.io.IOException
import java.util.concurrent.Executors

internal object KeyboardStore {
  enum class Stage {
    IDLE,
    DOWNLOADING,
    INSTALLING,
    REMOVING,
  }

  data class State(
    val releases: Map<KeyboardModule, KeyboardCatalog.Release> = emptyMap(),
    val pluginReleases: Map<String, KeyboardCatalog.PluginRelease> = emptyMap(),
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

  fun refresh(context: Context) {
    val current = state.value ?: State()
    if (current.fetching || current.workingPluginId != null) return
    val app = context.applicationContext
    state.value = current.copy(fetching = true, unavailable = false, failure = false)
    executor.execute {
      val fetched = runCatching { KeyboardCatalog(app).fetchAll() }
      val allPlugins = fetched.getOrDefault(current.pluginReleases)
      val keyboardReleases =
        allPlugins.values.mapNotNull { pr -> pr.toKeyboardRelease()?.let { pr.module!! to it } }.toMap()
      state.postValue(
        current.copy(
          releases = keyboardReleases,
          pluginReleases = allPlugins,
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

  fun installPlugin(context: Context, release: KeyboardCatalog.PluginRelease) {
    val displayName =
      release.name ?: release.module?.let { context.getString(it.titleRes) } ?: release.id
    runPlugin(context, release.id, release.module, displayName, Stage.DOWNLOADING) { app, pending ->
      val catalog = KeyboardCatalog(app)
      val dependency = FeaturePlugins.packageDependency(release.id, release.minHostApi)
      if (dependency != null && !PluginManager.isInstalled(app, dependency)) {
        val required = pending.pluginReleases[dependency] ?: catalog.fetchAll()[dependency]
          ?: throw java.io.IOException("Missing required feature package")
        val requiredFile = catalog.downloadPlugin(required) {}
        try {
          PluginManager.install(app, required.id, requiredFile, required.sha256)
        } finally {
          requiredFile.delete()
        }
      }
      var previous = -1
      val file =
        catalog.downloadPlugin(release) { bytes ->
          val percent = (bytes * 100 / release.bytes).toInt().coerceIn(0, 100)
          if (percent != previous) {
            previous = percent
            state.postValue(pending.copy(stage = Stage.DOWNLOADING, progress = percent))
          }
        }
      try {
        if (release.id == FeaturePlugins.DICTATION && release.minHostApi >= FeaturePlugins.STANDALONE_API) {
          state.postValue(pending.copy(stage = Stage.DOWNLOADING, progress = null))
          if (!ZipformerModels.get(app).prepareForInstallation()) {
            throw IOException("Could not prepare the Vietnamese dictation model")
          }
        }
        state.postValue(pending.copy(stage = Stage.INSTALLING, progress = null))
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
    }
  }

  private fun runPlugin(
    context: Context,
    pluginId: String,
    module: KeyboardModule?,
    displayName: String,
    initialStage: Stage,
    operation: (Context, State) -> Unit,
  ) {
    val current = state.value ?: State()
    if (current.workingPluginId != null || current.fetching) return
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
      mainHandler.post { completePlugin(app, ok, displayName, initialStage == Stage.REMOVING) }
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
    RecorderIntegration.syncRecorder(context)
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
    if (!success) {
      Toast.makeText(context, R.string.keyboard_store_failed, Toast.LENGTH_LONG).show()
    } else if (!displayName.isNullOrEmpty()) {
      val msgRes =
        if (removed) R.string.keyboard_store_done_removed else R.string.keyboard_store_done_installed
      Toast.makeText(
          context,
          context.getString(msgRes, displayName),
          Toast.LENGTH_SHORT,
        )
        .show()
    }
  }
}
