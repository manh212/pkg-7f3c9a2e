package com.google.android.accessibility.talkback.dictation

import android.os.Messenger
import android.os.ParcelFileDescriptor
import java.io.File

data class SodaEngineFiles(
  val library: File,
  val libraryHash: String,
  val languagePack: File,
  val punctuationModel: File?,
  val punctuationVocab: File?,
  val maxSeconds: Int,
)

interface OfflineSodaPlugin : AutoCloseable {
  fun recognize(files: SodaEngineFiles, id: Int, audio: ParcelFileDescriptor, reply: Messenger)
}
