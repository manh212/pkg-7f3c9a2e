package com.google.android.accessibility.talkback.aitts

import android.content.Context
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.InternalDongLaoTts
import com.google.android.accessibility.utils.output.VoiceProfiles
import com.google.android.accessibility.utils.output.VoiceSwitching
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.CRC32
import org.json.JSONObject

internal class DongLaoLibrary(private val root: File) {
  private val idPattern = Regex("dc-[a-f0-9]{32}")

  private fun file(id: String): File {
    require(id.matches(idPattern))
    return File(root, id)
  }

  private fun checksum(data: FloatArray, tuned: Boolean): Long {
    val crc = CRC32()
    if (tuned) crc.update(2)
    for (sample in data) {
      val bits = sample.toBits()
      for (shift in 0..24 step 8) crc.update(bits ushr shift)
    }
    return crc.value
  }

  fun read(id: String): Pair<String, FloatArray> = load(id).let { it.first to it.second.values }

  fun load(id: String): Pair<String, DongLaoPrompt> {
    val source = file(id)
    require(source.length() in 1L..22000L)
    return DataInputStream(source.inputStream().buffered()).use { input ->
      val version = input.readInt()
      require(version in 1..2)
      val tuned = version == 2
      val name = input.readUTF()
      val frames = input.readInt()
      require(frames in 1..80)
      val values = FloatArray(frames * 64) { input.readFloat() }
      require(values.all { it.isFinite() } && input.readLong() == checksum(values, tuned) && input.read() == -1)
      name to DongLaoPrompt(values, tuned)
    }
  }

  fun write(id: String, name: String, data: FloatArray, tuned: Boolean = false) {
    val destination = file(id)
    require(data.size in 64..5120 && data.size % 64 == 0 && data.all { it.isFinite() } && data.any { it != 0f })
    require(name.isNotBlank() && name.length <= 60)
    root.mkdirs()
    val temp = File.createTempFile("draft", ".tmp", root)
    try {
      DataOutputStream(temp.outputStream().buffered()).use { output ->
        output.writeInt(if (tuned) 2 else 1)
        output.writeUTF(name)
        output.writeInt(data.size / 64)
        data.forEach { output.writeFloat(it) }
        output.writeLong(checksum(data, tuned))
      }
      check(temp.renameTo(destination))
    } finally {
      temp.delete()
    }
  }

  fun delete(id: String) = check(file(id).delete())

  fun list() = root.listFiles().orEmpty().filter { it.name.matches(idPattern) }
    .sortedByDescending { it.lastModified() }.mapNotNull { item ->
      runCatching { AiVoiceRegistry.VoiceEntry(item.name, read(item.name).first, true) }.getOrNull()
    }
}

object DongLaoVoices {
  private var entries: List<AiVoiceRegistry.VoiceEntry>? = null
  private val drafts = mutableMapOf<String, DongLaoPrompt>()
  @Volatile private var revision = 0L

  @JvmStatic fun revision() = revision
  @JvmStatic fun custom(id: String) = id.startsWith("dc-")

  private fun library(context: Context) = DongLaoLibrary(File(context.applicationContext.noBackupFilesDir, "donglao-clones-v1"))

  private fun changed() {
    entries = null
    revision++
  }

  @JvmStatic @Synchronized fun list(context: Context): List<AiVoiceRegistry.VoiceEntry> {
    if (!androidx.core.os.UserManagerCompat.isUserUnlocked(context)) return emptyList()
    return entries ?: library(context).list().also { entries = it }
  }

  @Synchronized internal fun draft(values: DongLaoPrompt): String {
    val id = "dc-" + UUID.randomUUID().toString().replace("-", "")
    drafts[id] = values
    return id
  }

  @Synchronized fun discard(id: String) {
    drafts.remove(id)
  }

  @JvmStatic @Synchronized fun prompt(context: Context, id: String): FloatArray =
    profile(context, id).values

  @Synchronized internal fun profile(context: Context, id: String): DongLaoPrompt =
    drafts[id] ?: library(context).load(id).second

  @Synchronized fun validate(context: Context, name: String, except: String? = null) {
    if (name.isBlank() || name.length > 60 || name.any { Character.isISOControl(it) }) {
      throw IOException("Hãy nhập tên giọng từ 1 đến 60 ký tự.")
    }
    val presets = context.assets.open("donglao-beta/voices.json").bufferedReader().use {
      JSONObject(it.readText()).getJSONArray("voices")
    }
    if ((0 until presets.length()).any { presets.getJSONObject(it).getString("name").equals(name, true) } ||
      list(context).any { it.id != except && it.label.equals(name, true) }) {
      throw IOException("Tên giọng này đã được dùng.")
    }
  }

  @Synchronized fun save(context: Context, id: String, name: String, rename: Boolean = false) {
    check(com.google.android.accessibility.talkback.update.Updater.isDevBuildsEnabled(context))
    validate(context, name, if (rename) id else null)
    val store = library(context)
    val prompt = if (rename) store.load(id).second else requireNotNull(drafts[id])
    store.write(id, name, prompt.values, prompt.tuned)
    drafts.remove(id)
    changed()
  }

  fun delete(context: Context, id: String) {
    check(InternalDongLaoTts.allowed(context))
    synchronized(this) {
      library(context).delete(id)
      changed()
    }
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val editor = prefs.edit()
    val key = VoiceSwitching.selectedKey(InternalDongLaoTts.ENGINE_ID)
    if (prefs.getString(key, "") == id) editor.remove(key)
    for (profile in VoiceProfiles.ids(prefs)) {
      val value = VoiceProfiles.read(prefs, profile)
      if (InternalDongLaoTts.isEngine(value.engine()) && value.voice() == id) {
        editor.putString(VoiceProfiles.key(profile, VoiceProfiles.VOICE), "")
      }
    }
    editor.apply()
  }
}
