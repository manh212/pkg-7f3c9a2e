package com.google.android.accessibility.talkback.tutorial

import android.Manifest
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.text.InputType
import android.view.View
import android.widget.Button
import androidx.core.widget.doAfterTextChanged
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.dictation.DictationFragment
import com.google.android.accessibility.talkback.dictation.DictationSettings
import com.google.android.accessibility.talkback.dictation.SodaModels
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.talkback.selector.NavigationMode
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText

internal enum class EditStep { INPUT, FIX, SELECT, COPY, CLEAR, PASTE, CUT, RESTORE, DONE }

internal class WritingLesson {
  var step = EditStep.INPUT
    private set

  fun accept(raw: String, selected: Boolean = false, copied: Boolean = false): Boolean {
    val value = raw.trim().lowercase().trimEnd('.', '!', '?')
      .replace(Regex("\\s+"), " ").replace(" 3 ", " ba ").replace(" 4 ", " bốn ")
    val correct = "hẹn lúc bốn giờ"
    val next = when (step) {
      EditStep.INPUT -> if (value == "hẹn lúc ba giờ") EditStep.FIX else null
      EditStep.FIX -> if (value == correct) EditStep.SELECT else null
      EditStep.SELECT -> if (value == correct && selected) EditStep.COPY else null
      EditStep.COPY -> if (value == correct && copied) EditStep.CLEAR else null
      EditStep.CLEAR -> if (raw.isEmpty()) EditStep.PASTE else null
      EditStep.PASTE -> if (value == correct) EditStep.CUT else null
      EditStep.CUT -> if (value == "hẹn lúc") EditStep.RESTORE else null
      EditStep.RESTORE -> if (value == correct) EditStep.DONE else null
      EditStep.DONE -> null
    } ?: return false
    step = next
    return true
  }
}

internal class EditingPractice(
  private val host: MeridianTutorialActivity,
  private val settings: (Class<*>, String) -> Unit,
  private val mapping: GestureShortcutMapping,
) {
  private val lesson = WritingLesson()
  private val clipboard = host.getSystemService(ClipboardManager::class.java)
  private lateinit var field: KeyboardSafeEditText
  private lateinit var setup: Button
  private var listening = false
  private var requestedSetup = false
  private var disposed = false
  private val copyListener = ClipboardManager.OnPrimaryClipChangedListener {
    if (listening && lesson.step == EditStep.COPY && host.hasWindowFocus()) {
      host.later(70) {
        if (listening && lesson.step == EditStep.COPY && host.hasWindowFocus()) {
          val item = runCatching { clipboard?.primaryClip }.getOrNull()
          if (item != null && item.itemCount == 1 && item.getItemAt(0).text?.toString() == field.text.toString()) {
            update(copied = true)
          }
        }
      }
    }
  }

  private fun hasMic() = host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

  private fun missingData(): Boolean {
    val mode = DictationSettings.recognition(SharedPreferencesUtils.getSharedPreferences(host))
    return when (mode) {
      DictationSettings.Recognition.SODA -> !FeaturePlugins.isInstalled(host, FeaturePlugins.DICTATION) ||
        !SodaModels.get(host).isInstalled()
      DictationSettings.Recognition.ZIPFORMER -> !FeaturePlugins.isInstalled(host, FeaturePlugins.DICTATION) ||
        !ZipformerModels.get(host).isInstalled()
      else -> false
    }
  }

  fun render() {
    field = object : KeyboardSafeEditText(host) {
      override fun onSelectionChanged(start: Int, end: Int) {
        super.onSelectionChanged(start, end)
        if (lesson.step == EditStep.SELECT && start != end) {
          post { if (!disposed) update() }
        }
      }
    }.apply {
      hint = "Ô nhập thực hành"
      inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
      isSaveEnabled = false
      minLines = 2
    }
    setup = host.button("Thiết lập nhập bằng giọng nói") {
      requestedSetup = true
      if (!hasMic()) {
        host.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 382)
      } else {
        settings(DictationFragment::class.java, "Tìm dữ liệu giọng nói cần tải. Khi sẵn sàng, quay lại ô nhập.")
      }
    }
    host.add(field)
    field.doAfterTextChanged {
      if (lesson.step == EditStep.INPUT) {
        host.later(700) {
          if (lesson.step == EditStep.INPUT) update()
        }
      } else update()
    }
    prompt()
  }

  private fun update(copied: Boolean = false) {
    if (disposed) return
    val content = field.text?.toString().orEmpty()
    val selected = content.isNotEmpty() && minOf(field.selectionStart, field.selectionEnd) == 0 &&
      maxOf(field.selectionStart, field.selectionEnd) == content.length
    if (lesson.accept(content, selected, copied)) prompt()
  }

  private fun prompt() {
    val input = lesson.step == EditStep.INPUT
    val needsMic = input && !hasMic()
    val needsData = input && !needsMic && missingData()
    setup.visibility = if (needsMic || needsData) View.VISIBLE else View.GONE
    val directions = if (NavigationMode.isModeTwo(host)) "vuốt trái hoặc phải" else {
      listOf(R.string.shortcut_value_selected_setting_previous_action, R.string.shortcut_value_selected_setting_next_action)
        .mapNotNull { mapping.getGestureFromActionKey(host.getString(it)) }
        .joinToString(" hoặc ").ifBlank { "dùng bộ điều hướng Thao tác" }
    }
    val text = when (lesson.step) {
      EditStep.INPUT -> when {
        requestedSetup && (needsMic || needsData) ->
          "Bạn có thể gõ câu “Hẹn lúc ba giờ” để tiếp tục học sửa chữ."
        needsMic -> "Cần quyền micro để nhập bằng giọng nói. Chọn Thiết lập để cấp quyền, hoặc gõ “Hẹn lúc ba giờ”."
        needsData -> "Cần tải dữ liệu giọng nói. Chọn Thiết lập để tải, hoặc gõ “Hẹn lúc ba giờ”."
        else -> {
          val gesture = if (NavigationMode.isModeTwo(host)) "vuốt sang phải"
            else mapping.getGestureFromActionKey(host.getString(R.string.shortcut_value_selected_setting_next_action))
              ?: "dùng lệnh chuyển đến thao tác tiếp theo"
          "Chạm vào ô nhập. Trong bộ điều hướng Thao tác, $gesture đến Nhập bằng giọng nói. Chạm nhanh hai lần, nói “Hẹn lúc ba giờ”, rồi chạm hai lần để dừng. Bạn cũng có thể gõ câu này."
        }
      }
      EditStep.FIX -> "Trong ô nhập, $directions để tìm Chỉnh sửa chi tiết. Chạm nhanh hai lần. Trong Chia theo, chọn Từ. Mở từ ba hoặc số 3. Sửa thành bốn, chọn OK rồi Lưu."
      EditStep.SELECT -> "Sao chép và cắt sẽ thay nội dung đang chờ dán trên máy. Trong ô nhập, tìm lệnh Chọn tất cả rồi chạm nhanh hai lần."
      EditStep.COPY -> "Đã chọn cả câu. Tìm Sao chép rồi chạm nhanh hai lần."
      EditStep.CLEAR -> "Câu đã được sao chép. Tìm Xóa tất cả nội dung trong ô nhập liệu. Chạm nhanh hai lần để xóa câu mẫu."
      EditStep.PASTE -> "Ô đã trống. Chọn Dán để đưa câu vừa sao chép trở lại."
      EditStep.CUT -> "Mở Chỉnh sửa chi tiết. Chia theo Từ, dùng lệnh Chọn trên từ bốn rồi từ giờ. Trong Thêm, chọn Cắt phần đã chọn rồi Lưu."
      EditStep.RESTORE -> "Câu còn lại là Hẹn lúc. Đưa con trỏ đến cuối câu, thêm một dấu cách rồi chọn Dán."
      EditStep.DONE -> "Bạn đã dán lại đúng cụm bốn giờ. Sao chép giữ nguyên chữ, còn cắt lấy chữ ra khỏi ô."
    }
    host.instruction(text)
  }

  fun permissionResult() {
    if (disposed || lesson.step != EditStep.INPUT) return
    requestedSetup = !hasMic()
    prompt()
  }

  fun resume() {
    if (!listening) {
      clipboard?.addPrimaryClipChangedListener(copyListener)
      listening = true
    }
    if (requestedSetup && lesson.step == EditStep.INPUT && hasMic()) prompt()
  }

  fun pause() {
    if (listening) clipboard?.removePrimaryClipChangedListener(copyListener)
    listening = false
  }

  fun dispose() {
    disposed = true
    pause()
  }
}
