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

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.google.android.accessibility.talkback.R

/**
 * Reads a spoken message command — "nhắn tin", "nhắn cho An", "nhắn cho An rằng mai đi học nhé",
 * "gửi mô tả màn hình cho An qua Zalo" — and opens the messaging app for it.
 *
 * Supports SMS, Zalo, Messenger, and WhatsApp. When no app is named in the command, the caller
 * can let the user pick from all installed messaging platforms.
 */
object VoiceCommandMessages {

  /** The messaging/calling platform. */
  enum class App {
    SMS,
    WHATSAPP,
    ZALO,
    MESSENGER,
    TELEGRAM,
  }

  /** The keyword phrases of every language listened for, normalized without diacritics. */
  class Keywords
  @JvmOverloads
  constructor(
    messagePrefixes: List<String>,
    describeScreenPrefixes: List<String>,
    describeImagePrefixes: List<String>,
    appConnectors: List<String>,
    zaloNames: List<String>,
    whatsappNames: List<String>,
    smsNames: List<String>,
    textSeparators: List<String>,
    messengerNames: List<String> = listOf("messenger"),
    telegramNames: List<String> = listOf("telegram", "te le gram"),
  ) {
    val messagePrefixTokens: List<List<String>> = tokenSets(messagePrefixes)
    val messagePrefixAccentedTokens: List<List<String>> = accentedTokenSets(messagePrefixes)
    val describeScreenPrefixTokens: List<List<String>> = tokenSets(describeScreenPrefixes)
    val describeScreenPrefixAccentedTokens: List<List<String>> = accentedTokenSets(describeScreenPrefixes)
    val describeImagePrefixTokens: List<List<String>> = tokenSets(describeImagePrefixes)
    val describeImagePrefixAccentedTokens: List<List<String>> = accentedTokenSets(describeImagePrefixes)
    val appConnectorTokens: Set<String> =
      appConnectors.map { plain(it) }.filter { it.isNotEmpty() }.toSet()
    val zaloTokens: List<List<String>> = tokenSets(zaloNames)
    val whatsappTokens: List<List<String>> = tokenSets(whatsappNames)
    val smsTokens: List<List<String>> = tokenSets(smsNames)
    val messengerTokens: List<List<String>> = tokenSets(messengerNames)
    val telegramTokens: List<List<String>> = tokenSets(telegramNames)
    val separatorTokens: Set<String> =
      textSeparators.map { plain(it) }.filter { it.isNotEmpty() }.toSet()

    companion object {
      @JvmStatic
      fun from(context: Context): Keywords =
        Keywords(
          phrases(context, R.string.voice_message_prefixes),
          phrases(context, R.string.voice_message_describe_screen_prefixes),
          phrases(context, R.string.voice_message_describe_image_prefixes),
          phrases(context, R.string.voice_message_app_connectors),
          phrases(context, R.string.voice_message_app_zalo),
          phrases(context, R.string.voice_message_app_whatsapp),
          phrases(context, R.string.voice_message_app_sms),
          phrases(context, R.string.voice_message_text_separator),
          phrases(context, R.string.voice_message_app_messenger),
        )

      /** The resource's keyword list, or the user's own phrasings when they replaced it. */
      private fun phrases(context: Context, resId: Int): List<String> =
        VoiceCommandSpeechOverrides.forResource(context, resId)
          ?: VoiceCommandBilingual.list(context, resId)
    }
  }

  /**
   * What a message command asks for: the app, or null when the user has not chosen one yet; the
   * recipient and the text together in [whoAndText] (or null when the user only said "nhắn tin"
   * and needs to be asked who to message); and, for a description send, which description.
   */
  class Request(val app: App?, val whoAndText: String?, val describeScreen: Boolean?)

  private const val WHATSAPP = "com.whatsapp"
  private const val WHATSAPP_BUSINESS = "com.whatsapp.w4b"
  private const val ZALO = "com.zing.zalo"
  private const val MESSENGER = "com.facebook.orca"
  private const val MESSENGER_LITE = "com.facebook.mlite"
  private const val TELEGRAM = "org.telegram.messenger"
  private const val TELEGRAM_X = "org.thunderdog.challegram"

  private const val CHO_TOKEN = "cho"

  /**
   * What [command] asks about messaging, or null when it starts with no message phrase. When the
   * user says only the message prefix (e.g. "nhắn tin" or "nhắn tin qua Zalo"), returns a
   * [Request] with `whoAndText = null` so Meridian asks who to message.
   */
  @JvmStatic
  fun parseCommand(command: String, keywords: Keywords): Request? {
    val tokenized = Tokenized(command)
    if (tokenized.plain.isEmpty()) return null
    val hasDiacritics = tokenized.hasDiacritics
    // A description send first: its phrases start with "gửi" too.
    for ((accentedPrefixes, plainPrefixes, screen) in
      listOf(
        Triple(keywords.describeScreenPrefixAccentedTokens, keywords.describeScreenPrefixTokens, true),
        Triple(keywords.describeImagePrefixAccentedTokens, keywords.describeImagePrefixTokens, false),
      )) {
      val used =
        if (hasDiacritics) matchPrefix(tokenized.accented, accentedPrefixes)
        else matchPrefix(tokenized.plain, plainPrefixes)
      if (used == null) continue
      var index = used
      val (app, afterApp) = appAfter(tokenized.plain, index, keywords)
      index = afterApp
      index = dropCho(tokenized.plain, index)
      val rest = tokenized.textFrom(index)
      if (rest.isBlank()) return Request(app, null, screen)
      val (trailingApp, recipient) = trailingApp(rest, keywords)
      if (recipient.isBlank()) return Request(app ?: trailingApp, null, screen)
      return Request(app ?: trailingApp, recipient, screen)
    }
    val used =
      (if (hasDiacritics) matchPrefix(tokenized.accented, keywords.messagePrefixAccentedTokens)
      else matchPrefix(tokenized.plain, keywords.messagePrefixTokens)) ?: return null
    var index = used
    val (app, afterApp) = appAfter(tokenized.plain, index, keywords)
    index = afterApp
    index = dropCho(tokenized.plain, index)
    val rest = tokenized.textFrom(index)
    if (rest.isBlank()) return Request(app, null, null)
    return Request(app, rest, null)
  }

  /**
   * The app named at the start of [text] — "qua Zalo ..." — and the rest of [text], or null
   * and [text] when it names none.
   */
  @JvmStatic
  fun leadingApp(text: String, keywords: Keywords): Pair<App?, String> {
    val tokenized = Tokenized(text)
    val (app, used) = appAfter(tokenized.plain, 0, keywords)
    if (app == null) return null to text
    return app to tokenized.textFrom(used)
  }

  /**
   * Public wrapper for extracting a trailing platform phrase ("... qua Zalo", "... qua Messenger")
   * from [text], returning the detected [App] and the remaining text.
   */
  @JvmStatic
  fun extractTrailingApp(text: String, keywords: Keywords): Pair<App?, String> =
    trailingApp(text, keywords)

  /** [text] without a leading separator word — "rằng" — between the recipient and the text. */
  @JvmStatic
  fun dropTextSeparator(text: String, keywords: Keywords): String {
    val tokenized = Tokenized(text)
    val used = matchPrefix(tokenized.plain, keywords.separatorTokens.map { it.split(' ') })
    if (used != null) return tokenized.textFrom(used)
    return text
  }

  /** Whether [app] is available on this device. SMS is always available. */
  @JvmStatic
  fun isAppInstalled(context: Context, app: App): Boolean =
    when (app) {
      App.SMS -> true
      App.ZALO -> installed(context, ZALO) != null
      App.MESSENGER -> installed(context, MESSENGER) != null || installed(context, MESSENGER_LITE) != null
      App.WHATSAPP -> installed(context, WHATSAPP) != null || installed(context, WHATSAPP_BUSINESS) != null
      App.TELEGRAM -> installed(context, TELEGRAM) != null || installed(context, TELEGRAM_X) != null
    }

  /** All messaging platforms installed on this device, in preferred user-facing order. */
  @JvmStatic
  fun availableMessageApps(context: Context): List<App> = buildList {
    add(App.SMS)
    if (isAppInstalled(context, App.ZALO)) add(App.ZALO)
    if (isAppInstalled(context, App.MESSENGER)) add(App.MESSENGER)
    if (isAppInstalled(context, App.WHATSAPP)) add(App.WHATSAPP)
    if (isAppInstalled(context, App.TELEGRAM)) add(App.TELEGRAM)
  }

  /** User-facing display name for [app]. */
  @JvmStatic
  fun displayName(context: Context, app: App): String =
    when (app) {
      App.SMS -> context.getString(R.string.voice_platform_sms)
      App.ZALO -> "Zalo"
      App.MESSENGER -> "Messenger"
      App.WHATSAPP -> "WhatsApp"
      App.TELEGRAM -> "Telegram"
    }

  /**
   * Intents that open [app] to call [number] (used by the call platform chooser for Zalo,
   * Messenger, and WhatsApp).
   */
  @JvmStatic
  fun callIntentsFor(context: Context, app: App, number: String): List<Intent> =
    when (app) {
      App.ZALO -> {
        if (installed(context, ZALO) == null) emptyList()
        else {
          val digits = internationalDigits(number)
          listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("zalo://qr/p/$digits")).setPackage(ZALO),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://zalo.me/$digits")),
          )
        }
      }
      App.WHATSAPP -> {
        val pkg = installed(context, WHATSAPP) ?: installed(context, WHATSAPP_BUSINESS)
        if (pkg == null) emptyList()
        else {
          val phone = internationalDigits(number)
          listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$phone"))
              .setPackage(pkg)
          )
        }
      }
      App.MESSENGER -> {
        val pkg = installed(context, MESSENGER) ?: installed(context, MESSENGER_LITE)
        if (pkg == null) emptyList()
        else listOfNotNull(context.packageManager.getLaunchIntentForPackage(pkg))
      }
      App.SMS -> emptyList()
      App.TELEGRAM -> telegramIntents(context, number, "")
    }

  /**
   * The intents that open the chat for [app] with [number] and [text], in the order to try
   * them. Empty when the app isn't installed.
   */
  @JvmStatic
  fun intentsFor(context: Context, app: App, number: String, text: String): List<Intent> =
    when (app) {
      App.SMS ->
        listOf(
          Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null))
            .putExtra("sms_body", text)
        )
      App.WHATSAPP -> {
        val pkg = installed(context, WHATSAPP) ?: installed(context, WHATSAPP_BUSINESS)
        if (pkg == null) {
          emptyList()
        } else {
          val phone = internationalDigits(number)
          listOf(
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse(
                  "https://api.whatsapp.com/send?phone=$phone&text=" + Uri.encode(text)
                ),
              )
              .setPackage(pkg)
          )
        }
      }
      App.ZALO -> {
        if (installed(context, ZALO) == null) {
          emptyList()
        } else {
          val digits = internationalDigits(number)
          listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("zalo://qr/p/$digits")).setPackage(ZALO),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://zalo.me/$digits")),
          )
        }
      }
      App.MESSENGER -> {
        val pkg = installed(context, MESSENGER) ?: installed(context, MESSENGER_LITE)
        if (pkg == null) {
          emptyList()
        } else {
          listOfNotNull(context.packageManager.getLaunchIntentForPackage(pkg))
        }
      }
      App.TELEGRAM -> telegramIntents(context, number, text)
    }

  private fun telegramIntents(context: Context, number: String, text: String): List<Intent> {
    val pkg = installed(context, TELEGRAM) ?: installed(context, TELEGRAM_X) ?: return emptyList()
    val phone = internationalDigits(number)
    return listOf(Intent(Intent.ACTION_VIEW,
      Uri.parse("tg://resolve?phone=$phone&text=${Uri.encode(text)}")).setPackage(pkg))
  }

  /** Whether the text has to be typed into the app's message box after it opens: Zalo only. */
  @JvmStatic fun needsTyping(app: App): Boolean = app == App.ZALO

  /**
   * [number] in international form, digits only, as WhatsApp and Zalo links take it. A
   * Vietnamese number starting with 0 becomes 84 and the rest; a number already starting
   * with + or 84 is kept as it is.
   */
  @JvmStatic
  fun internationalDigits(number: String): String {
    val digits = number.filter { it.isDigit() }
    return when {
      number.trim().startsWith("+") -> digits
      digits.startsWith("84") -> digits
      digits.startsWith("0") -> "84" + digits.substring(1)
      else -> digits
    }
  }

  /** The longest of [alternatives] that [words] starts with, as a token count, or null. */
  private fun matchPrefix(words: List<String>, alternatives: List<List<String>>): Int? =
    alternatives.filter { words.startsWith(it) }.maxOfOrNull { it.size }

  /** The app named at [index] — a connector word and an app name — and the index after it. */
  private fun appAfter(
    words: List<String>,
    index: Int,
    keywords: Keywords,
  ): Pair<App?, Int> {
    if (index >= words.size) return null to index
    val start = if (words[index] in keywords.appConnectorTokens) index + 1 else index
    val rest = words.subList(start, words.size)
    for ((tokens, app) in
      listOf(
        keywords.zaloTokens to App.ZALO,
        keywords.messengerTokens to App.MESSENGER,
        keywords.telegramTokens to App.TELEGRAM,
        keywords.whatsappTokens to App.WHATSAPP,
        keywords.smsTokens to App.SMS,
      )) {
      val used = matchPrefix(rest, tokens)
      if (used != null) return app to start + used
    }
    return null to index
  }

  /** [words] without a leading "cho" separator, and the index after it. */
  private fun dropCho(words: List<String>, index: Int): Int =
    if (index < words.size && words[index] == CHO_TOKEN) index + 1 else index

  /**
   * The app named at the end of [text] — "... qua Zalo" — and [text] without it, or null and
   * [text] when it names none.
   */
  private fun trailingApp(text: String, keywords: Keywords): Pair<App?, String> {
    val tokenized = Tokenized(text)
    val plain = tokenized.plain
    for ((tokens, app) in
      listOf(
        keywords.zaloTokens to App.ZALO,
        keywords.messengerTokens to App.MESSENGER,
        keywords.telegramTokens to App.TELEGRAM,
        keywords.whatsappTokens to App.WHATSAPP,
        keywords.smsTokens to App.SMS,
      )) {
      for (candidate in tokens) {
        // Only a connector word introduces the app: "... qua Zalo", "... bằng WhatsApp".
        val withConnector =
          keywords.appConnectorTokens.map { connector -> listOf(connector) + candidate }
        val match = withConnector.firstOrNull { ending ->
          plain.size > ending.size && plain.subList(plain.size - ending.size, plain.size) == ending
        }
          ?: continue
        val cut = plain.size - match.size
        return app to tokenized.textUpTo(cut)
      }
    }
    return null to text
  }

  private fun installed(context: Context, pkg: String): String? =
    try {
      @Suppress("DEPRECATION")
      context.packageManager.getPackageInfo(pkg, 0)
      pkg
    } catch (e: PackageManager.NameNotFoundException) {
      null
    }

  private fun plain(text: String): String =
    VoiceCommandMatcher.stripDiacritics(VoiceCommandMatcher.normalize(text))

  private fun tokenSets(phrases: List<String>): List<List<String>> =
    phrases
      .map { it.split(Regex("\\s+")).map { word -> plain(word) }.filter { token -> token.isNotEmpty() } }
      .filter { it.isNotEmpty() }
      .sortedByDescending { it.size }

  private fun accentedTokenSets(phrases: List<String>): List<List<String>> =
    phrases
      .map {
        VoiceCommandMatcher.normalize(it)
          .split(' ')
          .filter { token -> token.isNotEmpty() }
      }
      .filter { it.isNotEmpty() }
      .sortedByDescending { it.size }

  private fun List<String>.startsWith(prefix: List<String>): Boolean =
    size >= prefix.size && subList(0, prefix.size) == prefix

  /**
   * The words of a command as they were said, with the normalized token of each word and the
   * word each token came from, so a match on normalized tokens maps back to whole said words.
   */
  private class Tokenized(command: String) {
    val words: List<String> =
      command.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val accented: List<String>
    val plain: List<String>
    val wordOf: List<Int>
    val hasDiacritics: Boolean

    init {
      val accentedTokens = mutableListOf<String>()
      val tokens = mutableListOf<String>()
      val owners = mutableListOf<Int>()
      var anyDiacritics = false
      words.forEachIndexed { index, word ->
        VoiceCommandMatcher.normalize(word)
          .split(' ')
          .filter { it.isNotEmpty() }
          .forEach { token ->
            val stripped = VoiceCommandMatcher.stripDiacritics(token)
            if (stripped != token) anyDiacritics = true
            accentedTokens.add(token)
            tokens.add(stripped)
            owners.add(index)
          }
      }
      accented = accentedTokens
      plain = tokens
      wordOf = owners
      hasDiacritics = anyDiacritics
    }

    /** The said words from the word holding plain token [flatIndex] on. */
    fun textFrom(flatIndex: Int): String {
      if (flatIndex >= plain.size) return ""
      return words.subList(wordOf[flatIndex], words.size).joinToString(" ")
    }

    /** The said words holding the first [flatCount] plain tokens. */
    fun textUpTo(flatCount: Int): String {
      if (flatCount <= 0) return ""
      if (flatCount >= plain.size) return words.joinToString(" ")
      return words.subList(0, wordOf[flatCount - 1] + 1).joinToString(" ")
    }
  }
}
