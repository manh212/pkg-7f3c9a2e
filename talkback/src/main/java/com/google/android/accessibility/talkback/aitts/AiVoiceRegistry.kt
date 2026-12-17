package com.google.android.accessibility.talkback.aitts

import android.content.Context
import android.content.SharedPreferences
import android.speech.tts.Voice
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Registry of the built-in sample AI voice (loaded from `assets/aitts/voices.json`) plus any
 * user-cloned voices persisted in private SharedPreferences.
 */
object AiVoiceRegistry {
  private const val PREFS_NAME = "ai_tts_voices"
  private const val KEY_CLONED = "cloned_voices"
  private const val KEY_DEFAULT_VOICE = "selected_voice_id"
  private const val ASSET_PATH = "aitts/voices.json"
  const val DEFAULT_VOICE_ID = "ai-nu"
  val VIETNAMESE: Locale = Locale("vi", "VN")

  data class VoiceEntry(
    val id: String,
    val label: String,
    val embedding: FloatArray,
    val isCloned: Boolean,
  )

  @Volatile private var builtInCache: List<VoiceEntry>? = null

  private fun prefs(context: Context): SharedPreferences =
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  @Synchronized
  fun builtInVoices(context: Context): List<VoiceEntry> {
    builtInCache?.let { return it }
    val jsonText =
      context.applicationContext.assets.open(ASSET_PATH).use { input ->
        input.readBytes().toString(StandardCharsets.UTF_8)
      }
    val arr = JSONArray(jsonText)
    val list = ArrayList<VoiceEntry>(arr.length())
    for (i in 0 until arr.length()) {
      val obj = arr.getJSONObject(i)
      val id = obj.getString("id")
      val name = obj.getString("name")
      val embArr = obj.getJSONArray("emb")
      val emb = FloatArray(embArr.length()) { idx -> embArr.getDouble(idx).toFloat() }
      list.add(VoiceEntry(id = id, label = name, embedding = emb, isCloned = false))
    }
    builtInCache = list
    return list
  }

  @Synchronized
  fun clonedVoices(context: Context): List<VoiceEntry> {
    val raw = prefs(context).getString(KEY_CLONED, "[]") ?: "[]"
    val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
    val list = ArrayList<VoiceEntry>(arr.length())
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      val name = obj.optString("name").trim()
      val embArr = obj.optJSONArray("embedding") ?: continue
      if (name.isEmpty() || embArr.length() != 192) continue
      val emb = FloatArray(192) { idx -> embArr.optDouble(idx, 0.0).toFloat() }
      list.add(VoiceEntry(id = name, label = name, embedding = emb, isCloned = true))
    }
    return list
  }

  @Synchronized
  fun allEntries(context: Context): List<VoiceEntry> =
    builtInVoices(context) + clonedVoices(context)

  fun toAndroidVoices(context: Context): List<Voice> =
    allEntries(context).map { entry ->
      Voice(
        entry.id,
        VIETNAMESE,
        Voice.QUALITY_HIGH,
        Voice.LATENCY_NORMAL,
        false,
        emptySet(),
      )
    }

  fun labelFor(context: Context, voiceId: String?): String {
    if (voiceId.isNullOrEmpty()) return ""
    val found = allEntries(context).firstOrNull { it.id == voiceId }
    return found?.label ?: voiceId
  }

  fun resolveEmbedding(context: Context, voiceId: String?): FloatArray {
    val entries = allEntries(context)
    val chosenId = if (voiceId.isNullOrEmpty()) selectedVoiceId(context) else voiceId
    val match = entries.firstOrNull { it.id == chosenId } ?: entries.first()
    return match.embedding
  }

  fun selectedVoiceId(context: Context): String =
    prefs(context).getString(KEY_DEFAULT_VOICE, DEFAULT_VOICE_ID) ?: DEFAULT_VOICE_ID

  fun setSelectedVoiceId(context: Context, voiceId: String) {
    prefs(context).edit().putString(KEY_DEFAULT_VOICE, voiceId).apply()
  }

  @Synchronized
  @Throws(IOException::class)
  fun validateName(context: Context, name: String, ignoreOldName: String? = null) {
    if (name.isEmpty() || name.length > 60 || name.any { Character.isISOControl(it) }) {
      throw IOException("Hãy nhập tên giọng từ 1 đến 60 ký tự.")
    }
    for (entry in allEntries(context)) {
      if (ignoreOldName != null && entry.isCloned && entry.id.equals(ignoreOldName, ignoreCase = true)) {
        continue
      }
      if (entry.id.equals(name, ignoreCase = true) || entry.label.equals(name, ignoreCase = true)) {
        throw IOException("Tên giọng này đã được dùng.")
      }
    }
  }

  @Synchronized
  @Throws(IOException::class)
  fun addClonedVoice(context: Context, name: String, embedding: FloatArray) {
    val trimmed = name.trim()
    validateName(context, trimmed)
    if (embedding.size != 192) throw IOException("Dữ liệu đặc trưng giọng không hợp lệ.")
    var energy = 0.0
    val vector = JSONArray()
    for (v in embedding) {
      if (!v.isFinite()) throw IOException("Dữ liệu đặc trưng giọng không hợp lệ.")
      vector.put(v.toDouble())
      energy += v.toDouble() * v.toDouble()
    }
    if (energy < 1e-6) throw IOException("Không nhận diện được giọng nói trong tệp mẫu.")

    val raw = prefs(context).getString(KEY_CLONED, "[]") ?: "[]"
    val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
    arr.put(JSONObject().put("name", trimmed).put("embedding", vector))
    if (!prefs(context).edit()
        .putString(KEY_CLONED, arr.toString())
        .putString(KEY_DEFAULT_VOICE, trimmed)
        .commit()
    ) {
      throw IOException("Không lưu được giọng mới vào bộ nhớ ứng dụng.")
    }
  }

  @Synchronized
  @Throws(IOException::class)
  fun renameClonedVoice(context: Context, oldName: String, newName: String) {
    val trimmed = newName.trim()
    validateName(context, trimmed, ignoreOldName = oldName)
    val raw = prefs(context).getString(KEY_CLONED, "[]") ?: "[]"
    val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
    var found = false
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      if (obj.optString("name") == oldName) {
        obj.put("name", trimmed)
        found = true
        break
      }
    }
    if (!found) throw IOException("Không tìm thấy giọng cần đổi tên.")
    val editor = prefs(context).edit().putString(KEY_CLONED, arr.toString())
    if (selectedVoiceId(context) == oldName) {
      editor.putString(KEY_DEFAULT_VOICE, trimmed)
    }
    if (!editor.commit()) {
      throw IOException("Không lưu được tên giọng mới.")
    }
  }

  @Synchronized
  @Throws(IOException::class)
  fun deleteClonedVoice(context: Context, name: String) {
    val raw = prefs(context).getString(KEY_CLONED, "[]") ?: "[]"
    val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
    val updated = JSONArray()
    var removed = false
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      if (!removed && obj.optString("name") == name) {
        removed = true
        continue
      }
      updated.put(obj)
    }
    if (!removed) throw IOException("Không tìm thấy giọng cần xóa.")
    val editor = prefs(context).edit().putString(KEY_CLONED, updated.toString())
    if (selectedVoiceId(context) == name) {
      editor.putString(KEY_DEFAULT_VOICE, DEFAULT_VOICE_ID)
    }
    if (!editor.commit()) {
      throw IOException("Không xóa được giọng khỏi bộ nhớ ứng dụng.")
    }
  }
}
