package vn.nghetruyen.app.audio.localtts

import android.content.Context
import com.google.android.accessibility.talkback.aitts.AiVoiceModels
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

internal object VoiceModelUpdates {
    data class Selection(val id: String, val revision: String, val release: Long)

    private fun valid(selection: Selection): Boolean =
        selection.id in RemoteModelRelease.managedIds &&
            selection.revision.matches(Regex("[A-Za-z0-9._-]{1,120}")) &&
            selection.release >= 0

    fun fetch(context: Context): List<Selection> {
        if (!DeviceLicenseManager.allowsPlugin(context, "aitts_voice", null)) return emptyList()
        val installed = LocalTtsCatalog.baseModels(context).mapNotNull { base ->
            RemoteModelStore.active(context, base)?.let { base to it }
        }
        if (installed.isEmpty()) return emptyList()
        val releases = LocalTtsRemoteModels.fetch(context, null) {}
        return installed.mapNotNull { (base, current) ->
            val release = releases.firstOrNull { it.model.id == base.id }
            val dir = LocalTtsCatalog.directory(context, current)
            val sidecars = base.id == TurboLocalTtsBridge.MODEL_LOW_ID &&
                (!LocalTtsRemoteModels.hasLocalInt8Acoustic(dir) ||
                    !LocalTtsRemoteModels.hasLocalFp32Codec(dir))
            if (release != null && release.requiresInstall(current)) {
                Selection(base.id, release.model.revision, release.number)
            } else if (sidecars) {
                Selection(base.id, current.revision, current.remoteRelease)
            } else null
        }
    }

    fun install(context: Context, selection: Selection): Unit = runBlocking {
        require(valid(selection))
        if (!DeviceLicenseManager.allowsPlugin(context, "aitts_voice", null)) {
            throw IOException("Tài khoản chưa có quyền cập nhật dữ liệu giọng nói.")
        }
        val base = LocalTtsCatalog.baseModels(context).first { it.id == selection.id }
        val current = RemoteModelStore.active(context, base)
            ?: throw IOException("Gói giọng nói chưa được cài.")
        if (!AiVoiceModels.awaitVoicePack(context, opening = true)) {
            throw IOException("Không kiểm tra được gói giọng nói.")
        }
        val release = if (current.revision != selection.revision) {
            LocalTtsRemoteModels.fetch(context, selection.id) {}
                .firstOrNull { it.model.id == selection.id &&
                    it.model.revision == selection.revision && it.number == selection.release &&
                    it.requiresInstall(current) && it.model.upstreamRevision == ClonedVoiceStore.UPSTREAM_REVISION }
                ?: throw IOException("Bản cập nhật giọng nói đã thay đổi.")
        } else null
        val candidate = if (release != null) LocalTtsRemoteModels.stage(context, release, {}) {} else current
        if (selection.id == TurboLocalTtsBridge.MODEL_LOW_ID) {
            val dir = LocalTtsCatalog.directory(context, candidate)
            LocalTtsRemoteModels.ensureInt8Acoustic(context, dir, {})
            LocalTtsRemoteModels.ensureFp32Codec(context, dir, {})
        }
        if (!DeviceLicenseManager.allowsPlugin(context, "aitts_voice", null)) {
            throw IOException("Tài khoản chưa có quyền cập nhật dữ liệu giọng nói.")
        }
        if (release != null) {
            val latest = RemoteModelStore.active(context, base)
                ?: throw IOException("Gói giọng nói không còn được cài.")
            if (release.requiresInstall(latest)) RemoteModelStore.activate(context, candidate, base)
        }
        Unit
    }

    fun encode(selections: List<Selection>): String = JSONArray().apply {
        selections.forEach { put(JSONObject().put("id", it.id).put("revision", it.revision).put("release", it.release)) }
    }.toString()

    fun decode(json: String): List<Selection> {
        val list = JSONArray(json)
        val selections = (0 until list.length()).map {
            val item = list.getJSONObject(it)
            Selection(item.getString("id"), item.getString("revision"), item.getLong("release"))
        }
        if (selections.any { !valid(it) } || selections.distinctBy { it.id }.size != selections.size) {
            throw IOException("Danh sách giọng nói không hợp lệ.")
        }
        return selections
    }
}
