package com.google.android.accessibility.talkback.tutorial

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.accessibility.AccessibilityEvent
import com.google.android.accessibility.utils.AccessibilityEventListener
import com.google.android.accessibility.utils.Performance.EventId
import android.widget.ImageView
import android.widget.SeekBar
import androidx.core.view.ViewCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.SpeechRateAndPitchActor
import com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.calls.CallSettingsFragment
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.talkback.licensing.AccountCenterActivity
import com.google.android.accessibility.talkback.notifications.NotificationHistoryFragment
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.talkback.preference.base.BackupItemsFragment
import com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment
import com.google.android.accessibility.talkback.remotecontrol.RemoteControlFragment
import com.google.android.accessibility.talkback.selector.SelectorController
import com.google.android.accessibility.talkback.update.UpdatesFragment
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.VoiceProfiles
import com.google.android.accessibility.utils.preference.PreferencesActivity

internal class TopicPractice(
  private val host: MeridianTutorialActivity,
  private val topic: Topic,
  private val mapping: GestureShortcutMapping,
) {
  private var stage = 0
  private var away = false
  private var stopped = false
  private var editor: EditingPractice? = null
  private var binding: BindingPractice? = null
  private var resetRate: (() -> Unit)? = null
  private var socialTask: AppPractice? = null
  private var source: TalkBackService? = null
  private val observer = object : AccessibilityEventListener {
    override fun getEventTypes(): Int = when (topic) {
      Topic.STORE -> AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
      Topic.SWITCH -> AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
      Topic.ARTICLE -> AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY
      Topic.SOCIAL -> AccessibilityEvent.TYPE_VIEW_CLICKED or AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED or
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED
      else -> 0
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent, eventId: EventId?) {
      if (!stopped) this@TopicPractice.event(event)
    }
  }
  private var observed = false
  private var appLaunched = false
  private var task: View? = null

  fun render() {
    host.screen(topic.title)
    when (topic) {
      Topic.SWITCH -> switchApps()
      Topic.RATE -> rate()
      Topic.EDIT -> {
        editor = EditingPractice(host, ::settings, mapping)
        editor?.render()
      }
      Topic.NOTICES -> notices()
      Topic.CALL -> preferenceTask("Cài đặt cuộc gọi", CallSettingsFragment::class.java,
        "Tìm mục đọc tên người gọi. Nghe trạng thái rồi quay lại. Bạn không cần gọi thử.",
        listOf("pref_call_announce" to "Khi bật, Meridian đọc tên hoặc số người gọi. Hãy quay lại bài học."))
      Topic.ARTICLE -> article()
      Topic.SOCIAL -> social()
      Topic.ASSISTANT -> assistant()
      Topic.IMAGE -> image()
      Topic.GESTURE -> {
        binding = BindingPractice(host, mapping)
        binding?.render()
      }
      Topic.STORE -> {
        host.label("Tìm một tiện ích đã cài và mở thử. Nếu chưa cài, chỉ tìm đến nút Cài đặt rồi quay lại.")
        host.button("Mở Kho Meridian") { showStore() }
      }
      Topic.ACCOUNT -> account()
      Topic.BACKUP -> preferenceTask("Sao lưu từng mục", BackupItemsFragment::class.java,
        "Tìm Cử chỉ trong danh sách sao lưu. Chỉ nghe tên mục, không kích hoạt.",
        listOf(host.getString(R.string.pref_backup_item_gestures_key) to
          "Đây là nơi lưu cử chỉ để khôi phục sau này. Đồng bộ dùng để chuyển dữ liệu giữa các máy. Hãy quay lại."))
      Topic.REMOTE -> preferenceTask("Điều khiển từ xa", RemoteControlFragment::class.java,
        "Tìm mục cho phép máy khác điều khiển. Chỉ nghe tên mục, không tạo mã.",
        listOf(
          "pref_remote_control_host" to "Máy này sẽ nhận hỗ trợ. Tiếp theo, tìm mục kết nối máy khác.",
          "pref_remote_control_connect" to "Máy này sẽ hỗ trợ máy khác. Tìm trạng thái kết nối.",
          "pref_remote_control_status" to "Đây là trạng thái phiên hỗ trợ. Dùng Quay lại để kết thúc.",
        ))
    }
    host.navigation()
  }

  private fun say(text: String) = TutorialVoice.speakAfterFocus(host, text, 450)
  private fun complete(result: String) {
    host.screen(topic.title)
    host.label(result)
    host.navigation()
    say(result)
  }

  private fun serviceAction(res: Int) {
    val service = TalkBackService.getInstance()
    if (service == null) {
      host.instruction("Hãy bật Meridian để thực hành lệnh này.")
      return
    }
    service.performCatalogAction(host.getString(res))
  }

  private fun launch(intent: Intent, prompt: String = "") {
    away = true
    runCatching { host.startActivity(intent) }.onFailure {
      away = false
      SettingsTourController.stopTour(host)
      socialTask = null
      host.instruction("Chưa mở được mục này. Bạn có thể thử lại hoặc đóng bài.")
    }
    if (away && prompt.isNotEmpty()) host.later(700) { if (away) say(prompt) }
  }

  private fun settings(type: Class<*>, prompt: String) {
    launch(Intent(host, TalkBackPreferencesActivity.TalkBackSubSettings::class.java)
      .putExtra(PreferencesActivity.FRAGMENT_NAME, type.name), prompt)
  }

  private fun preferenceTask(name: String, type: Class<*>, intro: String, steps: List<Pair<String, String>>) {
    host.label(intro)
    host.button(name) {
      observed = false
      SettingsTourController.beginPractice(steps) { observed = true }
      settings(type, intro)
    }
  }

  private fun switchApps() {
    if (stage == 0) {
      preferenceTask("Cài đặt Meridian", TalkBackPreferenceFragment::class.java,
        "Vuốt hai ngón tay lên để cuộn danh sách. Tìm Trung tâm tài khoản ở cuối rồi quay lại.",
        listOf("pref_account_center" to "Bạn đã đến Trung tâm tài khoản. Dùng Quay lại để tập đổi ứng dụng."))
    } else {
      host.label("Mở Ứng dụng gần đây. Chọn một ứng dụng khác, rồi mở lại Ứng dụng gần đây và chọn Meridian.")
      host.button("Ứng dụng gần đây") {
        if (TalkBackService.getInstance()?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) != true) {
          host.instruction("Hãy dùng nút Ứng dụng gần đây của Android.")
        }
      }
    }
  }

  private fun notices() {
    if (stage == 0) {
      host.label("Mở bảng thông báo Android. Nghe một mục rồi dùng Quay lại để đóng bảng.")
      host.button("Mở bảng thông báo của hệ thống") {
        if (TalkBackService.getInstance()?.openSystemNotificationShade() == true) {
          stage = 1
        } else host.instruction("Chưa mở được bảng thông báo. Kiểm tra Meridian rồi thử lại.")
      }
    } else {
      host.label("Mở lịch sử của Meridian. Nếu chưa có thông báo, bạn vẫn có thể quay lại để kết thúc.")
      host.button("Lịch sử thông báo") { settings(NotificationHistoryFragment::class.java, "") }
    }
  }

  fun permissionResult() { editor?.permissionResult() }

  fun windowReturned() {
    if (topic == Topic.NOTICES && stage == 1) {
      stage = 2
      render()
      say("Bạn đã đóng bảng thông báo. Bây giờ hãy mở Lịch sử thông báo.")
    }
  }

  private fun account() {
    if (stage == 0) {
      host.label("Nghe trạng thái tài khoản rồi quay lại. Khi mất mạng, hãy thử lại khi có kết nối. Chỉ đăng nhập lại khi Meridian yêu cầu.")
      host.button("Trung tâm tài khoản") { launch(Intent(host, AccountCenterActivity::class.java)) }
    } else {
      host.label("Mở Cập nhật và chờ kết quả. Bản Meridian cập nhật ứng dụng chính. Bản tiện ích chỉ cập nhật gói được nêu tên. Bạn không cần cài thử.")
      host.button("Cập nhật") { settings(UpdatesFragment::class.java, "") }
    }
  }

  private fun assistant() {
    if (!MeridianAssistantIntegration.isInstalled(host)) {
      host.label("Chưa có Trợ lý Meridian. Bạn có thể tìm tiện ích này trong Kho Meridian.")
      host.button("Mở Kho Meridian") { showStore() }
      return
    }
    val instruction = host.label("Mở trợ lý ngoại tuyến. Khi nghe tín hiệu, hỏi “Bây giờ là mấy giờ?”.")
    host.button("Mở trợ lý ngoại tuyến") {
      if (TalkBackService.getInstance() != null) {
        instruction.text = "Sau khi nghe câu trả lời, mở lại trợ lý và nói “Mở Đồng hồ”. Khi Đồng hồ mở, hãy quay lại Meridian."
      }
      serviceAction(R.string.shortcut_value_voice_commands)
    }
  }

  private fun social() {
    host.label("Chọn một ứng dụng để thực hành. Hãy dùng tin đã đọc và cuộc trò chuyện không có bản nháp.")
    for (script in PracticeApp.values()) {
      val name = script.label
      val intent = script.packages.firstNotNullOfOrNull { host.packageManager.getLaunchIntentForPackage(it) }
      when {
        intent == null -> host.label("$name chưa được cài.")
        !PluginManager.isInstalled(host, script.plugin) -> host.label("Cần gói hỗ trợ $name trong Kho Meridian.")
        else -> host.button(name) {
          socialTask = AppPractice(script)
          launch(intent, script.entry)
        }
      }
    }
  }

  private fun image() {
    host.label("Tìm Ảnh mẫu. Chạm nhanh hai lần để nghe mô tả. Nếu đang dùng dịch vụ trực tuyến, ảnh mẫu có thể được gửi đến dịch vụ đó.")
    val sample = object : ImageView(host) {
      private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
      override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        canvas.scale(width / 600f, height / 360f)
        canvas.drawColor(0xfffaf4e8.toInt())
        brush.color = 0xff144f92.toInt()
        canvas.drawRoundRect(36f, 77f, 296f, 301f, 13f, 13f, brush)
        brush.color = 0xfffdfdfd.toInt()
        canvas.drawRect(59f, 272f, 296f, 291f, brush)
        canvas.drawRect(89f, 131f, 242f, 171f, brush)
        brush.color = 0xffb1362b.toInt()
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = 20f
        canvas.drawCircle(497f, 190f, 53f, brush)
        brush.style = Paint.Style.FILL
        canvas.drawRoundRect(336f, 96f, 493f, 288f, 24f, 24f, brush)
        brush.color = 0xfffaf4e8.toInt()
        canvas.drawOval(344f, 89f, 485f, 125f, brush)
        canvas.restore()
      }
    }
    sample.minimumHeight = host.dp(220)
    sample.contentDescription = "Ảnh mẫu"
    sample.setOnClickListener { serviceAction(R.string.shortcut_value_describe_image) }
    host.add(sample)
  }

  private fun rate() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(host)
    val profile = VoiceProfiles.activeId(prefs)
    val key = if (profile.isEmpty()) host.getString(R.string.pref_speech_rate_key)
      else VoiceProfiles.key(profile, VoiceProfiles.RATE)
    val actor = SpeechRateAndPitchActor(host)
    val initial = actor.speechRatePercentage
    val previous = prefs.getString(key, null)
    val seekKey = host.getString(R.string.pref_speech_rate_seekbar_key_int)
    val oldSeek = prefs.all[seekKey] as? Int
    val trial = if (initial < 590) initial + 10 else initial - 10
    var changed: String? = null
    fun restore() {
      val applied = changed ?: return
      if (prefs.getString(key, null) == applied) {
        val edit = prefs.edit().putString(key, previous)
        if (profile.isEmpty()) {
          if (oldSeek == null) edit.remove(seekKey) else edit.putInt(seekKey, oldSeek)
        }
        edit.apply()
      }
      changed = null
    }
    resetRate = { restore() }
    val direction = if (trial > initial) "tăng" else "giảm"
    val sample = "Hôm nay trời mát."
    host.label("Tốc độ hiện tại là $initial phần trăm. Nghe thử, rồi $direction một mức để so sánh.")
    val slider = SeekBar(host)
    slider.contentDescription = "Tốc độ đọc"
    slider.max = 1
    slider.progress = if (trial > initial) 0 else 1
    val start = slider.progress
    slider.isEnabled = false
    ViewCompat.setStateDescription(slider, "$initial phần trăm")
    host.button("Nghe thử") {
      slider.isEnabled = true
      host.instruction("$sample Hãy $direction tốc độ một mức.", false)
      host.speakSample(sample)
    }
    slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
      override fun onProgressChanged(bar: SeekBar?, value: Int, user: Boolean) {
        if (!user || !slider.isEnabled) return
        if (value == start) {
          restore()
          ViewCompat.setStateDescription(slider, "$initial phần trăm")
          slider.isEnabled = false
          host.instruction("Đã trở về tốc độ ban đầu, $initial phần trăm.")
        } else if (VoiceProfiles.activeId(prefs) == profile && prefs.getString(key, null) == previous) {
          actor.setSpeechRatePercent(trial)
          ViewCompat.setStateDescription(slider, "$trial phần trăm")
          changed = prefs.getString(key, null)
          host.instruction("Hãy đưa tốc độ về $initial phần trăm.", false)
          host.later(300) {
            if (changed != null && host.hasWindowFocus()) host.speakSample("$sample Hãy đưa tốc độ về $initial phần trăm.")
          }
        } else {
          slider.isEnabled = false
          host.instruction("Cấu hình giọng đã thay đổi. Hãy mở lại bài để nghe tốc độ mới.")
        }
      }
      override fun onStartTrackingTouch(bar: SeekBar?) {}
      override fun onStopTrackingTouch(bar: SeekBar?) {}
    })
    host.add(slider)
  }

  private fun article() {
    host.label("Chọn công cụ Tiêu đề. Di chuyển đến phần Cách chăm sóc cây, rồi chọn câu ngay bên dưới.")
    fun heading(name: String) = host.label(name).also { ViewCompat.setAccessibilityHeading(it, true) }
    heading("Trồng cây trong nhà")
    host.label("Một chậu cây nhỏ có thể đặt bên cửa sổ. Trước khi trồng, hãy tìm hiểu lượng ánh sáng mà cây cần.")
    heading("Chọn vị trí")
    host.label("Hãy quan sát nắng vào buổi sáng và buổi chiều. Tránh để lá chạm vào kính khi trời nắng gắt.")
    heading("Chuẩn bị chậu")
    host.label("Đặt một chiếc đĩa bên dưới chậu có lỗ thoát nước. Đổ đất vừa đủ để rễ có chỗ phát triển.")
    val goalHeading = heading("Cách chăm sóc cây")
    val sentence = host.label("Tưới nước khi đất khô.")
    task = sentence
    host.watch(goalHeading) {
      if (stage == 0 && SelectorController.getCurrentSetting(host) == SelectorController.Setting.GRANULARITY_HEADINGS) {
        stage = 1
        host.instruction("Đến câu tiếp theo rồi chuyển công cụ đọc sang Từ.")
      }
    }
    host.watch(sentence) {
      if (stage == 1) {
        stage = 2
        host.instruction("Chọn Từ rồi đọc lần lượt đến cuối câu.")
      }
    }
    heading("Theo dõi lá")
    host.label("Mỗi tuần, kiểm tra mặt dưới của lá và lau bụi nhẹ nhàng bằng khăn ẩm.")
  }

  fun gesture(id: Int, action: String): Boolean {
    if (topic == Topic.NOTICES && stage == 0 &&
      action == com.google.android.accessibility.talkback.commands.ExtendedCommandActions.ACTION_OPEN_NOTIFICATION_LIST) {
      stage = 1
    }
    binding?.gesture(id, action)
    return false
  }

  fun event(event: AccessibilityEvent) {
    if (stopped || event.isPassword) return
    if (topic == Topic.STORE && !observed && host.hasWindowFocus() &&
      event.packageName?.toString() == host.packageName) {
      val primary = event.source ?: return
      if (primary.viewIdResourceName?.substringAfterLast('/') != "detail_primary_button") return
      val name = primary.text?.toString() ?: return
      if (name.startsWith(host.getString(R.string.keyboard_store_btn_install_short))) {
        observed = true
        say("Bạn đã tìm được nút Cài đặt. Dùng Quay lại, bạn không cần cài tiện ích để học tiếp.")
      } else if (name == host.getString(R.string.keyboard_store_btn_open_short)) {
        observed = true
        say("Tiện ích đã có trên máy. Chạm nhanh hai lần để mở rồi quay lại Meridian.")
      }
      return
    }
    if (away) socialTask?.observe(event)?.let { say(it) }
    val type = event.eventType
    if (topic == Topic.ARTICLE && host.hasWindowFocus() && stage == 2 && task?.let(host::focused) == true &&
      type == AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY &&
      event.movementGranularity == 2 && event.toIndex >= "Tưới nước khi đất khô".length) {
      stage = 3
      say("Bạn đã đọc đến cuối câu.")
    }
    if (topic == Topic.SWITCH && stage == 1 && !host.hasWindowFocus() &&
      type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
      val pkg = event.packageName?.toString() ?: return
      if (pkg != host.packageName && pkg != "com.android.systemui" && !pkg.contains("launcher")) appLaunched = true
    }
  }

  fun resume() {
    if (stopped) return
    if (observer.getEventTypes() != 0 && source == null) {
      source = TalkBackService.getInstance()
      source?.addEventListener(observer)
    }
    if (topic == Topic.RATE && resetRate == null) render()
    editor?.resume()
    binding?.resume()
    if (topic == Topic.SWITCH && stage == 1 && appLaunched) {
      stage = 2
      appLaunched = false
      complete("Bạn đã chuyển ứng dụng và trở về Meridian.")
    }
    if (!away) return
    away = false
    when (topic) {
      Topic.SOCIAL -> {
        val done = socialTask?.done == true
        socialTask = null
        if (done) complete("Bạn đã thực hành và quay lại Meridian.")
        else say("Bạn đã trở về. Có thể chọn lại ứng dụng để tiếp tục.")
      }
      Topic.SWITCH -> {
        SettingsTourController.stopTour(host)
        if (observed) {
          stage = 1
          render()
          say("Mở Ứng dụng gần đây, chọn ứng dụng khác rồi dùng Ứng dụng gần đây để trở về Meridian.")
        } else say("Hãy tìm Trung tâm tài khoản ở cuối danh sách cài đặt.")
      }
      Topic.NOTICES -> complete("Bạn đã biết nơi xem lại thông báo.")
      Topic.CALL, Topic.REMOTE, Topic.BACKUP -> {
        SettingsTourController.stopTour(host)
        if (observed) complete("Bạn đã tìm đúng mục và quay lại.")
      }
      Topic.ACCOUNT -> if (stage++ == 0) {
        render()
        say("Tiếp theo, mở Cập nhật và nghe kết quả kiểm tra.")
      }
      else -> Unit
    }
  }

  private fun showStore() {
    observed = false
    host.showStore()
  }

  fun pause() {
    editor?.pause()
    if (topic == Topic.RATE) {
      resetRate?.invoke()
      resetRate = null
    }
  }

  fun dispose() {
    stopped = true
    resetRate?.invoke()
    editor?.dispose()
    binding?.dispose()
    source?.postRemoveEventListener(observer)
    source = null
    socialTask = null
    SettingsTourController.stopTour(host)
  }
}
