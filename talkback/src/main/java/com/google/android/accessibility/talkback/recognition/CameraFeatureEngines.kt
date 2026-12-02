package com.google.android.accessibility.talkback.recognition

import android.content.Context
import android.graphics.Bitmap
import java.io.Closeable

interface CurrencyReaderPlugin : Closeable {
  fun detect(bitmap: Bitmap): CurrencyPrediction?
}

interface LiveColorPlugin {
  fun detect(context: Context, bitmap: Bitmap): ColorSample?
}

interface LiveLightPlugin {
  fun playForLux(lux: Float, nowMs: Long)
  fun reset()
}

interface DocumentLabelPlugin {
  fun formatDocumentSpeech(rawText: String, maxLength: Int): String
}

interface LivePromptPlugin {
  fun instruction(): String
  fun question(): String
}

interface LotteryPlugin {
  val prompt: String
  fun parse(raw: String): LotteryRecognitionOutcome
  fun checkOnline(ticket: ParsedLotteryTicket): LotteryCheckResult
}
