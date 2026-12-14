package com.google.android.accessibility.talkback.recognition

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.google.android.accessibility.talkback.appstore.PluginToolProvider
import org.json.JSONObject
import java.lang.ref.WeakReference

object RecognitionTaskBridge {
  const val REQUEST = "meridian_recognition_task"
  private var next = 0L
  private var request = 0L
  private var mode: RecognitionMode? = null
  private var completion: ((String) -> Unit)? = null
  private var activity = WeakReference<LiveRecognitionActivity>(null)
  private val main = Handler(Looper.getMainLooper())

  fun start(context: Context, selected: RecognitionMode, done: (String) -> Unit) {
    cancel()
    require(MeridianReaderGate.isEnabled(context)) { "Nhận dạng cần trình đọc màn hình Meridian." }
    require(selected.isAvailable(context)) { "Chức năng nhận dạng chưa được cài" }
    request = ++next
    mode = selected
    completion = done
    try {
      context.startActivity(Intent(context, LiveRecognitionActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(LiveRecognitionActivity.EXTRA_MODE, selected.name).putExtra(REQUEST, request))
    } catch (error: Exception) {
      finish(PluginToolProvider.result("error", error.message ?: "Không mở được nhận dạng", null))
    }
  }

  fun attach(owner: LiveRecognitionActivity) {
    if (matches(owner)) activity = WeakReference(owner)
  }

  fun matches(owner: Activity): Boolean = completion != null && request != 0L && owner.intent.getLongExtra(REQUEST, 0L) == request

  fun publish(owner: Activity, selected: RecognitionMode, text: String, uri: String? = null) {
    if (!matches(owner) || selected != mode || text.isBlank()) return
    if (!MeridianReaderGate.isEnabled(owner)) return failed(owner, "Nhận dạng đã dừng.")
    val data = JSONObject().put("mode", selected.name).put("text", text)
    uri?.let { data.put("uri", it) }
    finish(PluginToolProvider.result("success", "Đã nhận kết quả nhận dạng", data))
  }

  fun failed(owner: Activity, message: String) {
    if (matches(owner)) finish(PluginToolProvider.result("error", message, null))
  }

  fun closed(owner: Activity) {
    if (matches(owner) && !owner.isChangingConfigurations) failed(owner, "Nhận dạng đã đóng trước khi có kết quả")
  }

  private fun finish(result: String) {
    val callback = completion ?: return
    completion = null
    request = 0
    mode = null
    val owner = activity.get()
    activity.clear()
    main.post {
      owner?.stopAndFinish()
      val stale = owner != null && !MeridianReaderGate.isEnabled(owner)
      callback(if (stale) PluginToolProvider.result("error", "Nhận dạng đã dừng.", null) else result)
    }
  }

  fun cancel() {
    completion = null
    request = 0
    mode = null
    val owner = activity.get()
    activity.clear()
    main.post { owner?.stopAndFinish() }
  }
}
