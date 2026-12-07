package com.google.android.accessibility.talkback.assistantvoice

internal object AssistantSpeechChunks {
  fun produce(sentences: List<String>, current: () -> Boolean,
    synthesize: (String) -> ShortArray?, emit: (ShortArray) -> Unit): Boolean {
    for (sentence in sentences) {
      if (!current()) return false
      val pcm = synthesize(sentence)
      check(pcm != null && pcm.isNotEmpty()) { "Không tổng hợp được một đoạn giọng nói" }
      if (!current()) return false
      emit(pcm)
    }
    return true
  }
}
