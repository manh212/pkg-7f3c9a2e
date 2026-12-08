package com.google.android.accessibility.talkback.appstore

import android.content.Context
import java.io.IOException
import org.json.JSONObject

internal object PendingPluginUpdates {
  private const val STORE = "pending_host_plugin_updates"
  private const val PACKAGES = "packages"

  private fun preferences(context: Context) =
    context.createDeviceProtectedStorageContext().getSharedPreferences(STORE, Context.MODE_PRIVATE)

  internal fun decode(json: String): Map<String, KeyboardCatalog.PluginRelease> =
    KeyboardCatalog.parseAll(json, includeIncompatible = true)

  internal fun encode(releases: Collection<KeyboardCatalog.PluginRelease>): String {
    val plugins = JSONObject()
    for (release in releases) {
      plugins.put(release.id, JSONObject().apply {
        put("versionCode", release.revision)
        put("versionName", release.versionName)
        put("minHostApi", release.minHostApi)
        put("type", release.type)
        put("feature", release.type == PluginManager.TYPE_FEATURE)
        put("fileName", release.fileName)
        put("bytes", release.bytes)
        put("sha256", release.sha256)
        put("name", release.name)
      })
    }
    return JSONObject().put("schema", 2).put("plugins", plugins).toString()
  }

  private fun read(context: Context): Map<String, KeyboardCatalog.PluginRelease> =
    preferences(context).getString(PACKAGES, null)?.let { runCatching { decode(it) }.getOrNull() }
      ?: emptyMap()

  @Synchronized
  fun remember(context: Context, releases: List<KeyboardCatalog.PluginRelease>) {
    if (releases.isEmpty()) return
    val pending = read(context).toMutableMap()
    releases.forEach { next ->
      if ((pending[next.id]?.revision ?: 0) <= next.revision) pending[next.id] = next
    }
    if (!preferences(context).edit().putString(PACKAGES, encode(pending.values)).commit()) {
      throw IOException("Cannot retain selected package updates across the host upgrade")
    }
  }

  fun ready(
    context: Context, hostApiVersion: Int = PluginManager.HOST_API_VERSION,
  ): List<KeyboardCatalog.PluginRelease> =
    read(context).values.filter { it.minHostApi <= hostApiVersion }

  fun isAwaiting(context: Context, id: String): Boolean {
    val pending = read(context)[id] ?: return false
    return pending.isCompatible && PluginManager.installedVersion(context, id) < pending.revision
  }

  @Synchronized
  fun completed(context: Context, id: String, revision: Int) {
    val pending = read(context).toMutableMap()
    if ((pending[id]?.revision ?: Int.MAX_VALUE) > revision) return
    pending.remove(id)
    preferences(context).edit().putString(PACKAGES, encode(pending.values)).commit()
  }

  @Synchronized
  fun cancel(context: Context, id: String) {
    val pending = read(context).toMutableMap()
    if (pending.remove(id) == null) return
    preferences(context).edit().putString(PACKAGES, encode(pending.values)).commit()
  }
}
