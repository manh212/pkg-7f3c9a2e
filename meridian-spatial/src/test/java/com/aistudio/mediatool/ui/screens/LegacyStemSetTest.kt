package com.aistudio.mediatool.ui.screens

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.*

class LegacyStemSetTest {
    @org.junit.Test fun preserveFourStereoTracks() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("legacy-ui-test").toFile()
        try {
            val song = File(root, "nhạc test.ogg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val names = listOf("vocals", "drums", "bass", "other")
            val raw = ByteArray(131_080) { (it % 241).toByte() }
            check(LegacyStemSet.find(root,"sc://id") == null)
            check(LegacyStemSet.find(root,"yt://id") == null)
            check(LegacyStemSet.find(root,"https://example.invalid/a.mp3") == null)
            for (p in listOf(song.absolutePath,"content://example/synthetic.mp3")) {
                val key = if (p.startsWith("content:")) p else "${song.absolutePath}|${song.length()}|${song.lastModified()}"
                val id = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(Locale.US,it.toInt() and 255) }
                val dir=File(root,"meridian_music_stems/$id").apply{check(mkdirs())}
                val pcm=names.mapIndexed { i,n -> File(dir,"$n.pcm").apply { writeBytes(raw.clone().also{it[0]=i.toByte()}) } }
                val ready = File(dir,".ready")
                check(LegacyStemSet.find(root,p)==null)
                ready.writeText("ok")
                val set=checkNotNull(LegacyStemSet.find(root,p))
                val wav=set.wrapCopies(File(root, "wav-$id"))
                check(wav.size==4)
                for(i in 0..3) {
                    val bytes=wav[i].readBytes()
                    val bb=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                    check(bb.getInt(4)==bytes.size-8 && bb.getInt(40)==raw.size)
                    check(bb.getInt(24)==48000 && bb.getInt(28)==384000)
                    check(bb.getShort(20).toInt()==3 && bb.getShort(22).toInt()==2)
                    check(bb.getShort(34).toInt()==32 && bb.getShort(32).toInt()==8)
                    check(bytes.copyOfRange(44,bytes.size).contentEquals(pcm[i].readBytes()))
                }
                pcm[1].appendBytes(byteArrayOf(0))
                check(LegacyStemSet.find(root,p)==null)
                check(runCatching { set.wrapCopies(File(root,"short-$id")) }.isFailure)
                check(ready.readText()=="ok")
                check(pcm[1].length()==131081L)
                pcm[1].delete()
                check(LegacyStemSet.find(root,p)==null)
            }
            println("PASS: local & content, remote excluded, incomplete / modified stems rejected, all 8 float32 WAV copies unchanged after header")
        } finally { root.deleteRecursively() }
    }
}
