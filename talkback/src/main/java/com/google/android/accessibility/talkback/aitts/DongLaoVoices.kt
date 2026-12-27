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

  private fun checksum(data: FloatArray): Long {
    val crc = CRC32()
    for (sample in data) {
      val bits = sample.toBits()
      for (shift in 0..24 step 8) crc.update(bits ushr shift)
    }
    return crc.value
  }

  fun read(id: String): Pair<String, FloatArray> {
    val source = file(id)
    require(source.length() in 1L..22000L)
    return DataInputStream(source.inputStream().buffered()).use { input ->
      require(input.readInt() == 1)
      val name = input.readUTF()
      val frames = input.readInt()
      require(frames in 1..80)
      val values = FloatArray(frames * 64) { input.readFloat() }
      require(values.all { it.isFinite() } && input.readLong() == checksum(values) && input.read() == -1)
      name to values
    }
  }

  fun write(id: String, name: String, data: FloatArray) {
    val destination = file(id)
    require(data.size in 64..5120 && data.size % 64 == 0 && data.all { it.isFinite() } && data.any { it != 0f })
    require(name.isNotBlank() && name.length <= 60)
    root.mkdirs()
    val temp = File.createTempFile("draft", ".tmp", root)
    try {
      DataOutputStream(temp.outputStream().buffered()).use { output ->
        output.writeInt(1)
        output.writeUTF(name)
        output.writeInt(data.size / 64)
        data.forEach { output.writeFloat(it) }
        output.writeLong(checksum(data))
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
  private val drafts = mutableMapOf<String, FloatArray>()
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

  @Synchronized fun draft(values: FloatArray): String {
    val id = "dc-" + UUID.randomUUID().toString().replace("-", "")
    drafts[id] = values
    return id
  }

  @Synchronized fun discard(id: String) {
    drafts.remove(id)
  }

  @JvmStatic @Synchronized fun prompt(context: Context, id: String): FloatArray =
    drafts[id] ?: library(context).read(id).second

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
    store.write(id, name, if (rename) store.read(id).second else requireNotNull(drafts[id]))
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
