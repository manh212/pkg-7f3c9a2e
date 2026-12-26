package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.talkback.gesture.ReverseSwipeSettings
import com.google.android.accessibility.talkback.selector.NavigationMode
import com.google.android.accessibility.utils.SharedPreferencesUtils

data class DirectionGestureLabels(
  val moveNext: String,
  val movePrevious: String,
  val actNext: String,
  val actPrevious: String,
  val switchControlNext: String,
  val switchControlPrevious: String,
  val switchGroupNext: String,
  val switchGroupPrevious: String,
)

object TutorialGestureFormatter {
  fun resolveDirectionLabels(
    reverseSwipes: Boolean,
    modeTwo: Boolean,
    english: Boolean = false,
  ): DirectionGestureLabels {
    val horizNext =
      if (reverseSwipes) {
        if (english) "swipe down with one finger" else "vuốt một ngón xuống"
      } else {
        if (english) "swipe right with one finger" else "vuốt một ngón sang phải"
      }
    val horizPrev =
      if (reverseSwipes) {
        if (english) "swipe up with one finger" else "vuốt một ngón lên"
      } else {
        if (english) "swipe left with one finger" else "vuốt một ngón sang trái"
      }
    val vertNext =
      if (reverseSwipes) {
        if (english) "swipe right with one finger" else "vuốt một ngón sang phải"
      } else {
        if (english) "swipe down with one finger" else "vuốt một ngón xuống"
      }
    val vertPrev =
      if (reverseSwipes) {
        if (english) "swipe left with one finger" else "vuốt một ngón sang trái"
      } else {
        if (english) "swipe up with one finger" else "vuốt một ngón lên"
      }
    val groupNext = if (english) "swipe right with three fingers" else "vuốt ba ngón sang phải"
    val groupPrev = if (english) "swipe left with three fingers" else "vuốt ba ngón sang trái"
    return if (modeTwo) {
      DirectionGestureLabels(
        moveNext = horizNext,
        movePrevious = horizPrev,
        actNext = horizNext,
        actPrevious = horizPrev,
        switchControlNext = vertNext,
        switchControlPrevious = vertPrev,
        switchGroupNext = groupNext,
        switchGroupPrevious = groupPrev,
      )
    } else {
      DirectionGestureLabels(
        moveNext = horizNext,
        movePrevious = horizPrev,
        actNext = vertNext,
        actPrevious = vertPrev,
        switchControlNext =
          if (english) "swipe down then up with one finger" else "vuốt một ngón xuống rồi lên",
        switchControlPrevious =
          if (english) "swipe up then down with one finger" else "vuốt một ngón lên rồi xuống",
        switchGroupNext = groupNext,
        switchGroupPrevious = groupPrev,
      )
    }
  }

  fun directionLabels(context: Context): DirectionGestureLabels {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val reverse = ReverseSwipeSettings.isEnabled(prefs)
    val modeTwo = NavigationMode.isModeTwo(context)
    val english = context.resources.configuration.locales[0]?.language == "en"
    return resolveDirectionLabels(reverse, modeTwo, english)
  }

  fun gestureForAction(
    context: Context,
    mapping: GestureShortcutMapping,
    actionStringRes: Int,
    fallbackRes: Int,
  ): String {
    val actionValue = context.getString(actionStringRes)
    val text = mapping.getGestureFromActionKey(actionValue)
    return if (!text.isNullOrBlank()) text else context.getString(fallbackRes)
  }

  fun replacePlaceholders(
    context: Context,
    raw: String,
    mapping: GestureShortcutMapping,
  ): String {
    val dirs = directionLabels(context)
    return raw
      .replace("{move_next}", dirs.moveNext)
      .replace("{move_prev}", dirs.movePrevious)
      .replace("{act_next}", dirs.actNext)
      .replace("{act_prev}", dirs.actPrevious)
      .replace("{control_next}", dirs.switchControlNext)
      .replace("{control_prev}", dirs.switchControlPrevious)
      .replace("{group_next}", dirs.switchGroupNext)
      .replace("{group_prev}", dirs.switchGroupPrevious)
      .replace(
        "{gesture_back}",
        gestureForAction(context, mapping, R.string.shortcut_value_back, R.string.mtut_fb_back),
      )
      .replace(
        "{gesture_home}",
        gestureForAction(context, mapping, R.string.shortcut_value_home, R.string.mtut_fb_home),
      )
      .replace(
        "{gesture_menu}",
        gestureForAction(
          context,
          mapping,
          R.string.shortcut_value_talkback_breakout,
          R.string.mtut_fb_menu,
        ),
      )
      .replace(
        "{gesture_read}",
        gestureForAction(
          context,
          mapping,
          R.string.shortcut_value_read_from_current,
          R.string.mtut_fb_read,
        ),
      )
      .replace(
        "{gesture_pause_speech}",
        gestureForAction(
          context,
          mapping,
          R.string.shortcut_value_pause_or_resume_feedback,
          R.string.mtut_fb_pause_speech,
        ),
      )
      .replace(
        "{gesture_pause_meridian}",
        gestureForAction(
          context,
          mapping,
          R.string.shortcut_value_pause_backtalk,
          R.string.mtut_fb_pause_meridian,
        ),
      )
      .replace(
        "{gesture_voice}",
        gestureForAction(
          context,
          mapping,
          R.string.shortcut_value_voice_commands,
          R.string.mtut_fb_voice,
        ),
      )
      .replace(
        "{gesture_dictate}",
        gestureForAction(
          context,
          mapping,
          R.string.shortcut_value_dictate,
          R.string.mtut_fb_dictate,
        ),
      )
      .replace(
        "{gesture_rate_up}",
        gestureForAction(
          context,
          mapping,
          R.string.shortcut_value_speech_rate_increase,
          R.string.mtut_fb_rate_up,
        ),
      )
      .replace(
        "{gesture_rate_down}",
        gestureForAction(
          context,
          mapping,
          R.string.shortcut_value_speech_rate_decrease,
          R.string.mtut_fb_rate_down,
        ),
      )
      .replace(
        "{gesture_clipboard}",
        gestureForAction(
          context,
          mapping,
          R.string.shortcut_value_clipboard_history,
          R.string.mtut_fb_clipboard,
        ),
      )
      .replace(
        "{gesture_live_rec}",
        gestureForAction(
          context,
          mapping,
          R.string.shortcut_value_live_recognition_open,
          R.string.mtut_fb_live_rec,
        ),
      )
      .replace(
        "{gesture_nav}",
        dirs.switchControlNext,
      )
  }
}
