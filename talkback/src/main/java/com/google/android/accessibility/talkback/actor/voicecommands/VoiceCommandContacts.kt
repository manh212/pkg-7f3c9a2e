/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.actor.voicecommands

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Finds the phone numbers of contacts by the name said, for the call and message voice
 * commands. Called off the main thread: reading the contacts can take a while.
 *
 * Names are compared the way all voice command matching compares them: lowercased, without
 * punctuation, and on a diacritic-free form too, because speech recognizers do not always
 * return Vietnamese diacritics.
 */
object VoiceCommandContacts {
  private const val TAG = "VoiceCommandContacts"

  /** The most phone numbers read. */
  private const val MAX_ROWS = 10_000

  /** The most words of a contact's name tried at the start of a message. */
  private const val MAX_NAME_WORDS = 32

  /** A phone number of the contact [name]. */
  data class Number(
    val contactId: Long,
    val name: String,
    val number: String,
    val mobile: Boolean,
    val primary: Boolean,
  )

  /**
   * What looking for a contact found: the contact's [number], or the [names] of the contacts that
   * match equally well, or nothing.
   */
  class Found(val number: Number?, val names: List<String>)

  /** Whether contacts can be read. */
  @JvmStatic
  fun canRead(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.READ_CONTACTS) ==
      PackageManager.PERMISSION_GRANTED

  /** Whether [who] is a phone number rather than a name. */
  @JvmStatic
  fun isNumber(who: String): Boolean = Regex("^\\+?[\\d\\s().-]{3,}$").matches(who.trim())

  /** Reads every phone number in the contacts. */
  @JvmStatic
  fun numbers(context: Context): List<Number> {
    if (!canRead(context)) return emptyList()
    val numbers = mutableListOf<Number>()
    try {
      context.contentResolver
        .query(
          Phone.CONTENT_URI,
          arrayOf(
            Phone.CONTACT_ID,
            Phone.DISPLAY_NAME,
            Phone.NUMBER,
            Phone.TYPE,
            Phone.IS_SUPER_PRIMARY,
          ),
          null,
          null,
          null,
        )
        ?.use { cursor ->
          while (cursor.moveToNext() && numbers.size < MAX_ROWS) {
            val name = cursor.getString(1)?.trim().orEmpty()
            val number = cursor.getString(2)?.trim().orEmpty()
            if (name.isEmpty() || number.isEmpty()) continue
            numbers.add(
              Number(
                contactId = cursor.getLong(0),
                name = name,
                number = number,
                mobile = cursor.getInt(3) == Phone.TYPE_MOBILE,
                primary = cursor.getInt(4) != 0,
              )
            )
          }
        }
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Cannot read contacts: %s", e)
    }
    return numbers
  }

  /** Finds the contact named [who] in [numbers]. */
  @JvmStatic
  fun find(numbers: List<Number>, who: String): Found {
    val selection = who.split(" · ", limit = 2)
    if (selection.size == 2 && isNumber(selection[1])) {
      val selected = numbers.filter { plain(it.name) == plain(selection[0]) &&
        it.number.filter(Char::isDigit) == selection[1].filter(Char::isDigit) }
      return Found(preferred(selected), emptyList())
    }
    val query = plain(who)
    if (query.isEmpty()) return Found(null, emptyList())
    val scored =
      numbers.groupBy { it.contactId }.values.mapNotNull { contact ->
        val score = score(plain(contact.first().name), query)
        if (score > 0) score to contact else null
      }
    val best = scored.maxOfOrNull { it.first } ?: return Found(null, emptyList())
    val contacts = scored.filter { it.first == best }.map { it.second }
    val distinct = contacts.distinctBy { preferred(it)?.number?.filter(Char::isDigit) }
    if (distinct.size > 1) {
      val repeatedNames = distinct.groupingBy { plain(it.first().name) }.eachCount()
      return Found(null, distinct.map {
        val name = it.first().name
        if ((repeatedNames[plain(name)] ?: 0) > 1) "$name · ${preferred(it)?.number.orEmpty()}" else name
      }.sorted())
    }
    return Found(preferred(contacts.flatten()), emptyList())
  }

  /**
   * Finds the contact whose name starts [text], the longest name first. Returns the contact found
   * and the rest of [text], or null when no contact's name starts it.
   */
  @JvmStatic
  fun findAtStart(numbers: List<Number>, text: String): Pair<Found, String>? {
    val words = text.trim().split(Regex("\\s+"))
    val separator = words.indices.firstOrNull { index ->
      plain(words[index]) == "rang" || plain(words[index]) == "noi" && words.getOrNull(index + 1)?.let(::plain) == "dung"
    }
    if (separator != null) {
      val name = words.take(separator).joinToString(" ")
      val found = find(numbers, name)
      if (found.number == null && found.names.isEmpty()) return null
      return found to words.drop(separator).joinToString(" ")
    }
    val matches = mutableListOf<Pair<Found, String>>()
    for (count in minOf(words.size, MAX_NAME_WORDS) downTo 1) {
      val name = words.take(count).joinToString(" ")
      val found = find(numbers, name).takeIf { it.number != null || it.names.isNotEmpty() }
      if (found != null) {
        val exact = numbers.any { plain(it.name) == plain(name) }
        if (exact) matches += found to words.drop(count).joinToString(" ")
      }
    }
    if (matches.isEmpty()) return null
    if (matches.size == 1) return matches.single()
    val choices = matches.flatMap { match -> match.first.names.ifEmpty {
      match.first.number?.let { listOf("${it.name} · ${it.number}") }.orEmpty()
    } }.distinct()
    return Found(null, choices) to text
  }

  /**
   * The phone number at the start of [text], and the rest of [text], or null when it doesn't start
   * with one. The number is digits or Vietnamese digit words, in order, the longest run first.
   */
  @JvmStatic
  fun numberAtStart(text: String): Pair<String, String>? {
    val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    var best: Pair<String, String>? = null
    for (count in 1..words.size) {
      VoiceCommandPhoneNumbers.parseNumber(words.take(count).joinToString(" "))?.let { number ->
        best = number to words.drop(count).joinToString(" ")
      }
    }
    return best
  }

  @JvmStatic fun textAfterName(text: String, name: String): String {
    val words = text.trim().split(Regex("\\s+"))
    val count = name.trim().split(Regex("\\s+")).size
    return if (plain(words.take(count).joinToString(" ")) == plain(name)) words.drop(count).joinToString(" ") else ""
  }

  /** The number to use: the default one, else a mobile one, else the first. */
  private fun preferred(numbers: List<Number>): Number? =
    numbers.firstOrNull { it.primary } ?: numbers.firstOrNull { it.mobile } ?: numbers.firstOrNull()

  /**
   * How well [name] matches [query], both normalized: 3 for the whole name, 2 when the name starts
   * with it, 1 when a word of the name is it, 0 otherwise.
   */
  internal fun score(name: String, query: String): Int =
    when {
      name == query -> 3
      name.startsWith("$query ") -> 2
      (" $name ").contains(" $query ") -> 1
      else -> 0
    }

  private fun plain(text: String): String =
    VoiceCommandMatcher.stripDiacritics(VoiceCommandMatcher.normalize(text))
}
