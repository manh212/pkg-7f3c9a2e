package com.google.android.accessibility.talkback.tutorial

import android.accessibilityservice.AccessibilityService as Gesture
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import android.widget.TextView
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.talkback.selector.NavigationMode

internal class BasicPractice(
  private val host: MeridianTutorialActivity,
  private val mapping: GestureShortcutMapping,
  private val progress: LessonProgress,
) {
  private var target: View? = null
  private var items = emptyList<View>()
  private var motion = 0
  private var selected = false
  private var active = true
  private var waitingRead = false
  private var startedRead = false
  private var playing = false
  private var speechId = 0
  private var pending = false
  var usingSample = false
    private set
  private val skill get() = progress.step?.skill

  private fun direction(id: Int): Int = when (id) {
    Gesture.GESTURE_SWIPE_LEFT -> R.string.shortcut_value_selected_setting_previous_action
    Gesture.GESTURE_SWIPE_RIGHT -> R.string.shortcut_value_selected_setting_next_action
    Gesture.GESTURE_SWIPE_UP -> R.string.shortcut_value_select_previous_setting
    Gesture.GESTURE_SWIPE_DOWN -> R.string.shortcut_value_select_next_setting
    else -> 0
  }

  private fun gestureLabel(step: Skill): String {
    if (step.command == 0) return ""
    val modeTwo = NavigationMode.isModeTwo(host)
    val override = if (modeTwo) (Gesture.GESTURE_SWIPE_UP..Gesture.GESTURE_SWIPE_RIGHT).firstOrNull { direction(it) == step.command } else null
    if (override != null) return GestureShortcutMapping.getGestureString(host, override).orEmpty()
    val action = host.getString(step.command)
    val label = mapping.getGestureFromActionKey(action)
    val overridden = modeTwo && (Gesture.GESTURE_SWIPE_UP..Gesture.GESTURE_SWIPE_RIGHT).any { mapping.getActionKeyFromGestureId(it) == action }
    if (!label.isNullOrBlank() && !overridden) return label
    usingSample = true
    return GestureShortcutMapping.getGestureString(host, step.sample).orEmpty()
  }

  fun render(result: String = "") {
    host.save(progress)
    selected = false
    usingSample = false
    pending = false
    target = null
    items = emptyList()
    destination = null
    val step = progress.step
    val number = progress.index + 1
    val title = "Bài $number trên 6. ${progress.lesson.title}."
    if (step == null) {
      if (progress.last) {
        host.close(graduated = true)
        return
      }
      val message = "$result Đã xong bài $number. Chọn Tiếp theo.".trim()
      host.screen(message)
      TutorialVoice.speakAfterFocus(host, message, 350)
    } else {
      val gesture = gestureLabel(step.skill)
      val prefix = if (usingSample) "Cử chỉ mẫu, chỉ dùng trong bài này. " else ""
      val task = step.prompt.replace("%s", gesture).replaceFirstChar { it.uppercase() }
      val message = listOf(result, if (progress.position == 0) title else "", prefix + task)
        .filter { it.isNotBlank() }.joinToString(" ")
      host.screen(message)
      practice(step.skill)
      if (step.skill == Skill.STOP) {
        startPassage(message)
      } else if (step.skill != Skill.FIND && target != null) {
        host.focus(requireNotNull(target))
        TutorialVoice.speakAfterFocus(host, message)
      } else {
        host.instruction(message)
      }
    }
    host.navigation(progress) { delta ->
      if (progress.changeLesson(delta)) {
        stopPassage()
        render()
      }
    }
  }

  private fun practice(current: Skill) {
    when (current) {
      Skill.FIND, Skill.OPEN -> {
        val clock = host.button("Đồng hồ") {
          if (skill == Skill.OPEN) pass(Skill.OPEN, "Bảy giờ sáng.") else wrong()
        }
        target = clock
        if (current == Skill.FIND) {
          clock.setOnHoverListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
              event.actionMasked == MotionEvent.ACTION_HOVER_MOVE) pass(Skill.FIND)
            false
          }
          clock.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) pass(Skill.FIND)
            false
          }
        }
      }
      Skill.FORWARD, Skill.LAST, Skill.PREVIOUS -> {
        val names = listOf("Điện thoại", "Tin nhắn", "Danh bạ")
        items = names.map { name -> host.button(name) { wrong() } }
        target = items[progress.position]
        destination = items[if (current == Skill.LAST) 2 else 1]
        items.forEach { item ->
          host.watch(item) {
            if (moving && destination === item) skill?.let { pass(it) }
          }
        }
      }
      Skill.BACK -> target = host.label("Trang mẫu. Lịch hẹn hôm nay.")
      Skill.STOP -> target = host.button("Nghe đoạn văn mẫu") { startPassage("") }
      Skill.LETTER -> target = host.label("Hẹn lúc ba giờ")
      Skill.SLIDER -> {
        val slider = SeekBar(host).apply {
          contentDescription = "Âm lượng mẫu"
          max = 100
          progress = 50
          minimumHeight = host.dp(48)
          setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, user: Boolean) {
              if (user && value > 50) pass(current, "Đã tăng âm lượng mẫu.")
              else if (user && value < 50) {
                bar?.progress = 50
                wrong()
              }
            }
            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {}
          })
        }
        host.watch(slider)
        host.add(slider)
        target = slider
      }
      Skill.PIN, Skill.ANSWER -> {
        target = host.button(if (current == Skill.PIN) "Minh. Hẹn gặp lúc ba giờ." else "Lan đang gọi") {
          if (!selected) wrong() else pass(current,
            if (current == Skill.PIN) "Đã ghim tin mẫu." else "Đã trả lời cuộc gọi mẫu.")
        }
      }
      Skill.WORD -> target = host.label("Ký tự")
      Skill.READ -> target = host.label("Sáng nay, trời trong và mát. Ngoài sân, chim hót trên cành. Một ngày mới bắt đầu.")
      Skill.MENU -> Unit
      Skill.DISMISS -> {
        target = host.button("Đọc từ đầu") { host.instruction("Đây là menu mẫu. Dùng Quay lại để đóng.") }
        host.button("Cài đặt Meridian") { host.instruction("Đây là menu mẫu. Dùng Quay lại để đóng.") }
      }
    }
  }

  private var moving = false
  private var destination: View? = null

  private fun startPassage(intro: String) {
    val token = ++speechId
    fun play() {
      if (!active || token != speechId || skill != Skill.STOP) return
      playing = true
      TutorialVoice.speak(host, "Buổi sáng, tôi mở cửa sổ. Gió nhẹ đưa hương hoa vào phòng. Tôi nghe tiếng chim trên cành cây và tiếng những bước chân ngoài ngõ.", false) {
        if (token == speechId) playing = false
      }
    }
    if (intro.isEmpty()) play() else TutorialVoice.speakAfterFocus(host, intro) { play() }
  }

  private fun stopPassage() {
    speechId++
    playing = false
    TutorialVoice.stop(host)
  }

  fun pause() {
    active = false
    moving = false
    waitingRead = false
    startedRead = false
    stopPassage()
  }

  fun resume() {
    val redraw = pending && !active
    active = true
    if (redraw) render()
  }

  private fun wrong() {
    if (pending) return
    progress.mistake()?.let { TutorialVoice.speakAfterFocus(host, it, 350) }
  }

  private fun pass(expected: Skill, result: String = "") {
    if (pending || !active || skill != expected) return
    pending = true
    moving = false
    if (!progress.complete(expected)) return
    host.save(progress)
    host.later {
      if (!active) return@later
      val next = progress.step
      when {
        expected == Skill.FIND && next != null -> {
          target?.setOnHoverListener(null)
          target?.setOnTouchListener(null)
          pending = false
          host.instruction(next.prompt)
        }
        items.isNotEmpty() && next != null -> {
          pending = false
          target = destination
          destination = items[if (next.skill == Skill.LAST) 2 else 1]
          usingSample = false
          val gesture = gestureLabel(next.skill)
          val sample = if (usingSample) "Cử chỉ mẫu, chỉ dùng trong bài này. " else ""
          host.instruction(sample + next.prompt.replace("%s", gesture).replaceFirstChar { it.uppercase() })
        }
        else -> render(result)
      }
    }
  }

  fun back(): Boolean {
    val current = skill ?: return false
    if (current != Skill.BACK && current != Skill.DISMISS) return false
    pass(current)
    return true
  }

  fun reading(reading: Boolean) {
    if (!waitingRead || skill != Skill.READ || !active) return
    if (reading) startedRead = true else if (startedRead) {
      waitingRead = false
      pass(Skill.READ)
    }
  }

  fun gesture(id: Int, action: String): Boolean {
    val current = skill ?: return false
    if (pending || current.command == 0 || !active) return false
    val modeAction = if (NavigationMode.isModeTwo(host)) direction(id) else 0
    val resolved = if (modeAction == 0) action else host.getString(modeAction)
    val matches = if (usingSample) id == current.sample else resolved == host.getString(current.command)
    val focus = target?.let(host::focused) == true
    if (!matches) {
      if (id == Gesture.GESTURE_DOUBLE_TAP || resolved == host.getString(R.string.shortcut_value_back)) return false
      if (resolved == host.getString(R.string.shortcut_value_next) ||
        resolved == host.getString(R.string.shortcut_value_previous)) return false
      if (id > 0 && !startedRead && current != Skill.STOP && (focus || current == Skill.MENU)) wrong()
      return false
    }
    when (current) {
      Skill.FORWARD, Skill.LAST, Skill.PREVIOUS -> {
        if (!focus) return false
        moving = true
        val move = ++motion
        host.later(800) { if (move == motion) moving = false }
        if (usingSample) destination?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        return usingSample
      }
      Skill.BACK, Skill.DISMISS -> return back()
      Skill.STOP -> {
        if (playing) {
          stopPassage()
          TalkBackService.getInstance()?.interruptAllFeedback(false)
          pass(current)
        } else wrong()
      }
      Skill.MENU -> pass(current)
      Skill.READ -> {
        if (!focus) {
          wrong()
          return true
        }
        waitingRead = true
        TutorialVoice.stop(host)
        if (usingSample) TalkBackService.getInstance()?.performCatalogAction(host.getString(current.command))
        return usingSample
      }
      else -> {
        if (!focus) return false
        when (current) {
          Skill.LETTER -> {
            val line = target as TextView
            line.setText(line.text, TextView.BufferType.SPANNABLE)
            android.text.Selection.setSelection(line.text as android.text.Spannable, 1)
            pass(current, line.text[1].toString() + ".")
          }
          Skill.SLIDER -> {
            (target as SeekBar).progress = 60
            pass(current, "60 phần trăm.")
          }
          Skill.PIN, Skill.ANSWER -> {
            selected = true
            val label = if (current == Skill.PIN) "Ghim" else "Trả lời"
            (target as TextView).text = label
            host.instruction("$label. Chạm nhanh hai lần để thực hiện.")
          }
          Skill.WORD -> {
            (target as TextView).text = "Từ"
            pass(current, "Đã chọn Từ. Cùng một cử chỉ có thể làm những việc khác nhau.")
          }
          else -> return false
        }
      }
    }
    return true
  }
}
