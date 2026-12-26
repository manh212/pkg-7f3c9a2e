package com.google.android.accessibility.talkback.tutorial

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.core.widget.doAfterTextChanged
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.commands.Commands
import com.google.android.accessibility.talkback.commands.UnifiedCommandBindings
import com.google.android.accessibility.talkback.commands.readGestures
import com.google.android.accessibility.talkback.gesture.AppGestures
import com.google.android.accessibility.talkback.gesture.GestureProfiles
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.preference.PreferencesActivity
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText

private const val PRACTICE_KEY = "meridian.tutorial.binding"
private const val PRACTICE_LABEL = "meridian.tutorial.binding.label"
private const val PRACTICE_INHERITED = "meridian.tutorial.binding.inherited"

class PracticeBindingFragment : TalkbackBaseFragment() {
  override fun getTitle(): CharSequence = "Chọn cử chỉ chưa gán"

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    preferenceManager.setStorageDeviceProtected()
    val context = requireContext()
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val slots = UnifiedCommandBindings.filterAvailableTouchSlots(context, prefs, readGestures(this))
    val empty = getString(R.string.shortcut_value_unassigned)
    val menu = getString(R.string.shortcut_value_talkback_breakout)
    val screen = preferenceManager.createPreferenceScreen(context)
    preferenceScreen = screen
    val available = slots.filter { it.value(context, prefs) == empty &&
      GestureProfiles.action(it.key) == null && AppGestures.action(it.key) == null }
    if (available.isEmpty()) {
      screen.addPreference(Preference(context).apply {
        title = "Không còn cử chỉ trống. Hãy quay lại bài học."
        isSelectable = false
      })
    }
    for (slot in available) {
      screen.addPreference(Preference(context).apply {
        title = slot.name
        isPersistent = false
        setOnPreferenceClickListener {
          if (!prefs.contains(PRACTICE_KEY) && slot.value(context, prefs) == empty &&
            AppGestures.action(slot.key) == null && GestureProfiles.action(slot.key) == null) {
            prefs.edit()
              .putString(PRACTICE_KEY, slot.key)
              .putString(PRACTICE_LABEL, slot.name.toString())
              .putBoolean(PRACTICE_INHERITED, !prefs.contains(slot.key))
              .putString(slot.key, menu)
              .apply()
          }
          activity?.finish()
          true
        }
      })
    }
  }
}

internal class BindingPractice(
  private val host: MeridianTutorialActivity,
  private val mapping: GestureShortcutMapping,
) {
  private val prefs = SharedPreferencesUtils.getSharedPreferences(host)
  private val menu = host.getString(R.string.shortcut_value_talkback_breakout)
  private var waiting = false
  private var tested = false
  private var assigned: String? = null

  fun render() {
    val pending = prefs.getString(PRACTICE_KEY, null)
    if (pending != null) {
      showAssignment(pending)
      return
    }
    host.label("Trong ô tìm lệnh, nhập “menu”. Tìm lệnh Mở menu Meridian.")
    val search = KeyboardSafeEditText(host).apply {
      hint = "Tìm lệnh"
      isSingleLine = true
      isSaveEnabled = false
    }
    host.add(search)
    val result = host.button(host.getString(R.string.shortcut_talkback_breakout)) {
      val old = mapping.getGestureFromActionKey(menu)
      val summary = if (old.isNullOrBlank()) "Lệnh này chưa có cử chỉ." else "Cử chỉ hiện tại là $old."
      host.screen("Gán cử chỉ")
      val prompt = "$summary Hãy chọn một cử chỉ trống. Cử chỉ bạn chọn sẽ được gán thật cho lệnh Mở menu Meridian."
      host.label(prompt)
      host.button("Chọn cử chỉ trống") {
        waiting = true
        host.startActivity(Intent(host, TalkBackPreferencesActivity.TalkBackSubSettings::class.java)
          .putExtra(PreferencesActivity.FRAGMENT_NAME, PracticeBindingFragment::class.java.name))
      }
      host.navigation()
      TutorialVoice.speakAfterFocus(host, prompt)
    }
    result.visibility = View.GONE
    search.doAfterTextChanged {
      val text = it?.toString().orEmpty()
      val match = Commands.searchForLauncher(host, text).any { command -> command.value == menu }
      result.visibility = if (match) View.VISIBLE else View.GONE
    }
  }

  private fun showAssignment(key: String) {
    if (prefs.all[key] != menu) {
      clear(key, false)
      return
    }
    assigned = key
    val label = prefs.getString(PRACTICE_LABEL, "").orEmpty()
    val prompt = "Hãy thử $label để mở menu Meridian. Đóng menu bằng Quay lại rồi gỡ cử chỉ vừa gán."
    host.screen("Thử và gỡ cử chỉ")
    host.label(prompt)
    host.button("Gỡ cử chỉ $label") { clear(key, true) }
    host.navigation()
    TutorialVoice.speakAfterFocus(host, prompt)
  }

  private fun clear(key: String, remove: Boolean) {
    if (prefs.getString(PRACTICE_KEY, null) != key) return
    val edit = prefs.edit()
    val same = remove && prefs.all[key] == menu
    if (same) {
      if (prefs.getBoolean(PRACTICE_INHERITED, false)) edit.remove(key)
      else edit.putString(key, host.getString(R.string.shortcut_value_unassigned))
    }
    edit.remove(PRACTICE_KEY).remove(PRACTICE_LABEL).remove(PRACTICE_INHERITED).apply()
    assigned = null
    val outcome = when {
      !same -> "Cử chỉ đã thay đổi. Bài học giữ nguyên cài đặt hiện tại."
      tested -> "Bạn đã thử lệnh và gỡ cử chỉ vừa gán."
      else -> "Đã gỡ cử chỉ vừa gán."
    }
    host.screen(outcome)
    host.navigation()
    TutorialVoice.speakAfterFocus(host, outcome)
  }

  fun resume() {
    if (!waiting) return
    waiting = false
    prefs.getString(PRACTICE_KEY, null)?.let(::showAssignment)
  }

  fun gesture(id: Int, action: String) {
    if (assigned != null && action == menu && id > 0 &&
      GestureShortcutMapping.getGestureString(host, id) == prefs.getString(PRACTICE_LABEL, null)) tested = true
  }

  fun dispose() {
    waiting = false
  }
}
