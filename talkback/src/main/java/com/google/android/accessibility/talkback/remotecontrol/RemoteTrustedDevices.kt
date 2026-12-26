package com.google.android.accessibility.talkback.remotecontrol

import android.content.Context
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.json.JSONArray
import org.json.JSONObject

/** Permission level granted by the host device for a remote control session. */
enum class RemoteSessionMode(
  val wireValue: String,
  val labelVi: String,
  val dialogOptionVi: String,
) {
  FULL(
    wireValue = "full",
    labelVi = "Điều khiển và gửi tệp",
    dialogOptionVi = "Điều khiển và gửi tệp",
  ),
  CONTROL_ONLY(
    wireValue = "control_only",
    labelVi = "Chỉ điều khiển",
    dialogOptionVi = "Chỉ điều khiển",
  ),
  VIEW_ONLY(
    wireValue = "view_only",
    labelVi = "Chỉ nghe và hướng dẫn",
    dialogOptionVi = "Chỉ nghe và hướng dẫn (không thể điều khiển thiết bị này)",
  );

  val allowsControl: Boolean get() = this != VIEW_ONLY
  val allowsFileTransfer: Boolean get() = this == FULL

  companion object {
    fun fromWire(raw: String?): RemoteSessionMode {
      val v = raw?.trim().orEmpty()
      return values().firstOrNull { it.wireValue == v } ?: FULL
    }
  }
}

/** Persistent storage for host-side trusted peer devices, keyed by server-verified device_id. */
object RemoteTrustedDevices {
  private const val PREF_TRUSTED_DEVICES_JSON = "pref_remote_control_trusted_devices_json"

  data class TrustedDevice(
    val deviceId: String,
    val name: String,
    val mode: RemoteSessionMode,
    val addedAtMs: Long,
  )

  fun list(context: Context): List<TrustedDevice> {
    val raw = SharedPreferencesUtils.getSharedPreferences(context)
      .getString(PREF_TRUSTED_DEVICES_JSON, "")
      .orEmpty()
    if (raw.isBlank()) return emptyList()
    return runCatching {
      val arr = JSONArray(raw)
      val out = mutableListOf<TrustedDevice>()
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val id = obj.optString("id").trim()
        if (id.isEmpty()) continue
        out.add(
          TrustedDevice(
            deviceId = id,
            name = obj.optString("name", "Thiết bị Meridian").trim().ifEmpty { "Thiết bị Meridian" },
            mode = RemoteSessionMode.fromWire(obj.optString("mode", "full")),
            addedAtMs = obj.optLong("addedAt", 0L),
          )
        )
      }
      out.sortedByDescending { it.addedAtMs }
    }.getOrDefault(emptyList())
  }

  fun find(context: Context, deviceId: String): TrustedDevice? {
    val cleanId = deviceId.trim()
    if (cleanId.isEmpty()) return null
    return list(context).firstOrNull { it.deviceId == cleanId }
  }

  fun upsert(context: Context, deviceId: String, name: String, mode: RemoteSessionMode) {
    val cleanId = deviceId.trim()
    if (cleanId.isEmpty()) return
    val cleanName = name.trim().ifEmpty { "Thiết bị Meridian" }
    val existing = list(context).filterNot { it.deviceId == cleanId }.toMutableList()
    existing.add(
      TrustedDevice(
        deviceId = cleanId,
        name = cleanName,
        mode = mode,
        addedAtMs = System.currentTimeMillis(),
      )
    )
    save(context, existing)
  }

  fun updateMode(context: Context, deviceId: String, mode: RemoteSessionMode) {
    val cleanId = deviceId.trim()
    if (cleanId.isEmpty()) return
    val updated = list(context).map { d ->
      if (d.deviceId == cleanId) d.copy(mode = mode) else d
    }
    save(context, updated)
  }

  fun remove(context: Context, deviceId: String) {
    val cleanId = deviceId.trim()
    if (cleanId.isEmpty()) return
    val updated = list(context).filterNot { it.deviceId == cleanId }
    save(context, updated)
  }

  fun clearAll(context: Context) {
    SharedPreferencesUtils.getSharedPreferences(context)
      .edit()
      .remove(PREF_TRUSTED_DEVICES_JSON)
      .apply()
  }

  private fun save(context: Context, devices: List<TrustedDevice>) {
    val arr = JSONArray()
    for (d in devices) {
      arr.put(
        JSONObject()
          .put("id", d.deviceId)
          .put("name", d.name)
          .put("mode", d.mode.wireValue)
          .put("addedAt", d.addedAtMs)
      )
    }
    SharedPreferencesUtils.getSharedPreferences(context)
      .edit()
      .putString(PREF_TRUSTED_DEVICES_JSON, arr.toString())
      .apply()
  }
}
