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

package com.google.android.accessibility.talkback.translation

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.actor.gemini.AiTextRequests
import com.google.android.accessibility.talkback.actor.gemini.GeminiFailure
import com.google.android.accessibility.talkback.translation.TranslationFailure.Kind
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.IOException
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONException

class Translator(context: Context) {
  private val appContext = context.applicationContext
  private val prefs: SharedPreferences = SharedPreferencesUtils.getSharedPreferences(appContext)
  private val handler = Handler(Looper.getMainLooper())

  private val keyless = KeylessConnections(prefs)
  private val androidHeaders by lazy { GoogleTranslation.androidHeaders(appContext) }

  private val worker =
    ThreadPoolExecutor(1, 1, IDLE_SECONDS, TimeUnit.SECONDS, LinkedBlockingQueue()) { runnable ->
        Thread(runnable, "translation").apply { isDaemon = true }
      }
      .apply { allowCoreThreadTimeOut(true) }

  private var request = 0
  private val countedOnDevice = AtomicBoolean(false)

  fun interface RequestHandle {
    fun cancel()
  }

  sealed interface Result {
    data class Done(val translation: Translation) : Result

    data class Failed(val failure: TranslationFailure, val service: TranslationService) : Result

    data class Downloading(val languages: List<String>) : Result
  }

  fun service(): TranslationService =
    TranslationService.of(prefs.getString(TranslationSettings.PREF_SERVICE, null))
      ?: TranslationSettings.service(prefs, OnDeviceTranslations.get() != null)

  fun isSetUp(service: TranslationService): Boolean =
    when (service) {
      TranslationService.ON_DEVICE -> OnDeviceTranslations.get() != null
      TranslationService.AI -> AiTextRequests.isSetUp(appContext)
      else -> TranslationSettings.missing(prefs, service) == null
    }

  fun translate(text: String, onResult: (Result) -> Unit) {
    val id = ++request
    val source = TranslationSettings.source(prefs)
    run(
      text,
      service(),
      source,
      TranslationSettings.target(prefs),
      if (source == null) TranslationSettings.secondTarget(prefs) else null,
      Downloads.WAIT,
    ) { result ->
      if (id == request || result is Result.Downloading) onResult(result)
    }
  }

  /**
   * Translates [text] into [to], from [from] or the language it's found to be in, with the chosen
   * service, waiting for on-device models to download. For scripts.
   */
  fun translateCancellable(text: String, from: String?, to: String?, onResult: (Result) -> Unit): RequestHandle =
    run(text, service(), from, to ?: TranslationSettings.target(prefs), second = null, Downloads.WAIT, report = onResult)

  /**
   * Translates [text] of arbitrary length into [to] without truncating at [TranslationApis.MAX_TEXT].
   * Long inputs are split along natural boundaries (paragraphs, lines, sentences, spaces) and
   * translated sequentially while preserving the original separators.
   */
  fun translateUnlimitedCancellable(
    text: String,
    from: String?,
    to: String?,
    onResult: (Result) -> Unit,
  ): RequestHandle =
    translateManualChunks(
      handler,
      text,
      from,
      to ?: TranslationSettings.target(prefs),
      ::service,
      { chunk, selected, source, target, report ->
        run(chunk, selected, source, target, second = null, Downloads.WAIT, report = report)
      },
      onResult,
    )

  fun translateTo(text: String, from: String?, to: String?, onResult: (Result) -> Unit) {
    run(text, service(), from, to ?: TranslationSettings.target(prefs), second = null, Downloads.WAIT, report = onResult)
  }

  /**
   * Translates [text] from [from] into [to] with [service], for Automatic translation, alongside
   * [translate]. [downloads] says what happens when a language model isn't downloaded;
   * [onDownloaded] is told when models that [Downloads.START] started have all downloaded.
   */
  fun translateNow(
    text: String,
    service: TranslationService,
    from: String?,
    to: String,
    downloads: Downloads,
    onDownloaded: () -> Unit,
    onResult: (Result) -> Unit,
  ): RequestHandle = run(text, service, from?.takeIf { it.isNotEmpty() }, to, second = null, downloads, onDownloaded, onResult)

  enum class Downloads {

    WAIT,

    START,

    NONE,
  }

  private fun run(
    text: String,
    service: TranslationService,
    source: String?,
    target: String,
    second: String?,
    downloads: Downloads,
    onDownloaded: () -> Unit = {},
    report: (Result) -> Unit,
  ): RequestHandle {
    val fail: (Kind, String) -> Unit = { kind, detail -> report(Result.Failed(TranslationFailure(kind, detail), service)) }
    if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.allows(appContext, "translation")
        || !com.google.android.accessibility.talkback.licensing.AccountSession.hasValidLicense(appContext)
        || (com.google.android.accessibility.luamemory.LuaMemory.isAvailable
            && com.google.android.accessibility.luamemory.LuaMemory.deriveRuntimeMask(0x47A3C6E918B25D71L) != 0x419C5E48B685EF53L)) {
      fail(Kind.OTHER, "Giấy phép hiện tại không có tính năng dịch văn bản.")
      return RequestHandle {}
    }
    if (!isSetUp(service)) {
      fail(Kind.NOT_SET_UP, "")
      return RequestHandle {}
    }
    val input = text.take(TranslationApis.MAX_TEXT)
    return when (service) {
      TranslationService.ON_DEVICE -> onDevice(input, source, target, second, downloads, onDownloaded, report, fail)
      TranslationService.AI -> {
        val ask =
          Ask(this, AiTranslationPrompt.prompt(input, source, target, second)) { answer, failure ->
            when {
              answer != null -> report(Result.Done(AiTranslationPrompt.parse(answer, target)))
              failure != null -> fail(Kind.OTHER, failure.userMessage(appContext))
              else -> fail(Kind.OTHER, "")
            }
          }
        enqueue(appContext, ask)
        RequestHandle { cancelAsk(ask) }
      }
      else -> web(service, input, source, target, second, report)
    }
  }

  fun cancel() {
    request++
    cancelAsks(this)
  }

  fun shutdown() {
    cancel()
    worker.shutdownNow()
    if (countedOnDevice.compareAndSet(true, false) && onDeviceUsers.decrementAndGet() == 0) {
      OnDeviceTranslations.get()?.close()
    }
  }

  private fun web(
    service: TranslationService,
    text: String,
    source: String?,
    target: String,
    second: String?,
    report: (Result) -> Unit,
  ): RequestHandle {
    val key = TranslationSettings.apiKey(prefs, service)
    val region = TranslationSettings.microsoftRegion(prefs)
    val address = TranslationSettings.libreTranslateAddress(prefs)
    val locale = Locale.getDefault()
    val cancelled = AtomicBoolean(false)
    val future =
      worker.submit {
        if (cancelled.get()) return@submit
        val result =
          try {
            var translation = ask(service, key, region, address, locale, text, source, target, cancelled::get)
            if (cancelled.get()) return@submit
            if (second != null && TranslationLanguages.same(translation.from, target)) {
              translation = ask(service, key, region, address, locale, text, translation.from, second, cancelled::get)
            }
            Result.Done(translation)
          } catch (e: FailureException) {
            Result.Failed(e.failure, service)
          } catch (e: IOException) {
            LogUtils.w(TAG, "%s not reached: %s", service.id, e.javaClass.simpleName)
            Result.Failed(TranslationFailure(Kind.CONNECTION), service)
          } catch (e: Throwable) {
            LogUtils.w(TAG, "%s failed: %s", service.id, e.javaClass.simpleName)
            Result.Failed(TranslationFailure(Kind.OTHER), service)
          }
        if (!cancelled.get()) {
          handler.post { if (!cancelled.get()) report(result) }
        }
      }
    return RequestHandle {
      if (cancelled.compareAndSet(false, true)) {
        future.cancel(true)
        if (future is Runnable) worker.remove(future)
      }
    }
  }

  @Throws(IOException::class, FailureException::class)
  private fun ask(
    service: TranslationService,
    key: String,
    region: String,
    address: String,
    locale: Locale,
    text: String,
    from: String?,
    to: String,
    cancelled: () -> Boolean,
  ): Translation {
    if (service == TranslationService.GOOGLE_CLOUD || service == TranslationService.GOOGLE_TRANSLATE) {
      return google.translate(service, key, text, from, to, keyless, cancelled) { androidHeaders }
    }
    val request =
      when (service) {
        TranslationService.DEEPL -> TranslationApis.deepL(key, text, from, to, locale)
        TranslationService.MICROSOFT -> TranslationApis.microsoft(key, region, text, from, to)
        else -> TranslationApis.libreTranslate(address, key, text, from, to)
      }
    val (status, body) = TranslationApis.send(request)
    if (status != 200) {
      val failure = TranslationApis.failure(status, body)
      LogUtils.w(TAG, "%s: HTTP %d %s", service.id, status, failure.detail)
      throw FailureException(failure)
    }
    return try {
      when (service) {
        TranslationService.DEEPL -> TranslationApis.parseDeepL(body, to)
        TranslationService.MICROSOFT -> TranslationApis.parseMicrosoft(body, to)
        else -> TranslationApis.parseLibreTranslate(body, to)
      }
    } catch (e: JSONException) {
      LogUtils.w(TAG, "%s answer not read: %s", service.id, e)
      throw FailureException(TranslationFailure(Kind.OTHER, "The answer could not be read"))
    }
  }

  private fun onDevice(
    text: String,
    source: String?,
    target: String,
    second: String?,
    downloads: Downloads,
    onDownloaded: () -> Unit,
    report: (Result) -> Unit,
    fail: (Kind, String) -> Unit,
  ): RequestHandle {
    val models = OnDeviceTranslations.get()
    if (models == null) {
      fail(Kind.NOT_SET_UP, "")
      return RequestHandle {}
    }
    if (countedOnDevice.compareAndSet(false, true)) onDeviceUsers.incrementAndGet()
    val cancelled = AtomicBoolean(false)
    val guardedReport: (Result) -> Unit = { if (!cancelled.get()) report(it) }
    val guardedFail: (Kind, String) -> Unit = { kind, detail -> if (!cancelled.get()) fail(kind, detail) }
    val withSource: (String) -> Unit = { from ->
      if (!cancelled.get()) {
        offlineCall(guardedFail) {
          val to = if (second != null && from == target) second else target
          val unsupported = listOf(from, to).firstOrNull { it !in models.languages }
          when {
            from == to -> guardedReport(Result.Done(Translation(text, from, to)))
            unsupported != null -> guardedFail(Kind.LANGUAGE, unsupported)
            else -> withModels(models, from, to, downloads, onDownloaded, guardedReport, guardedFail, cancelled::get) {
              if (!cancelled.get()) {
                offlineCall(guardedFail) {
                  models.translate(text, from, to) { translated ->
                    if (translated == null) guardedFail(Kind.OTHER, "")
                    else guardedReport(Result.Done(Translation(translated, from, to)))
                  }
                }
              }
            }
          }
        }
      }
    }
    if (source != null) {
      withSource(source)
    } else {
      offlineCall(guardedFail) {
        models.detect(text) { detected, unavailable ->
          if (!cancelled.get()) {
            when {
              detected != null -> withSource(detected)
              unavailable -> guardedFail(Kind.DETECTION_DOWNLOADING, "")
              else -> guardedFail(Kind.NOT_DETECTED, "")
            }
          }
        }
      }
    }
    return RequestHandle { cancelled.set(true) }
  }

  private inline fun offlineCall(fail: (Kind, String) -> Unit, operation: () -> Unit) {
    try {
      operation()
    } catch (error: Exception) {
      LogUtils.e(TAG, error, "On-device translation operation failed")
      fail(Kind.OTHER, "")
    } catch (error: LinkageError) {
      LogUtils.e(TAG, error, "On-device translation operation failed")
      fail(Kind.OTHER, "")
    }
  }

  private fun withModels(
    models: OnDeviceTranslation,
    from: String,
    to: String,
    downloads: Downloads,
    onDownloaded: () -> Unit,
    report: (Result) -> Unit,
    fail: (Kind, String) -> Unit,
    isCancelled: () -> Boolean,
    translate: () -> Unit,
  ) {
    val needed = listOf(from, to, ENGLISH).distinct()
    if (needed.any { models.isDownloading(it) }) return fail(Kind.DOWNLOADING, "")
    models.downloaded { downloaded ->
      if (downloads != Downloads.START && isCancelled()) return@downloaded
      offlineCall(fail) {
        val missing = needed.filter { it !in downloaded }
        if (missing.isEmpty()) return@downloaded translate()
        if (downloads == Downloads.NONE) return@downloaded fail(Kind.DOWNLOADING, "")
        report(Result.Downloading(missing))
        val wifiOnly = TranslationSettings.wifiOnly(prefs)
        val left = AtomicInteger(missing.size)
        val failed = AtomicBoolean(false)
        for (language in missing) {
          if (downloads != Downloads.START && isCancelled()) break
          models.download(language, wifiOnly) { ok ->
            if (!ok) failed.set(true)
            if (left.decrementAndGet() > 0) return@download
            offlineCall(fail) {
              when {
                downloads == Downloads.START -> if (!failed.get()) onDownloaded()
                failed.get() -> fail(Kind.CONNECTION, "")
                else -> translate()
              }
            }
          }
        }
        if (downloads == Downloads.START) fail(Kind.DOWNLOADING, "")
      }
    }
  }

  internal class FailureException(val failure: TranslationFailure) : Exception(failure.detail)

  internal data class TextChunk(val text: String, val separator: String)

  internal companion object {
    private const val TAG = "Translator"
    private const val ENGLISH = "en"
    private const val IDLE_SECONDS = 30L
    internal const val MANUAL_CHUNK_MAX_CHARS = 4_500

    internal fun translateManualChunks(
      handler: Handler,
      text: String,
      from: String?,
      target: String,
      selectService: () -> TranslationService,
      runChunk: (String, TranslationService, String?, String, (Result) -> Unit) -> RequestHandle,
      onResult: (Result) -> Unit,
    ): RequestHandle {
      val cancelled = AtomicBoolean(false)
      var terminal = false
      var service = TranslationService.ON_DEVICE
      var chunks = emptyList<TextChunk>()
      var currentHandle: RequestHandle? = null
      var index = 0
      var detectedFrom = from
      val output = StringBuilder()

      fun finish(result: Result) {
        if (cancelled.get() || terminal) return
        terminal = true
        val pending = currentHandle
        currentHandle = null
        if (result is Result.Failed) {
          try {
            pending?.cancel()
          } catch (error: Exception) {
            LogUtils.e(TAG, error, "Close failed manual translation request")
          } catch (error: LinkageError) {
            LogUtils.e(TAG, error, "Close failed manual translation request")
          }
        }
        onResult(result)
      }

      fun fail(error: Throwable) {
        LogUtils.e(TAG, error, "Manual translation request failed")
        finish(Result.Failed(TranslationFailure(Kind.OTHER), service))
      }

      fun next() {
        if (cancelled.get() || terminal) return
        while (index < chunks.size && chunks[index].text.isBlank()) {
          val chunk = chunks[index++]
          output.append(chunk.text).append(chunk.separator)
        }
        if (index == chunks.size) {
          finish(Result.Done(Translation(output.toString(), detectedFrom, target)))
          return
        }

        val chunkIndex = index
        val chunk = chunks[chunkIndex]
        try {
          currentHandle =
            runChunk(chunk.text, service, detectedFrom, target) { result ->
              handler.post {
                if (cancelled.get() || terminal || index != chunkIndex) return@post
                when (result) {
                  is Result.Downloading -> onResult(result)
                  is Result.Failed -> finish(result)
                  is Result.Done -> {
                    currentHandle = null
                    if (detectedFrom == null) detectedFrom = result.translation.from
                    output.append(result.translation.text).append(chunk.separator)
                    index++
                    next()
                  }
                }
              }
            }
        } catch (error: Exception) {
          fail(error)
        } catch (error: LinkageError) {
          fail(error)
        }
      }

      handler.post {
        if (!cancelled.get()) {
          try {
            service = selectService()
            chunks = splitIntoChunks(text, MANUAL_CHUNK_MAX_CHARS)
            next()
          } catch (error: Exception) {
            fail(error)
          } catch (error: LinkageError) {
            fail(error)
          }
        }
      }
      return RequestHandle {
        if (cancelled.compareAndSet(false, true)) {
          val stop = Runnable {
            val pending = currentHandle
            currentHandle = null
            try {
              pending?.cancel()
            } catch (error: Exception) {
              LogUtils.e(TAG, error, "Cancel manual translation request failed")
            } catch (error: LinkageError) {
              LogUtils.e(TAG, error, "Cancel manual translation request failed")
            }
          }
          if (Looper.myLooper() == handler.looper) stop.run() else handler.post(stop)
        }
      }
    }

    internal fun splitIntoChunks(text: String, maxChars: Int = MANUAL_CHUNK_MAX_CHARS): List<TextChunk> {
      require(maxChars > 0) { "maxChars must be positive" }
      if (text.length <= maxChars) return listOf(TextChunk(text, ""))
      val chunks = ArrayList<TextChunk>()
      var start = 0
      val total = text.length
      while (start < total) {
        if (total - start <= maxChars) {
          chunks.add(TextChunk(text.substring(start), ""))
          break
        }
        val limit = start + maxChars
        val split = findNaturalSplit(text, start, limit)
        if (split.sepEnd > split.contentEnd) {
          chunks.add(
            TextChunk(
              text.substring(start, split.contentEnd),
              text.substring(split.contentEnd, split.sepEnd),
            )
          )
          start = split.sepEnd
        } else {
          chunks.add(TextChunk(text.substring(start, split.contentEnd), ""))
          start = split.sepEnd
        }
      }
      return chunks
    }

    private data class SplitPoint(val contentEnd: Int, val sepEnd: Int)

    private fun findNaturalSplit(text: String, start: Int, limit: Int): SplitPoint {
      val minPreferred = start + (limit - start) / 2
      // 1. Paragraph break (\n\n)
      val para = text.lastIndexOf("\n\n", limit - 1)
      if (para >= minPreferred) {
        var sepEnd = para + 2
        while (sepEnd < text.length && text[sepEnd] == '\n') sepEnd++
        return SplitPoint(para, sepEnd)
      }
      // 2. Single newline (\n)
      val line = text.lastIndexOf('\n', limit - 1)
      if (line >= minPreferred) {
        return SplitPoint(line, line + 1)
      }
      // 3. Sentence-ending punctuation followed by whitespace
      for (i in limit - 1 downTo minPreferred) {
        val ch = text[i]
        if (ch == '.' || ch == '!' || ch == '?' || ch == '。' || ch == '！' || ch == '？') {
          if (i + 1 < text.length && text[i + 1].isWhitespace()) {
            var sepEnd = i + 1
            while (sepEnd < text.length && text[sepEnd].isWhitespace()) sepEnd++
            return SplitPoint(i + 1, sepEnd)
          }
          if (ch == '。' || ch == '！' || ch == '？') {
            return SplitPoint(i + 1, i + 1)
          }
        }
      }
      // 4. Any whitespace
      for (i in limit - 1 downTo minPreferred) {
        if (text[i].isWhitespace()) {
          var sepEnd = i + 1
          while (sepEnd < text.length && text[sepEnd].isWhitespace()) sepEnd++
          return SplitPoint(i, sepEnd)
        }
      }
      // 5. Hard boundary (avoid splitting a UTF-16 surrogate pair)
      val safeLimit =
        if (limit > start && limit < text.length && Character.isHighSurrogate(text[limit - 1])
            && Character.isLowSurrogate(text[limit])) {
          if (limit - 1 > start) limit - 1 else limit + 1
        } else {
          limit
        }
      return SplitPoint(safeLimit, safeLimit)
    }

    private val google = GoogleTranslation()
    private val onDeviceUsers = AtomicInteger(0)

    private var ai: AiTextRequests? = null

    fun ai(context: Context): AiTextRequests =
      ai ?: AiTextRequests(context) { speak(it) }.also { ai = it }

    /** An AI translation of [owner]'s, waiting for the AI service or being answered. */
    private class Ask(
      val owner: Translator,
      val prompt: String,
      val done: (String?, GeminiFailure?) -> Unit,
    ) {
      var ended = false
    }

    /**
     * AI translations of every translator, asked one at a time: the AI service answers one request
     * at a time, and a new one would cancel another translator's, such as a script's and automatic
     * translation's.
     */
    private val asks = ArrayDeque<Ask>()
    private var asking: Ask? = null

    private fun enqueue(context: Context, ask: Ask) {
      synchronized(asks) { asks.addLast(ask) }
      askNext(context.applicationContext)
    }

    private fun askNext(context: Context) {
      val ask =
        synchronized(asks) {
          if (asking != null) return
          asks.removeFirstOrNull()?.also { asking = it } ?: return
        }
      try {
        ai(context).ask(ask.prompt, json = true) { answer, failure -> end(context, ask, answer, failure) }
      } catch (error: Exception) {
        LogUtils.e(TAG, error, "Start AI translation failed")
        end(context, ask, null, GeminiFailure.other(context.getString(R.string.translation_manual_failed)))
      } catch (error: LinkageError) {
        LogUtils.e(TAG, error, "Start AI translation failed")
        end(context, ask, null, GeminiFailure.other(context.getString(R.string.translation_manual_failed)))
      }
    }

    private fun end(context: Context, ask: Ask, answer: String?, failure: GeminiFailure?) {
      synchronized(asks) {
        if (ask.ended) return
        ask.ended = true
        if (asking === ask) asking = null
      }
      try {
        ask.done(answer, failure)
      } finally {
        askNext(context)
      }
    }

    /**
     * Drops [owner]'s AI translations, waiting or being answered. They don't report, as [owner]
     * cancelled them.
     */
    private fun cancelAsk(ask: Ask) {
      val wasRunning: Boolean
      synchronized(asks) {
        if (ask.ended) return
        ask.ended = true
        asks.remove(ask)
        wasRunning = asking === ask
        if (wasRunning) asking = null
      }
      if (!wasRunning) return
      try {
        ai?.cancel()
      } finally {
        askNext(ask.owner.appContext)
      }
    }

    private fun cancelAsks(owner: Translator) {
      val running: Ask?
      synchronized(asks) {
        val dropped = asks.filter { it.owner === owner }
        asks.removeAll(dropped)
        dropped.forEach { it.ended = true }
        running = asking?.takeIf { it.owner === owner }
        if (running != null) {
          running.ended = true
          asking = null
        }
      }
      if (running == null) return
      try {
        ai?.cancel()
      } finally {
        askNext(owner.appContext)
      }
    }

    private fun speak(message: String) {
      val options =
        SpeechController.SpeakOptions.create()
          .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
          .setFlags(FeedbackItem.FLAG_FORCE_FEEDBACK_ALL or FeedbackItem.FLAG_NO_HISTORY)
      TalkBackService.getInstance()?.speechController?.speak(message, EVENT_ID_UNTRACKED, options)
    }
  }
}
