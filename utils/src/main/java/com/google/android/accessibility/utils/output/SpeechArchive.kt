package com.google.android.accessibility.utils.output

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.UserManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.sqrt

class SpeechArchive(
  context: Context,
  private val engine: String,
  private val scope: String,
) {
  private val app = context.applicationContext
  private val group by lazy { digest(engine, scope) }
  private val store by lazy { digest(engine) }
  private var warmed = false
  init {
    prepare(app)
  }

  class Audio(
    val pcm: ByteArray,
    val rate: Int,
    val channels: Int,
    val encoding: Int,
    val leading: Int = 0,
    val trailing: Int = 0,
    val backend: String = "",
  )

  fun restore(label: String, active: () -> Boolean, accept: (String, Audio) -> Unit) {
    if (label.length !in 2..96) return
    enqueue {
      if (!active() || (warmed && !labels.contains(label))) return@enqueue
      val bank = bank(app, store) ?: return@enqueue
      fun load(id: String) {
        if (!active()) return
        val entry = bank.read(id, group) ?: return
        if (active() && labels.contains(entry.first)) {
          accept(entry.first, entry.second)
          reads.incrementAndGet()
        }
      }
      val key = digest(group, label)
      if (labels.contains(label)) load(key)
      if (!warmed && active()) {
        warmed = true
        val best = bank.frequent(group, 12)
        for (id in best) {
          if (!active()) break
          if (id != key) enqueue { if (active() && banks[store] === bank) load(id) }
        }
      }
    }
  }

  fun played(label: String, audio: () -> Audio?) {
    if (label.length !in 2..96) return
    enqueue {
      if (!labels.contains(label)) return@enqueue
      val bank = bank(app, store) ?: return@enqueue
      val key = digest(group, label)
      if (bank.played(key, group, label, audio)) writes.incrementAndGet()
    }
  }

  companion object {
    internal const val LIMIT = 100_000_000L
    private val reads = AtomicLong()
    private val writes = AtomicLong()
    private val errors = AtomicLong()
    private val skipped = AtomicLong()
    private val banks = LinkedHashMap<String, Bank>(4, 0.75f, true)
    private val worker = ThreadPoolExecutor(
      1, 1, 15L, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(24),
      java.util.concurrent.ThreadFactory { runnable ->
        Thread(runnable, "Meridian speech storage").apply { priority = Thread.MIN_PRIORITY }
      },
      java.util.concurrent.RejectedExecutionHandler { _, _ -> skipped.incrementAndGet() },
    ).apply { allowCoreThreadTimeOut(true) }

    @JvmStatic fun summary(): String =
      "Saved speech: restored=${reads.get()}, stored=${writes.get()}, skipped=${skipped.get()}, errors=${errors.get()}"

    private fun enqueue(work: () -> Unit) {
      worker.execute {
        try {
          work()
        } catch (_: Exception) {
          errors.incrementAndGet()
        }
      }
    }

    @Volatile private var labels = SafeSpeechLabels(emptyList())
    @Volatile private var labelsLoaded = false

    fun prepare(context: Context) {
      if (labelsLoaded) return
      val app = context.applicationContext
      enqueue {
        if (!labelsLoaded) {
          labels = SafeSpeechLabels(app.assets.open("meridian_speech_labels.txt").bufferedReader().use { it.readLines() })
          labelsLoaded = true
        }
      }
    }

    fun eligible(text: String): Boolean = text.length in 2..96 && labels.contains(text)

    private fun bank(context: Context, name: String): Bank? {
      banks[name]?.let { return it }
      if (context.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return null
      if (context.isDeviceProtectedStorage) return null
      val dir = File(context.noBackupFilesDir, "speech-v1")
      if (!dir.isDirectory && !dir.mkdirs()) return null
      if (banks.size >= 3) banks.remove(banks.keys.first())?.close()
      val bank = Bank(File(dir, "$name.db"), deviceKey())
      banks[name] = bank
      return bank
    }

    private fun deviceKey(): SecretKey {
      val alias = "meridian.speech.v1"
      val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
      (store.getKey(alias, null) as? SecretKey)?.let { return it }
      val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
      generator.init(
        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
          .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
          .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
          .setKeySize(256).build()
      )
      return generator.generateKey()
    }

    fun identity(vararg fields: String): String = fields.joinToString("") { "${it.length}:$it" }

    internal fun digest(vararg fields: String): String {
      val digest = MessageDigest.getInstance("SHA-256").digest(identity(*fields).toByteArray())
      val hex = "0123456789abcdef"
      return buildString(64) {
        for (byte in digest) {
          append(hex[(byte.toInt() ushr 4) and 15])
          append(hex[byte.toInt() and 15])
        }
      }
    }
  }

  internal class Bank(
    file: File,
    private val key: SecretKey,
    private val budget: Long = LIMIT,
    private val today: () -> Long = { System.currentTimeMillis() / 86400000L },
  ) : java.io.Closeable {
    private val db = SQLiteDatabase.openOrCreateDatabase(file, null)
    private var day = today()
    private val charged = HashMap<String, Int>()
    private val waiting = LinkedHashMap<String, Usage>(256, 0.75f, true)

    init {
      try {
        db.setMaximumSize(budget / db.pageSize * db.pageSize)
        db.execSQL("CREATE TABLE IF NOT EXISTS speech(id TEXT PRIMARY KEY, family TEXT, day INTEGER, days INTEGER, uses INTEGER, daily INTEGER, cost INTEGER, data BLOB)")
        db.execSQL("CREATE INDEX IF NOT EXISTS family_idx ON speech(family)")
      } catch (failure: Exception) {
        db.close()
        throw failure
      }
    }

    override fun close() = db.close()

    private fun open(id: String, bytes: ByteArray): Pair<String, Audio> {
      require(bytes.size in 29..2_100_000)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
      cipher.updateAAD(id.toByteArray())
      return Format.unpack(cipher.doFinal(bytes, 12, bytes.size - 12))
    }

    private fun seal(id: String, label: String, audio: Audio): ByteArray {
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.ENCRYPT_MODE, key)
      cipher.updateAAD(id.toByteArray())
      require(cipher.iv.size == 12)
      return cipher.iv + cipher.doFinal(Format.pack(label, audio))
    }

    fun read(id: String, group: String): Pair<String, Audio>? {
      val bytes = db.rawQuery("SELECT data FROM speech WHERE id=? AND family=?", arrayOf(id, group)).use {
        if (!it.moveToFirst()) return null
        it.getBlob(0)
      }
      return try {
        open(id, bytes).also { require(digest(group, it.first) == id) }
      } catch (_: Exception) {
        errors.incrementAndGet()
        db.delete("speech", "id=?", arrayOf(id))
        charged.remove(id)
        null
      }
    }

    private fun ranking(group: String? = null): List<Pair<String, Double>> {
      val now = today()
      val ranks = ArrayList<Pair<String, Double>>()
      val filter = if (group == null) "" else " WHERE family=?"
      db.rawQuery("SELECT id,day,days,uses,daily,cost FROM speech$filter", group?.let { arrayOf(it) }).use {
        while (it.moveToNext()) {
          val stats = Usage(it.getLong(1), it.getInt(2), it.getInt(3), it.getInt(4))
          ranks.add(it.getString(0) to stats.score(now, it.getInt(5)))
        }
      }
      return ranks.sortedByDescending { it.second }
    }

    fun frequent(group: String, count: Int): List<String> =
      ranking(group).take(count).map { it.first }

    private fun free(): Long {
      val spare = db.rawQuery("PRAGMA freelist_count", null).use {
        it.moveToFirst()
        it.getLong(0)
      }
      val pages = db.rawQuery("PRAGMA page_count", null).use {
        it.moveToFirst()
        it.getLong(0)
      }
      return budget - (pages - spare) * db.pageSize
    }

    fun played(id: String, group: String, label: String, source: () -> Audio?): Boolean {
      val now = today()
      if (now != day) {
        day = now
        charged.clear()
      }
      if ((charged[id] ?: 0) >= 8) return false
      val old = db.rawQuery("SELECT day,days,uses,daily FROM speech WHERE id=?", arrayOf(id)).use {
        if (it.moveToFirst()) Usage(it.getLong(0), it.getInt(1), it.getInt(2), it.getInt(3)) else null
      }
      val stats = (old ?: waiting[id] ?: Usage(now)).played(now)
      if (old != null) {
        if (stats != old) db.execSQL("UPDATE speech SET day=?,days=?,uses=?,daily=? WHERE id=?",
          arrayOf<Any>(stats.day, stats.days, stats.uses, stats.daily, id))
        charged[id] = stats.daily
        return false
      }
      waiting[id] = stats
      if (waiting.size > 1024) waiting.remove(waiting.keys.first())
      val audio = source() ?: return false
      if (audio.pcm.isEmpty() || audio.pcm.size > 1_900_000) return false
      val blob = seal(id, label, audio)
      val page = db.pageSize
      val need = blob.size + 6L * page
      if (need > budget) return false
      val victims = if (free() >= need) emptyList() else ranking().asReversed()
      db.beginTransaction()
      try {
        val score = stats.score(now, blob.size)
        for ((victim, oldScore) in victims) {
          if (free() >= need) break
          if (oldScore >= score) return false
          db.delete("speech", "id=?", arrayOf(victim))
          charged.remove(victim)
        }
        if (free() < need) return false
        db.execSQL("INSERT INTO speech VALUES(?,?,?,?,?,?,?,?)",
          arrayOf<Any>(id, group, stats.day, stats.days, stats.uses, stats.daily, blob.size, blob))
        db.setTransactionSuccessful()
      } finally {
        db.endTransaction()
      }
      waiting.remove(id)
      charged[id] = stats.daily
      return true
    }
  }

  internal data class Usage(val day: Long, val days: Int = 0, val uses: Int = 0, val daily: Int = 0) {
    private fun age(now: Long) = (now - day).coerceIn(0L, 30L).toInt()

    fun played(now: Long): Usage {
      val age = age(now)
      val hits = if (age == 0) daily else 0
      if (hits >= 8) return this
      val recent = ((days shl age) or 1) and 0x3fffffff
      return Usage(now, recent, minOf(240, (uses ushr (age / 7)) + 1), hits + 1)
    }

    fun score(now: Long, size: Int): Double {
      val age = age(now)
      val activeDays = Integer.bitCount((days shl age) and 0x3fffffff)
      return (activeDays * 12.0 + (uses ushr (age / 7))) / sqrt(maxOf(1024, size).toDouble())
    }
  }

  internal object Format {
    fun pack(label: String, audio: Audio): ByteArray {
      val result = ByteArrayOutputStream()
      DataOutputStream(result).use { out ->
        out.writeInt(1)
        out.writeUTF(label)
        out.writeInt(audio.rate)
        out.writeInt(audio.channels)
        out.writeInt(audio.encoding)
        out.writeInt(audio.leading)
        out.writeInt(audio.trailing)
        out.writeUTF(audio.backend)
        out.writeInt(audio.pcm.size)
        if (audio.encoding == 2 && audio.rate in 8000..192000) {
          out.writeByte(1)
          out.write(SpeechFlac.encode(audio.pcm, audio.rate, audio.channels))
        } else {
          out.writeByte(2)
          DeflaterOutputStream(out).use { it.write(audio.pcm) }
        }
      }
      return result.toByteArray()
    }

    fun unpack(bytes: ByteArray): Pair<String, Audio> {
      val input = DataInputStream(ByteArrayInputStream(bytes))
      require(input.readInt() == 1)
      val text = input.readUTF()
      val rate = input.readInt()
      val channels = input.readInt()
      val encoding = input.readInt()
      val leading = input.readInt()
      val trailing = input.readInt()
      val backend = input.readUTF()
      val size = input.readInt()
      require(size in 1..1_900_000 && channels in 1..2 && rate in 1..384000)
      val pcm = when (input.readUnsignedByte()) {
        1 -> SpeechFlac.decode(input.readBytes(), rate, channels, size)
        2 -> ByteArray(size).also {
          DataInputStream(InflaterInputStream(input)).use { stream ->
            stream.readFully(it)
            require(stream.read() == -1)
          }
        }
        else -> error("Unknown audio storage format")
      }
      return text to Audio(pcm, rate, channels, encoding, leading, trailing, backend)
    }
  }
}

internal class SafeSpeechLabels(labels: List<String>) {
  private val allowed = labels.map { it.trim().lowercase() }.filter { it.length in 2..80 }.toSet()
  private val roles = setOf("nút", "nút bấm", "hộp kiểm", "công tắc", "tiêu đề", "thẻ", "button", "checkbox", "switch", "tab")

  fun contains(label: String): Boolean {
    val text = label.trim().trimEnd('.', ',', ':').lowercase()
    if (text in allowed) return true
    val base = text.substringBeforeLast(", ")
    return base != text && base in allowed && text.substringAfterLast(", ") in roles
  }
}
