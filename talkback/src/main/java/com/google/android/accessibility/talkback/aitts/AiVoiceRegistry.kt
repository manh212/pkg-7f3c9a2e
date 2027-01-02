package com.google.android.accessibility.talkback.aitts

import android.content.Context
import android.content.SharedPreferences
import android.speech.tts.Voice
import androidx.core.os.UserManagerCompat
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge
import java.io.IOException
import java.util.Locale

/**
 * Registry of built-in AI voices plus any user-cloned voices.
 */
object AiVoiceRegistry {
  private const val PREFS_NAME = "ai_tts_voices"
  private const val KEY_DEFAULT_VOICE = "selected_voice_id"
  val VIETNAMESE: Locale = Locale("vi", "VN")

  data class VoiceEntry(
    val id: String,
    val label: String,
    val isCloned: Boolean,
  )

  private fun prefs(context: Context): SharedPreferences =
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  fun defaultVoiceId(context: Context): String =
    TurboLocalTtsBridge.defaultVoiceId(context)

  fun builtInVoices(context: Context): List<VoiceEntry> =
    TurboLocalTtsBridge.builtInVoices(context).map { v ->
      VoiceEntry(id = v.id, label = v.name, isCloned = false)
    }

  fun clonedVoices(context: Context): List<VoiceEntry> =
    TurboLocalTtsBridge.listSavedClonedVoices(context).map { v ->
      VoiceEntry(id = v.id, label = v.name, isCloned = true)
    }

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
    val found = if (TurboLocalTtsBridge.isCustomVoiceId(voiceId)) {
      clonedVoices(context).firstOrNull { it.id == voiceId }
    } else {
      builtInVoices(context).firstOrNull { it.id == voiceId }
    }
    return found?.label ?: voiceId
  }

  /**
   * Resolves [voiceId] to a valid preset or cloned voice ID. Any legacy or deleted ID falls back
   * cleanly to the default built-in voice.
   */
  fun resolveVoiceId(context: Context, voiceId: String?): String {
    val entries = builtInVoices(context)
    val chosenId = if (voiceId.isNullOrEmpty()) selectedVoiceId(context) else voiceId
    if (TurboLocalTtsBridge.isCustomVoiceId(chosenId) && TurboLocalTtsBridge.hasCustomVoice(context, chosenId)) {
      return chosenId
    }
    return entries.firstOrNull { it.id == chosenId }?.id
      ?: entries.firstOrNull { it.id == defaultVoiceId(context) }?.id
      ?: entries.firstOrNull()?.id
      ?: defaultVoiceId(context)
  }

  fun selectedVoiceId(context: Context): String {
    if (!UserManagerCompat.isUserUnlocked(context)) {
      return defaultVoiceId(context)
    }
    return runCatching { prefs(context).getString(KEY_DEFAULT_VOICE, null) }
      .getOrNull()
      ?.takeIf { it.isNotBlank() }
      ?: defaultVoiceId(context)
  }

  fun setSelectedVoiceId(context: Context, voiceId: String) {
    if (!UserManagerCompat.isUserUnlocked(context)) return
    runCatching { prefs(context).edit().putString(KEY_DEFAULT_VOICE, voiceId).apply() }
  }

  @Synchronized
  @Throws(IOException::class)
  fun validateName(context: Context, name: String, ignoreVoiceId: String? = null) {
    if (name.isEmpty() || name.length > 60 || name.any { Character.isISOControl(it) }) {
      throw IOException("Hãy nhập tên giọng từ 1 đến 60 ký tự.")
    }
    for (entry in allEntries(context)) {
      if (ignoreVoiceId != null && entry.isCloned && entry.id == ignoreVoiceId) {
        continue
      }
      if (entry.id.equals(name, ignoreCase = true) || entry.label.equals(name, ignoreCase = true)) {
        throw IOException("Tên giọng này đã được dùng.")
      }
    }
  }

  @Synchronized
  @Throws(IOException::class)
  fun saveClonedDraft(context: Context, draftId: String, name: String) {
    val trimmed = name.trim()
    validateName(context, trimmed)
    TurboLocalTtsBridge.saveClonedDraft(context, draftId, trimmed)
    setSelectedVoiceId(context, draftId)
  }

  @Synchronized
  @Throws(IOException::class)
  fun renameClonedVoice(context: Context, voiceId: String, newName: String) {
    val trimmed = newName.trim()
    validateName(context, trimmed, ignoreVoiceId = voiceId)
    TurboLocalTtsBridge.renameClonedVoice(context, voiceId, trimmed)
  }

  @Synchronized
  @Throws(IOException::class)
  fun deleteClonedVoice(context: Context, voiceId: String) {
    TurboLocalTtsBridge.deleteClonedVoice(context, voiceId)
    AiTtsEngine.forgetVoice(voiceId)
    if (selectedVoiceId(context) == voiceId) {
      setSelectedVoiceId(context, defaultVoiceId(context))
    }
  }

  @Synchronized
  @Throws(IOException::class)
  internal fun deleteSavedClones(context: Context, ids: Set<String>) {
    val saved = clonedVoices(context).map { it.id }.toSet()
    require(saved == ids && ids.all { TurboLocalTtsBridge.isCustomVoiceId(it) })
    for (id in ids) deleteClonedVoice(context, id)
  }

  @Synchronized
  @Throws(IOException::class)
  fun exportClonedVoiceJson(context: Context, voiceId: String): String =
    TurboLocalTtsBridge.exportClonedVoiceJson(context, voiceId)

  @Synchronized
  @Throws(IOException::class)
  fun exportAllClonedVoicesJson(context: Context): String =
    TurboLocalTtsBridge.exportAllClonedVoicesJson(context)

  @Synchronized
  @Throws(IOException::class)
  fun createPreviewDraftFromExportJson(context: Context, json: String): String =
    TurboLocalTtsBridge.createPreviewDraftFromExportJson(context, json)

  @Synchronized
  @Throws(IOException::class)
  fun importClonedVoicesJson(context: Context, json: String): vn.nghetruyen.app.audio.localtts.ClonedVoiceImportResult {
    val reserved = builtInVoices(context).flatMap { listOf(it.id, it.label) }.toSet()
    val result = TurboLocalTtsBridge.importClonedVoicesJson(context, json, reservedNames = reserved)
    val currentSelected = selectedVoiceId(context)
    result.replacedIds[currentSelected]?.let { replacementId ->
      setSelectedVoiceId(context, replacementId)
    }
    for (voiceId in result.affectedIds) {
      AiTtsEngine.forgetVoice(voiceId)
    }
    return result
  }
}
