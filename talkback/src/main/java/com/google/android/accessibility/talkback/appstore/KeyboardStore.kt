package com.google.android.accessibility.talkback.appstore

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.lifecycle.MutableLiveData
import com.google.android.accessibility.talkback.R
import java.util.concurrent.Executors

internal object KeyboardStore {
  data class State(
    val releases: Map<KeyboardModule, KeyboardCatalog.Release> = emptyMap(),
    val fetching: Boolean = false,
    val unavailable: Boolean = false,
    val working: KeyboardModule? = null,
    val progress: Int? = null,
    val failure: Boolean = false,
  )

  val state = MutableLiveData(State())
  private val executor = Executors.newSingleThreadExecutor()
  private val mainHandler = Handler(Looper.getMainLooper())

  fun refresh(context: Context) {
    val current = state.value ?: State()
    if (current.fetching || current.working != null) return
    val app = context.applicationContext
    state.value = current.copy(fetching = true, unavailable = false)
    executor.execute {
      val releases = runCatching { KeyboardCatalog(app).fetch() }
      state.postValue(
        current.copy(
          releases = releases.getOrDefault(emptyMap()),
          unavailable = releases.isFailure,
        )
      )
    }
  }

  fun install(context: Context, release: KeyboardCatalog.Release) {
    run(context, release.module) { app, pending ->
      val catalog = KeyboardCatalog(app)
      var previous = -1
      val file =
        catalog.download(release) { bytes ->
          val percent = (bytes * 100 / release.bytes).toInt().coerceIn(0, 100)
          if (percent != previous) {
            previous = percent
            state.postValue(pending.copy(progress = percent))
          }
        }
      try {
        KeyboardInstaller.install(app, release.module, file, release.sha256)
      } finally {
        file.delete()
      }
    }
  }

  fun remove(context: Context, module: KeyboardModule) =
    run(context, module) { app, _ -> KeyboardInstaller.remove(app, module) }

  private fun run(context: Context, module: KeyboardModule, operation: (Context, State) -> Unit) {
    val current = state.value ?: State()
    if (current.working != null || current.fetching) return
    val pending = current.copy(working = module, progress = null, failure = false)
    state.value = pending
    val app = context.applicationContext
    executor.execute {
      val ok =
        runCatching { operation(app, pending) }
          .onFailure { KeyboardModule.syncComponents(app) }
          .isSuccess
      mainHandler.post { complete(app, ok) }
    }
  }

  fun complete(context: Context, success: Boolean) {
    KeyboardModule.syncComponents(context)
    val current = state.value ?: State()
    state.value = current.copy(working = null, progress = null, failure = !success)
    if (!success) Toast.makeText(context, R.string.keyboard_store_failed, Toast.LENGTH_LONG).show()
  }
}
