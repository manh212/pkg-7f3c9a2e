package com.google.android.accessibility.utils.output

import java.io.File
import java.util.Random
import javax.crypto.KeyGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34])
class SpeechArchiveTest {
  @get:Rule val temp = TemporaryFolder()
  private val key = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
  private val group = SpeechArchive.digest("engine", "voice", "en", "rate")
  private val label = "A unique private label"
  private val id = SpeechArchive.digest(group, label)
  private val clip = SpeechArchive.Audio(ByteArray(8000) { (it / 2).toByte() }, 16000, 1, 2)

  @Test fun reopeningRetainsDataAndDoesNotCrossVoiceOrEngine() {
    val path = File(temp.root, "a.db")
    SpeechArchive.Bank(path, key).use { bank ->
      assertTrue(bank.played(id, group, label) { clip })
      assertFalse(bank.played(id, group, label) { error("Duplicated synthesis") })
    }
    assertFalse(String(path.readBytes(), Charsets.ISO_8859_1).contains(label))
    SpeechArchive.Bank(path, key).use { bank ->
      assertNull(bank.read(id, "other"))
      assertArrayEquals(clip.pcm, bank.read(id, group)!!.second.pcm)
    }
    SpeechArchive.Bank(File(temp.root, "b.db"), key).use { assertNull(it.read(id, group)) }
    val wrong = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
    SpeechArchive.Bank(path, wrong).use { assertNull(it.read(id, group)) }
  }

  @Test fun boundedStorageProtectsDailyLabelAndAdmitsRepeatedNewLabel() {
    var day = 1L
    val quota = 192L * 1024
    val file = File(temp.root, "limited.db")
    val random = Random(6)
    SpeechArchive.Bank(file, key, quota) { day }.use { bank ->
      repeat(8) {
        bank.played(id, group, label) { clip }
        day++
      }
      repeat(35) {
        val name = "item$it"
        val bytes = ByteArray(18000 + it * 20).also { random.nextBytes(it) }
        bank.played(SpeechArchive.digest(group, name), group, name) {
          SpeechArchive.Audio(bytes, 24000, 1, 2)
        }
      }
      val candidate = "repeat"
      val token = SpeechArchive.digest(group, candidate)
      val other = SpeechArchive.Audio(ByteArray(20000).also { random.nextBytes(it) }, 24000, 1, 2)
      repeat(3) {
        bank.played(token, group, candidate) { other }
        day++
      }
      assertEquals(id, bank.frequent(group, 1).single())
      assertArrayEquals(clip.pcm, bank.read(id, group)!!.second.pcm)
      assertArrayEquals(other.pcm, bank.read(token, group)!!.second.pcm)
      assertTrue(file.length() <= quota)
      assertTrue(bank.frequent(group, 40).size < 35)
    }
  }
}
