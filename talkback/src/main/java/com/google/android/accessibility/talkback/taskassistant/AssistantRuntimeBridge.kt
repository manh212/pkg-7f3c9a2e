package com.google.android.accessibility.talkback.taskassistant

import android.content.Context
import android.os.Handler
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import java.util.concurrent.Executor

interface AssistantRuntimeContract {
  fun invoke(owner: String, method: String, arguments: Array<out Any?>): Any?
  fun engine(host: TaskHost, apps: List<TaskApp>, conversation: List<String>): AssistantTaskSession
  fun speechTurn(startedAt: Long): AssistantSpeechTurn
  fun offline(
    service: TalkBackService, main: Handler, worker: Executor, reader: TaskScreenReader,
    canOperate: () -> Boolean, announce: (String) -> Unit, apps: () -> List<TaskApp>,
    askConfirm: ((String, () -> Unit) -> Boolean)?, onTailHandoff: ((String) -> Unit)?,
    quickVoice: (String, (Boolean) -> Unit) -> Boolean, cancelQuickVoice: () -> Unit,
  ): AssistantOfflineSession
}

object AssistantRuntimeBridge {
  private const val ENTRY = "com.google.android.accessibility.talkback.plugins.runtime.AssistantRuntime"
  @Volatile private var cached: AssistantRuntimeContract? = null
  @Volatile private var loadFailure: Throwable? = null
  @Volatile private var lastAppContext: Context? = null

  @JvmStatic
  @JvmOverloads
  @Synchronized fun refresh(context: Context? = null) {
    if (context != null) lastAppContext = context.applicationContext
    cached = load(context ?: lastAppContext)
  }

  private fun load(context: Context? = null): AssistantRuntimeContract? = runCatching {
    val resolvedContext = context?.applicationContext?.also { lastAppContext = it }
      ?: TalkBackService.getInstance()?.applicationContext?.also { lastAppContext = it }
      ?: lastAppContext
    val entry = runCatching { Class.forName(ENTRY) }.onFailure { loadFailure = it }.getOrNull() ?: resolvedContext?.let {
      FeaturePlugins.load(it, FeaturePlugins.ASSISTANT, ENTRY)
    } ?: return null
    if (!FeaturePlugins.isContractCompatible(entry, AssistantRuntimeContract::class.java)) {
      loadFailure = IllegalStateException("Tiện ích Trợ lý Meridian không tương thích ABI, đang tự động cập nhật")
      resolvedContext?.let {
        com.google.android.accessibility.talkback.appstore.KeyboardStore.autoReplaceIncompatiblePlugin(
          it,
          FeaturePlugins.ASSISTANT,
          forceReplace = true,
        )
      }
      return null
    }
    entry.getConstructor().newInstance() as AssistantRuntimeContract
  }.onFailure { loadFailure = it }.getOrNull()

  @JvmStatic
  @JvmOverloads
  fun available(context: Context? = null): AssistantRuntimeContract? = cached ?: load(context)?.also { cached = it }
  fun runtime(): AssistantRuntimeContract = available()
    ?: throw IllegalStateException("Hãy cập nhật tiện ích Trợ lý Meridian trong Kho để tiếp tục", loadFailure)

  @Suppress("UNCHECKED_CAST")
  fun <T> call(owner: String, method: String, vararg arguments: Any?): T =
    runtime().invoke(owner, method, arguments) as T

  @Suppress("UNCHECKED_CAST")
  fun <T> optional(owner: String, method: String, vararg arguments: Any?): T? =
    available()?.invoke(owner, method, arguments) as T?
}
