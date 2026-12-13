package com.google.android.accessibility.talkback.monitor

import java.util.ArrayDeque

object MonitorHistory {
  private const val MAX_ITEMS = 100
  private val NUMBER_PATTERN = Regex("\\b(?:\\+?84|0)[\\d\\s.-]{8,12}\\d\\b|\\b\\d{4,12}\\b")

  data class Entry(
    val text: String,
    val packageName: String,
    val timestampMillis: Long,
    val vip: Boolean = false,
  )

  private val lock = Any()
  private val items = ArrayDeque<Entry>(MAX_ITEMS)

  fun record(text: String, packageName: String, vip: Boolean = false) {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return
    synchronized(lock) {
      if (items.size >= MAX_ITEMS) items.removeFirst()
      items.addLast(Entry(trimmed, packageName, System.currentTimeMillis(), vip))
    }
  }

  fun entries(): List<Entry> =
    synchronized(lock) {
      items.toList().asReversed()
    }

  @JvmStatic
  fun recentTexts(count: Int): List<String> =
    synchronized(lock) {
      val safeCount = count.coerceIn(1, MAX_ITEMS)
      items.toList().asReversed().take(safeCount).map { it.text }
    }

  fun clear() {
    synchronized(lock) {
      items.clear()
    }
  }

  fun extractNumbers(text: String): List<String> =
    NUMBER_PATTERN.findAll(text)
      .map { it.value.replace(Regex("[\\s.-]"), "") }
      .filter { it.length >= 4 }
      .distinct()
      .toList()

  fun spellByCharacters(text: String): String =
    text.trim().toCharArray().joinToString(" ")
}
