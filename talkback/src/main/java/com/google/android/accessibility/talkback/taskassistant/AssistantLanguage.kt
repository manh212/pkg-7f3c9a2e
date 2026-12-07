package com.google.android.accessibility.talkback.taskassistant

import java.text.Normalizer
import java.util.Locale

object AssistantLanguage {
  @JvmStatic fun key(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFC).lowercase(Locale.ROOT)
      .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

  @JvmStatic fun usable(text: String): Boolean = text.isNotBlank() &&
    !Regex("<<[^>]*>>|<\\|[^>]*\\|>|\\[(?:unk|noise|silence)]", RegexOption.IGNORE_CASE).containsMatchIn(text) &&
    text.any(Char::isLetterOrDigit)

  @JvmStatic fun query(text: String): String = AssistantRuntimeBridge.optional<String>("AssistantLanguage", "query", text) ?: key(text)
  @JvmStatic fun pluginCommand(text: String): String = AssistantRuntimeBridge.optional<String>("AssistantLanguage", "pluginCommand", text) ?: text
  @JvmStatic fun informationQuestion(text: String): Boolean = AssistantRuntimeBridge.optional<Boolean>("AssistantLanguage", "informationQuestion", text) ?: false
  @JvmStatic fun affirmative(text: String): Boolean = AssistantRuntimeBridge.optional<Boolean>("AssistantLanguage", "affirmative", text) ?: false
  @JvmStatic fun negative(text: String): Boolean = AssistantRuntimeBridge.optional<Boolean>("AssistantLanguage", "negative", text) ?: false
  @JvmStatic fun aliases(text: String): Set<String> = AssistantRuntimeBridge.optional<Set<String>>("AssistantLanguage", "aliases", text) ?: setOf(key(text))
}
