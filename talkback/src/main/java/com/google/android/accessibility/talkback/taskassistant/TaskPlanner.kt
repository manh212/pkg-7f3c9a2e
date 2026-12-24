package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.android.volley.DefaultRetryPolicy
import com.android.volley.Request
import com.android.volley.toolbox.JsonObjectRequest
import com.android.volley.toolbox.Volley
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.actor.gemini.AiProvider
import com.google.android.accessibility.talkback.actor.gemini.AiService
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModelManager
import com.google.android.accessibility.talkback.actor.gemini.local.LocalLlm
import com.google.android.accessibility.talkback.actor.gemini.local.RemoteLocalLlm
import com.google.android.accessibility.talkback.actor.gemini.local.OnDeviceAiSettings
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModel
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import com.google.android.libraries.accessibility.utils.log.LogUtils
import org.json.JSONArray
import org.json.JSONObject

class TaskPlanner(private val context: Context) {
  private val queueHandle = lazy { Volley.newRequestQueue(context.applicationContext) }
  private val queue by queueHandle
  private val worker = Executors.newSingleThreadExecutor()
  private val main = Handler(Looper.getMainLooper())
  private val generation = AtomicLong()
  private val runningToken = AtomicLong()
  private val tag = Any()
  private var timeout: Runnable? = null
  private var stopWatching: Runnable? = null
  @Volatile private var localModel: LocalLlm? = null
  private var localClient: RemoteLocalLlm? = null
  private var localKey = ""

  fun request(prompt: String, choice: TaskAiChoice, done: (Result<String>) -> Unit) =
    request(prompt, choice, done, false, null)

  fun request(prompt: String, choice: TaskAiChoice, done: (Result<String>) -> Unit,
    conversationOnly: Boolean, image: android.graphics.Bitmap? = null) {
    cancel()
    val token = generation.get()
    val unavailable = IllegalStateException("AI không khả dụng khi trình đọc màn hình Meridian đang tắt.")
    if (!MeridianReaderGate.isEnabled(context)) { done(Result.failure(unavailable)); return }
    val startedAt = SystemClock.uptimeMillis()
    AssistantRequestTrace.note("planner_start model=${choice.model} provider=${choice.provider?.id ?: "local"} bytes=${prompt.toByteArray().size}")
    val completed = AtomicBoolean()
    stopWatching = MeridianReaderGate.watch(context) {
      if (token == generation.get() && completed.compareAndSet(false, true)) {
        cancel()
        done(Result.failure(unavailable))
      }
    }
    val timedOut = Runnable {
      if (token == generation.get() && completed.compareAndSet(false, true)) {
        cancel()
        done(Result.failure(IllegalStateException("AI phản hồi quá lâu")))
      }
    }
    timeout = timedOut
    val timeoutMs =
      if (choice.provider == null) {
        val prefs = SharedPreferencesUtils.getSharedPreferences(context)
        OnDeviceAiSettings.timeoutSeconds(prefs).toLong().coerceAtLeast(120L) * 1000L
      } else {
        60_000L
      }
    main.postDelayed(timedOut, timeoutMs)
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    val complete: (Result<String>) -> Unit = {
      if (token == generation.get() && completed.compareAndSet(false, true)) {
        main.removeCallbacks(timedOut)
        stopWatching?.run()
        stopWatching = null
        AssistantRequestTrace.note("planner_end elapsed=${SystemClock.uptimeMillis() - startedAt} success=${it.isSuccess}")
        done(if (MeridianReaderGate.isEnabled(context)) it else Result.failure(unavailable))
      }
    }
    if (choice.provider == null) {
      worker.execute {
        val result = runCatching {
          val manager = LocalModelManager.get(context)
          val selected = LocalModel.entries.firstOrNull { it.id == choice.model && it.writesJson }
            ?: error("Mô hình không hỗ trợ giao việc")
          check(manager.store.isInstalled(selected)) { "Mô hình chưa tải xong hoặc đã bị xóa" }
          val prefs = SharedPreferencesUtils.getSharedPreferences(context)
          val gpu = OnDeviceAiSettings.useGpu(prefs)
          val key = "${selected.id}:$gpu:${manager.store.file(selected).lastModified()}"
          if (localKey != key || localClient == null) {
            localClient?.close()
            localClient = RemoteLocalLlm(context, selected, manager.store.file(selected), gpu)
            localKey = key
          }
          val model = checkNotNull(localClient)
          check(generation.get() == token)
          localModel = model
          runningToken.set(token)
          try {
            check(generation.get() == token)
            val jpeg = image?.takeIf { selected.supportsVision }?.let { picture ->
              java.io.ByteArrayOutputStream().also {
                picture.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it)
              }.toByteArray()
            }
            check(generation.get() == token && MeridianReaderGate.isEnabled(context))
            model.generate(prompt, jpeg)
          } finally {
            runningToken.compareAndSet(token, 0L)
            if (localModel === model) localModel = null
          }
        }
        main.post { complete(result) }
      }
      return
    }
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val provider = choice.provider
    if (!TaskAiCatalog.canConnect(prefs, provider)) {
      complete(Result.failure(IllegalStateException("Dịch vụ AI đã chọn chưa sẵn sàng")))
      return
    }
    if (choice.model.isBlank()) {
      complete(Result.failure(IllegalStateException("Chưa chọn mô hình. Hãy tải danh sách và chọn mô hình")))
      return
    }
    val gemini = provider == AiProvider.GEMINI
    if (gemini && AssistantRuntimeBridge.available(context) == null) {
      complete(Result.failure(IllegalStateException("Gói Trợ lý Meridian chưa sẵn sàng hoặc đã cũ. Hãy cập nhật Trợ lý Meridian để tiếp tục.")))
      return
    }
    val address = try {
      if (gemini) TaskApiProtocol.geminiUrl(choice.model)
      else AiService.chatUrl(provider.addressOf(prefs))
    } catch (e: Throwable) {
      complete(Result.failure(IllegalStateException(e.message ?: "Không thể khởi tạo yêu cầu AI.")))
      return
    }
    val body = try {
      if (gemini) TaskApiProtocol.geminiRequest(prompt, choice.model, conversationOnly)
      else JSONObject().put("model", choice.model)
        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
    } catch (e: Throwable) {
      complete(Result.failure(IllegalStateException(e.message ?: "Không thể tạo nội dung yêu cầu AI.")))
      return
    }
    if (image != null) {
      val bytes = java.io.ByteArrayOutputStream().also { image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
      val encoded = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
      if (gemini) body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", encoded)))
      else body.getJSONArray("messages").getJSONObject(0).put("content", JSONArray()
        .put(JSONObject().put("type", "text").put("text", prompt))
        .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$encoded"))))
    }
    val candidateKeys =
      com.google.android.accessibility.talkback.actor.gemini.AiApiKeyPool.candidateKeys(
        prefs,
        provider,
        if (gemini) BuildConfig.GEMINI_API_KEY else "",
      ).ifEmpty { listOf("") }
    fun send(attempt: Int, keyIndex: Int) {
      if (generation.get() != token || completed.get()) return
      if (!MeridianReaderGate.isEnabled(context)) { complete(Result.failure(unavailable)); return }
      val remaining = deadline - SystemClock.uptimeMillis()
      if (remaining <= 0) { timedOut.run(); return }
      val activeKey = candidateKeys[keyIndex]
      val request = object : JsonObjectRequest(Request.Method.POST, address, body, { response ->
        if (activeKey.isNotEmpty()) {
          com.google.android.accessibility.talkback.actor.gemini.AiApiKeyPool.reportSuccess(
            prefs, provider, activeKey
          )
        }
        complete(runCatching { TaskApiProtocol.response(response, gemini) })
      }, errorHandler@ { error ->
        val status = error.networkResponse?.statusCode
        val retryAfter = error.networkResponse?.headers?.entries
          ?.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }?.value
        if (status == 400 && body.optJSONObject("generationConfig")?.has("thinkingConfig") == true &&
            error.networkResponse?.data?.toString(Charsets.UTF_8)?.contains("thinking", ignoreCase = true) == true) {
          body.optJSONObject("generationConfig")?.remove("thinkingConfig")
          send(attempt, keyIndex)
          return@errorHandler
        }
        val keyFailureKind = when (status) {
          401, 403 -> com.google.android.accessibility.talkback.actor.gemini.GeminiFailure.Kind.API_KEY
          429 -> com.google.android.accessibility.talkback.actor.gemini.GeminiFailure.Kind.QUOTA
          else -> null
        }
        if (keyFailureKind != null && activeKey.isNotEmpty()) {
          val retryMs = retryAfter?.toLongOrNull()?.times(1000L)
          com.google.android.accessibility.talkback.actor.gemini.AiApiKeyPool.reportFailure(
            prefs, provider, activeKey, keyFailureKind, retryMs
          )
          if (keyIndex + 1 < candidateKeys.size && deadline - SystemClock.uptimeMillis() > 1000) {
            LogUtils.w("TaskAssistant", "planner request=%d rotating key=%d status=%s", token, keyIndex + 1, status)
            send(attempt, keyIndex + 1)
            return@errorHandler
          }
        }
        val delay = TaskRetry.delay(status, attempt, retryAfter)
        if (delay != null && deadline - SystemClock.uptimeMillis() > delay + 1000) {
          LogUtils.w("TaskAssistant", "planner request=%d retry=%d status=%s", token, attempt + 1, status)
          main.postDelayed({ send(attempt + 1, keyIndex) }, delay)
        } else {
          val reason = status?.let(TaskAiErrors::http)
            ?: if (error is com.android.volley.TimeoutError) "AI phản hồi quá lâu. Vui lòng thử lại" else "Không kết nối được dịch vụ AI. Hãy kiểm tra kết nối mạng"
          complete(Result.failure(IllegalStateException("${choice.model}: $reason")))
        }
      }) {
        override fun getHeaders(): MutableMap<String, String> = mutableMapOf(
          if (gemini) "x-goog-api-key" to activeKey else "Authorization" to "Bearer $activeKey"
        )
      }
      request.tag = tag
      request.retryPolicy = DefaultRetryPolicy(remaining.coerceAtMost(45_000).toInt(), 0, 1f)
      queue.add(request)
    }
    send(0, 0)
  }

  fun cancel() {
    val previousToken = generation.getAndIncrement()
    stopWatching?.run()
    stopWatching = null
    timeout?.let(main::removeCallbacks)
    timeout = null
    if (queueHandle.isInitialized()) queue.cancelAll(tag)
    val model = localModel ?: return
    val requestId = (model as? RemoteLocalLlm)?.currentRequestId() ?: 0
    workerCancel.execute {
      if (runningToken.get() == previousToken) {
        if (model is RemoteLocalLlm && requestId != 0) {
          model.cancelIfCurrent(requestId)
        } else {
          model.cancel()
        }
      }
    }
  }

  fun close() {
    cancel()
    if (queueHandle.isInitialized()) queue.stop()
    worker.execute { localClient?.close(); localClient = null }
    worker.shutdown()
  }

  companion object {
    private val workerCancel = Executors.newSingleThreadExecutor()
  }
}
