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

package com.google.android.accessibility.talkback.notifications

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import android.text.format.DateFormat
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.ActionablePreference
import com.google.android.accessibility.talkback.preference.base.PreferenceCustomActions
import com.google.android.accessibility.talkback.preference.base.SearchMatcher
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.VoiceProfiles
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Date
import java.util.concurrent.Executors

/**
 * A notification settings screen built in code, which builds itself again each time it shows, so
 * that it shows what a screen opened from it changed.
 */
/** The kinds of rows [NotificationCodeFragment.rebuild] updates in place. */
private val PLAIN_ROWS: Set<Class<*>> = setOf(Preference::class.java, CheckBoxPreference::class.java, PreferenceCategory::class.java)

abstract class NotificationCodeFragment(@StringRes private val title: Int) : TalkbackBaseFragment() {
  protected lateinit var prefs: SharedPreferences
  protected val settings: NotificationSettings
    get() = NotificationSettings.read(prefs)

  override fun getTitle(): CharSequence = getText(title)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    preferenceManager.setStorageDeviceProtected()
    prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
    preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
  }

  override fun onResume() {
    super.onResume()
    rebuild()
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    // A changed row is bound again in its own view, so accessibility focus stays on it.
    (listView?.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false
  }

  /**
   * Builds the screen again, keeping the list where it was. Rows that are still there are updated
   * in place, so that the row the person changed keeps accessibility focus instead of being read
   * again as a new item.
   */
  protected fun rebuild() {
    val screen = preferenceScreen
    if (screen.preferenceCount == 0) {
      build(screen)
      return
    }
    val fresh = preferenceManager.createPreferenceScreen(requireContext())
    build(fresh)
    // A row taken out of the screen it was built in reads as disabled, so whether each is enabled
    // is noted first.
    val enabled = java.util.IdentityHashMap<Preference, Boolean>()
    fun note(group: PreferenceGroup) {
      for (i in 0 until group.preferenceCount) {
        val preference = group.getPreference(i)
        enabled[preference] = preference.isEnabled
        if (preference is PreferenceGroup) note(preference)
      }
    }
    note(fresh)
    sync(screen, fresh, enabled)
  }

  /** Makes [old] show the rows of [new]: rows of both are updated in place, others added or removed. */
  private fun sync(old: PreferenceGroup, new: PreferenceGroup, enabled: Map<Preference, Boolean>) {
    val olds = identities(old).toMap(LinkedHashMap())
    val news = identities(new)
    for ((_, preference) in news) new.removePreference(preference)
    news.forEachIndexed { index, (identity, preference) ->
      val existing = olds[identity]?.takeIf { reusable(it, preference) }
      if (existing != null) {
        olds.remove(identity)
        copy(preference, existing, enabled)
        existing.order = index
      } else {
        preference.order = index
        old.addPreference(preference)
        if (preference !is PreferenceGroup) preference.isEnabled = enabled[preference] ?: true
      }
    }
    for (left in olds.values) old.removePreference(left)
  }

  /** Each row of [group] by its key, or its class and title, and how many such rows come before it. */
  private fun identities(group: PreferenceGroup): List<Pair<String, Preference>> {
    val seen = HashMap<String, Int>()
    return (0 until group.preferenceCount).map { i ->
      val preference = group.getPreference(i)
      val base = preference.key ?: "${preference.javaClass.name}|${preference.title}"
      val count = (seen[base] ?: 0) + 1
      seen[base] = count
      "$base#$count" to preference
    }
  }

  /**
   * Whether [existing] can show [fresh]: plain rows of the same kind. Rows of their own classes keep
   * values of their own, such as a list row's place, so they are always replaced.
   */
  private fun reusable(existing: Preference, fresh: Preference): Boolean =
    existing.javaClass == fresh.javaClass &&
      existing.javaClass in PLAIN_ROWS &&
      existing.layoutResource == fresh.layoutResource

  private fun copy(from: Preference, to: Preference, enabled: Map<Preference, Boolean>) {
    to.title = from.title
    to.summary = from.summary
    to.isSelectable = from.isSelectable
    // A category always says it isn't enabled; disabling one would disable its rows.
    if (to !is PreferenceGroup) to.isEnabled = enabled[from] ?: true
    to.isVisible = from.isVisible
    to.onPreferenceClickListener = from.onPreferenceClickListener
    to.onPreferenceChangeListener = from.onPreferenceChangeListener
    to.fragment = from.fragment
    to.extras.clear()
    to.extras.putAll(from.extras)
    to.intent = from.intent
    if (to is CheckBoxPreference && from is CheckBoxPreference) to.isChecked = from.isChecked
    if (to is PreferenceGroup && from is PreferenceGroup) sync(to, from, enabled)
  }

  protected abstract fun build(screen: PreferenceGroup)

  protected fun PreferenceGroup.category(@StringRes title: Int): PreferenceCategory =
    PreferenceCategory(context).also {
      it.setTitle(title)
      it.isIconSpaceReserved = false
      addPreference(it)
    }

  protected fun PreferenceGroup.information(
    title: CharSequence,
    summary: CharSequence? = null,
  ): Preference =
    Preference(context).also {
      it.title = title
      it.summary = summary
      it.isPersistent = false
      it.isSelectable = false
      it.isIconSpaceReserved = false
      it.layoutResource = R.layout.listitem_2texts
      addPreference(it)
    }

  protected fun PreferenceGroup.createAction(
    title: CharSequence,
    summary: CharSequence? = null,
    onClick: () -> Unit,
  ): Preference = com.google.android.accessibility.talkback.preference.base.CreateNewShortcut.mark(
    action(title, summary, onClick)
  )

  protected fun PreferenceGroup.action(
    title: CharSequence,
    summary: CharSequence? = null,
    onClick: () -> Unit,
  ): Preference =
    Preference(context).also {
      it.title = title
      it.summary = summary
      it.isPersistent = false
      it.isIconSpaceReserved = false
      it.layoutResource = R.layout.listitem_2texts
      it.setOnPreferenceClickListener {
        onClick()
        true
      }
      addPreference(it)
    }

  protected fun PreferenceGroup.actionable(
    title: CharSequence,
    summary: CharSequence? = null,
    actions: () -> List<PreferenceCustomActions.Entry>,
    onClick: () -> Unit,
  ): Preference =
    ActionablePreference(context, actions).also {
      it.title = title
      it.summary = summary
      it.layoutResource = R.layout.listitem_2texts
      it.setOnPreferenceClickListener {
        onClick()
        true
      }
      addPreference(it)
    }

  protected fun PreferenceGroup.actionableLink(
    title: CharSequence,
    summary: CharSequence?,
    screen: Class<out Fragment>,
    actions: () -> List<PreferenceCustomActions.Entry>,
    arguments: Bundle.() -> Unit,
  ): Preference =
    ActionablePreference(context, actions).also {
      it.title = title
      it.summary = summary
      it.layoutResource = R.layout.listitem_2texts
      it.fragment = screen.name
      it.extras.arguments()
      addPreference(it)
    }

  protected fun PreferenceGroup.link(
    title: CharSequence,
    summary: CharSequence?,
    screen: Class<out Fragment>,
    arguments: Bundle.() -> Unit,
  ): Preference =
    Preference(context).also {
      it.title = title
      it.summary = summary
      it.isPersistent = false
      it.isIconSpaceReserved = false
      it.layoutResource = R.layout.listitem_2texts
      it.fragment = screen.name
      it.extras.arguments()
      addPreference(it)
    }

  protected fun PreferenceGroup.switch(
    title: CharSequence,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
  ): CheckBoxPreference =
    CheckBoxPreference(context).also {
      it.title = title
      it.isChecked = checked
      it.isPersistent = false
      it.isIconSpaceReserved = false
      it.layoutResource = R.layout.listitem_2texts
      it.setOnPreferenceChangeListener { _, value ->
        onChange(value as Boolean)
        true
      }
      addPreference(it)
    }

  protected fun dialog(): MaterialAlertDialogBuilder = MaterialAlertDialogBuilder(requireActivity())

  /** Asks for a choice of [items], with [checked] chosen, and calls [onChoose] with its index. */
  protected fun choose(title: CharSequence, items: List<CharSequence>, checked: Int = -1, onChoose: (Int) -> Unit) {
    val builder = dialog().setTitle(title)
    if (checked >= 0) {
      builder.setSingleChoiceItems(items.toTypedArray(), checked) { dialog, which ->
        dialog.dismiss()
        onChoose(which)
      }
    } else {
      builder.setItems(items.toTypedArray()) { _, which -> onChoose(which) }
    }
    builder.setNegativeButton(android.R.string.cancel, null).show()
  }

  protected fun chooseApp(first: CharSequence? = null, then: (String, String) -> Unit) {
    val context = requireContext().applicationContext
    APP_LOADER.execute {
      val apps = installedApps(context)
      activity?.runOnUiThread {
        if (!isAdded) return@runOnUiThread
        val choices = listOfNotNull(first?.let { Triple("", "", it.toString()) }) + apps
        val search = getString(android.R.string.search_go)
        choose(getString(R.string.notification_choose_app), listOf(search) + choices.map { it.third }) { index ->
          if (index > 0) {
            choices[index - 1].let { then(it.first, it.second) }
            return@choose
          }
          askText(search) { text, _, _ ->
            val query = SearchMatcher.normalize(text)
            val found = apps.filter { SearchMatcher.matchesNormalized(query, SearchMatcher.normalize(it.third + " " + it.first)) }
            if (found.isEmpty()) {
              getString(R.string.keyboard_shortcuts_no_results)
            } else {
              choose(getString(R.string.notification_choose_app), found.map { it.third }) { then(found[it].first, found[it].second) }
              null
            }
          }
        }
      }
    }
  }

  /**
   * Asks for a text, with [text] filled in, and an optional switch such as "Regular expression".
   * [onDone] gets the text and the switch, and returns an error to show, or null to close.
   */
  protected fun askText(
    title: CharSequence,
    text: String = "",
    hint: CharSequence? = null,
    message: CharSequence? = null,
    checkLabels: List<CharSequence> = emptyList(),
    checked: List<Boolean> = emptyList(),
    secondHint: CharSequence? = null,
    secondText: String = "",
    onDone: (String, String, List<Boolean>) -> String?,
  ) {
    val context = requireContext()
    val padding = (20 * resources.displayMetrics.density).toInt()
    val layout =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(padding, padding / 2, padding, 0)
      }
    val edit =
      KeyboardSafeEditText(context).apply {
        setText(text)
        // The title labels the field when there is no hint.
        this.hint = hint ?: title
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        setSelection(text.length)
      }
    layout.addView(edit, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    val second =
      secondHint?.let {
        KeyboardSafeEditText(context).apply {
          setText(secondText)
          this.hint = it
          inputType = InputType.TYPE_CLASS_TEXT
        }.also { layout.addView(it, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
      }
    val boxes =
      checkLabels.mapIndexed { index, label ->
        CheckBox(context).apply {
          this.text = label
          isChecked = checked.getOrElse(index) { false }
        }.also { layout.addView(it) }
      }
    val dialog =
      dialog()
        .setTitle(title)
        .apply { if (message != null) setMessage(message) }
        .setView(layout)
        .setPositiveButton(android.R.string.ok, null)
        .setNegativeButton(android.R.string.cancel, null)
        .create()
    dialog.setOnShowListener {
      dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
        val error = onDone(edit.text.toString().trim(), second?.text?.toString().orEmpty(), boxes.map { it.isChecked })
        if (error == null) dialog.dismiss() else edit.error = error
      }
    }
    dialog.show()
    edit.requestFocus()
  }

  protected fun confirm(message: CharSequence, @StringRes button: Int, onYes: () -> Unit) {
    dialog()
      .setMessage(message)
      .setPositiveButton(button) { _, _ -> onYes() }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  protected fun toast(@StringRes text: Int) {
    val ctx = requireContext()
    if (!NotificationReader.announceOwnToast(ctx, ctx.getString(text))) {
      com.google.android.accessibility.talkback.preference.PreferencesActivityUtils.announceText(
        text,
        ctx,
      )
    }
  }

  protected fun saveApps(apps: Map<String, AppSettings>) {
    prefs.edit().putString(NotificationSettings.Companion.Keys.APPS, NotificationSettings.appsToJson(apps)).apply()
  }

  protected fun setApp(packageName: String, change: (AppSettings) -> AppSettings) {
    val apps = settings.apps.toMutableMap()
    apps[packageName] = change(apps[packageName] ?: AppSettings())
    saveApps(apps)
  }

  companion object {
    private val APP_LOADER = Executors.newSingleThreadExecutor()

    fun installedApps(context: Context): List<Triple<String, String, String>> {
      val apps =
        context.packageManager
          .getInstalledApplications(0)
          .map { it.packageName to NotificationReader.appName(context, it.packageName) }
          .sortedWith(compareBy({ it.second.lowercase() }, { it.first }))
      val repeated = apps.groupingBy { it.second }.eachCount().filterValues { it > 1 }.keys
      return apps.map { (packageName, name) ->
        Triple(packageName, name, if (name in repeated && name != packageName) "$name ($packageName)" else name)
      }
    }

    const val ARG_PACKAGE = "package"
    const val ARG_SUGGESTED_MODE = "suggested_mode"

    fun modeText(context: Context, mode: AppMode): String =
      context.getString(
        when (mode) {
          AppMode.DEFAULT -> R.string.notification_app_mode_default
          AppMode.READ -> R.string.notification_app_mode_read
          AppMode.PRIVATE -> R.string.notification_app_mode_private
          AppMode.PRIORITY -> R.string.notification_app_mode_priority
          AppMode.IGNORE -> R.string.notification_app_mode_ignore
        }
      )

    fun outcomeText(context: Context, outcome: Outcome): String =
      context.getString(
        when (outcome) {
          Outcome.READ -> R.string.notification_outcome_read
          Outcome.STOPPED -> R.string.notification_outcome_stopped
          Outcome.SPEECH_OFF -> R.string.notification_outcome_speech_off
          Outcome.DO_NOT_DISTURB -> R.string.notification_outcome_dnd
          Outcome.TOUCHING -> R.string.notification_outcome_touching
          Outcome.APP_IGNORED -> R.string.notification_outcome_app
          Outcome.ONGOING -> R.string.notification_outcome_ongoing
          Outcome.FOREGROUND_SERVICE -> R.string.notification_outcome_foreground
          Outcome.LOW_PRIORITY -> R.string.notification_outcome_low_priority
          Outcome.SYSTEM -> R.string.notification_outcome_system
          Outcome.MEDIA -> R.string.notification_outcome_media
          Outcome.GROUP_SUMMARY -> R.string.notification_outcome_group_summary
          Outcome.PROGRESS -> R.string.notification_outcome_progress
          Outcome.REQUIRED_WORDS_MISSING -> R.string.notification_outcome_required
          Outcome.BLOCKED_WORD -> R.string.notification_outcome_blocked
          Outcome.EMPTY -> R.string.notification_outcome_empty
          Outcome.REPEAT -> R.string.notification_outcome_repeat
          Outcome.COOLDOWN -> R.string.notification_outcome_cooldown
          Outcome.QUIET_HOURS -> R.string.notification_outcome_quiet_hours
          Outcome.SCREEN_ON -> R.string.notification_outcome_screen_on
          Outcome.SCREEN_OFF -> R.string.notification_outcome_screen_off
          Outcome.LOCKED -> R.string.notification_outcome_locked
          Outcome.HEADPHONES_CONNECTED -> R.string.notification_outcome_headphones
          Outcome.HEADPHONES_NOT_CONNECTED -> R.string.notification_outcome_no_headphones
          Outcome.RINGER_SILENT -> R.string.notification_outcome_silent
          Outcome.RINGER_VIBRATE -> R.string.notification_outcome_vibrate
          Outcome.MEDIA_PLAYING -> R.string.notification_outcome_media_playing
          Outcome.CAR -> R.string.notification_outcome_car
          Outcome.RULE -> R.string.notification_outcome_rule
          Outcome.BUSY -> R.string.notification_outcome_busy
          Outcome.CALL -> R.string.notification_outcome_call
          Outcome.WAITING -> R.string.notification_outcome_waiting
          Outcome.READ_IN_SANDFLY_VOICE -> R.string.notification_outcome_sandfly_voice
          Outcome.SILENCED -> R.string.notification_outcome_silenced
          Outcome.CANCELLED -> R.string.notification_outcome_cancelled
          Outcome.TOO_MANY -> R.string.notification_outcome_too_many
        }
      )
  }
}

/** Notifications > Apps: how each app's notifications are read, and other apps'. */
class NotificationAppsFragment : NotificationCodeFragment(R.string.notification_apps_title) {
  private var installed: List<Pair<String, String>>? = null

  override fun build(screen: PreferenceGroup) {
    val context = requireContext()
    val settings = settings
    val others = listOf(AppMode.READ, AppMode.PRIVATE, AppMode.IGNORE)
    val specialCount = settings.apps.values.count { it.readWhenScreenOff }
    val specialSummary =
      if (specialCount > 0) getString(R.string.notification_special_screen_off_selected, specialCount)
      else getString(R.string.notification_special_screen_off_summary)
    screen.action(getString(R.string.notification_special_screen_off_title), specialSummary) {
      val list = installed
      if (list == null) {
        toast(R.string.notification_apps_loading)
      } else {
        pickSpecialScreenOffApps(list)
      }
    }
    screen.action(getString(R.string.notification_other_apps_title), modeText(context, settings.otherApps)) {
      choose(getString(R.string.notification_other_apps_title), others.map { modeText(context, it) }, others.indexOf(settings.otherApps)) {
        prefs.edit().putString(NotificationSettings.Companion.Keys.OTHER_APPS, others[it].name).apply()
        rebuild()
      }
    }
    val apps = screen.category(R.string.notification_apps_category)
    val list = installed
    if (list == null) {
      apps.information(getString(R.string.notification_apps_loading))
      loadApps(context)
      return
    }
    val voiceNames = voiceProfileNames(context)
    for ((packageName, label) in list) {
      val app = settings.app(packageName)
      val summary =
        listOfNotNull(
            modeText(context, app.mode),
            if (app.readWhenScreenOff) getString(R.string.notification_app_screen_off_badge) else null,
            app.spokenName.takeIf { it.isNotEmpty() }?.let { getString(R.string.notification_app_said_as, it) },
            app.voiceProfile?.let { id ->
              if (id.isEmpty()) getString(R.string.notification_action_voice_sandfly)
              else getString(R.string.notification_action_voice_value, voiceNames[id] ?: getString(R.string.notification_voice_removed))
            },
          )
          .joinToString(", ")
      apps.actionableLink(
        title = label,
        summary = summary,
        screen = NotificationAppFragment::class.java,
        actions = {
          buildList {
            add(
              PreferenceCustomActions.Entry(getString(R.string.notification_app_screen_off_title)) {
                setApp(packageName) { it.copy(readWhenScreenOff = !it.readWhenScreenOff) }
                rebuild()
              }
            )
            for (mode in listOf(AppMode.READ, AppMode.PRIVATE, AppMode.PRIORITY, AppMode.IGNORE)) {
              if (mode != app.mode) {
                add(
                  PreferenceCustomActions.Entry(modeText(context, mode)) {
                    setApp(packageName) { it.copy(mode = mode) }
                    rebuild()
                  }
                )
              }
            }
            if (!app.isEmpty) {
              add(
                PreferenceCustomActions.Entry(getString(R.string.notification_app_reset)) {
                  val updated = settings.apps.toMutableMap()
                  updated.remove(packageName)
                  saveApps(updated)
                  rebuild()
                }
              )
            }
          }
        },
      ) { putString(ARG_PACKAGE, packageName) }
    }
  }

  /** Lists the launchable apps, the apps with settings, and those in the history, by name. */
  private fun loadApps(context: Context) {
    val appContext = context.applicationContext
    val known = settings.apps.keys + NotificationHistory.all().map { it.info.packageName }
    EXECUTOR.execute {
      val pm = appContext.packageManager
      val launchable =
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
          .map { it.activityInfo.packageName }
      val list =
        (launchable + known)
          .distinct()
          .filter { it != appContext.packageName }
          .map { it to NotificationReader.appName(appContext, it) }
          .sortedBy { it.second.lowercase() }
      activity?.runOnUiThread {
        if (!isAdded) return@runOnUiThread
        installed = list
        rebuild()
      }
    }
  }

  private fun pickSpecialScreenOffApps(list: List<Pair<String, String>>) {
    val currentSettings = settings
    val labels = list.map { it.second }.toTypedArray()
    val checked = BooleanArray(list.size) { index -> currentSettings.app(list[index].first).readWhenScreenOff }
    MaterialAlertDialogBuilder(requireActivity())
      .setTitle(R.string.notification_special_screen_off_title)
      .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
      .setPositiveButton(android.R.string.ok) { _, _ ->
        val updated = currentSettings.apps.toMutableMap()
        val newlyEnabled = mutableListOf<String>()
        list.forEachIndexed { index, (pkg, _) ->
          val existing = updated[pkg] ?: AppSettings()
          val want = checked[index]
          if (existing.readWhenScreenOff != want) {
            val next = existing.copy(readWhenScreenOff = want)
            if (next.isEmpty) updated.remove(pkg) else updated[pkg] = next
            if (want) newlyEnabled += pkg
          }
        }
        saveApps(updated)
        rebuild()
        toast(R.string.notification_saved)
        if (newlyEnabled.isNotEmpty()) {
          offerSharedVoiceForSpecialApps(newlyEnabled)
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun offerSharedVoiceForSpecialApps(packages: List<String>) {
    val context = requireContext()
    val voiceNames = voiceProfileNames(context)
    if (voiceNames.isEmpty()) return
    val voiceIds = listOf<String?>(null, "") + voiceNames.keys
    val labels =
      voiceIds.map { id ->
        when (id) {
          null -> getString(R.string.notification_app_mode_default)
          "" -> getString(R.string.notification_voice_sandfly)
          else -> voiceNames[id] ?: getString(R.string.notification_voice_removed)
        }
      }
    choose(getString(R.string.notification_special_screen_off_voice_title), labels, 0) { index ->
      val chosenVoice = voiceIds[index]
      val updated = settings.apps.toMutableMap()
      for (pkg in packages) {
        val next = (updated[pkg] ?: AppSettings()).copy(voiceProfile = chosenVoice)
        if (next.isEmpty) updated.remove(pkg) else updated[pkg] = next
      }
      saveApps(updated)
      rebuild()
      toast(R.string.notification_saved)
    }
  }

  private companion object {
    val EXECUTOR = Executors.newSingleThreadExecutor()
  }
}

/** The notification settings of one app. */
class NotificationAppFragment : NotificationCodeFragment(R.string.notification_apps_title) {
  private val packageName: String by lazy { requireArguments().getString(ARG_PACKAGE).orEmpty() }

  override fun getTitle(): CharSequence = NotificationReader.appName(requireContext(), packageName)

  override fun build(screen: PreferenceGroup) {
    val context = requireContext()
    val app = settings.app(packageName)
    arguments?.getString(ARG_SUGGESTED_MODE)?.let { requested ->
      val mode = AppMode.entries.firstOrNull { it.name == requested }
      if (mode != null && mode != app.mode) {
        screen.action(
          getString(R.string.notification_history_mode_action, modeText(context, mode))
        ) {
          setApp(packageName) { it.copy(mode = mode) }
          arguments?.remove(ARG_SUGGESTED_MODE)
          rebuild()
          toast(R.string.notification_saved)
        }
      }
    }
    val modes = AppMode.entries
    screen.action(getString(R.string.notification_app_mode_title), modeText(context, app.mode)) {
      choose(getString(R.string.notification_app_mode_title), modes.map { modeText(context, it) }, modes.indexOf(app.mode)) { index ->
        setApp(packageName) { it.copy(mode = modes[index]) }
        rebuild()
      }
    }
    screen.switch(
      getString(R.string.notification_app_screen_off_title),
      app.readWhenScreenOff,
    ) { checked ->
      setApp(packageName) { it.copy(readWhenScreenOff = checked) }
      rebuild()
    }
    screen.action(
      getString(R.string.notification_app_name_title),
      app.spokenName.ifEmpty { NotificationReader.appName(context, packageName) },
    ) {
      askText(getString(R.string.notification_app_name_title), app.spokenName, NotificationReader.appName(context, packageName)) { text, _, _ ->
        setApp(packageName) { it.copy(spokenName = text) }
        rebuild()
        null
      }
    }
    val cooldowns = listOf<Int?>(null) + (NotificationChoices.of(context, NotificationSettings.Companion.Keys.COOLDOWN)?.map { it.first } ?: emptyList())
    fun cooldownText(value: Int?) =
      if (value == null) getString(R.string.notification_app_mode_default) else NotificationChoices.duration(context, value)
    screen.action(getString(R.string.notification_cooldown_title), cooldownText(app.cooldownSeconds)) {
      choose(getString(R.string.notification_cooldown_title), cooldowns.map { cooldownText(it) }, cooldowns.indexOf(app.cooldownSeconds)) { index ->
        setApp(packageName) { it.copy(cooldownSeconds = cooldowns[index]) }
        rebuild()
      }
    }
    screen.action(
      getString(R.string.notification_format_title),
      NotificationPresets.speechFormatSummary(context, app.format, allowInheritDefault = true),
    ) {
      NotificationPresets.showPresetPicker(
        activity = requireActivity(),
        title = getString(R.string.notification_format_title),
        currentValue = app.format,
        choices = NotificationPresets.speechFormatChoices(context),
        customMessageRes = R.string.notification_format_message,
        allowInheritDefault = true,
      ) { chosen ->
        setApp(packageName) { it.copy(format = if (chosen == settings.format) "" else chosen) }
        rebuild()
      }
    }
    // Null is the voice of every notification, empty Meridian's voice.
    val voiceNames = voiceProfileNames(context)
    val voiceIds = listOf<String?>(null, "") + voiceNames.keys
    fun voiceText(id: String?) =
      when (id) {
        null -> getString(R.string.notification_app_mode_default)
        "" -> getString(R.string.notification_voice_sandfly)
        else -> voiceNames[id] ?: getString(R.string.notification_voice_removed)
      }
    screen.action(getString(R.string.notification_voice_title), voiceText(app.voiceProfile)) {
      choose(getString(R.string.notification_voice_title), voiceIds.map { voiceText(it) }, voiceIds.indexOf(app.voiceProfile)) { index ->
        setApp(packageName) { it.copy(voiceProfile = voiceIds[index]) }
        rebuild()
      }
    }
    val streamValues = listOf<String?>(null) + resources.getStringArray(R.array.feature_speech_stream_values)
    val streamLabels = listOf(getString(R.string.notification_app_mode_default)) +
      resources.getStringArray(R.array.feature_speech_stream_entries)
    val streamIndex = streamValues.indexOf(app.audioStream).coerceAtLeast(0)
    screen.action(getString(R.string.title_pref_speech_stream), streamLabels[streamIndex]) {
      choose(getString(R.string.title_pref_speech_stream), streamLabels, streamIndex) { index ->
        setApp(packageName) { it.copy(audioStream = streamValues[index]) }
        rebuild()
      }
    }
    if (!app.isEmpty) {
      screen.action(getString(R.string.notification_app_reset)) {
        val apps = settings.apps.toMutableMap()
        apps.remove(packageName)
        saveApps(apps)
        rebuild()
      }
    }
  }
}

/** Notifications > Words: words that are needed, that block, that keep private, and replacements. */
class NotificationWordsFragment : NotificationCodeFragment(R.string.notification_words_title) {
  override fun build(screen: PreferenceGroup) {
    val settings = settings
    matchList(screen, R.string.notification_required_title, NotificationSettings.Companion.Keys.REQUIRED, settings.requiredWords)
    matchList(
      screen,
      R.string.notification_blocked_title,
      NotificationSettings.Companion.Keys.BLOCKED,
      settings.blockedWords,
      arguments?.getString(ARG_PREFILL_BLOCKED_PATTERN),
    )
    matchList(screen, R.string.notification_private_title, NotificationSettings.Companion.Keys.PRIVATE, settings.privateWords)
    val replacements = screen.category(R.string.notification_replacements_title)
    replacements.createAction(getString(R.string.notification_add_replacement)) { editReplacement(settings.replacements, -1) }
    settings.replacements.forEachIndexed { index, replacement ->
      val title = getString(R.string.notification_replacement_item, replacement.find, replacement.replace)
      replacements.actionable(
        title = title,
        summary = if (replacement.regex) getString(R.string.notification_regex) else null,
        actions = {
          listOf(
            PreferenceCustomActions.Entry(getString(R.string.notification_edit)) {
              editReplacement(settings.replacements, index)
            },
            PreferenceCustomActions.Entry(getString(R.string.notification_remove)) {
              saveReplacements(settings.replacements.filterIndexed { i, _ -> i != index })
            },
          )
        },
      ) {
        editReplacement(settings.replacements, index)
      }
    }
  }

  private fun matchList(
    screen: PreferenceGroup,
    @StringRes title: Int,
    key: String,
    list: List<TextMatch>,
    prefillPattern: String? = null,
  ) {
    val category = screen.category(title)
    if (prefillPattern != null && list.none { it.text == prefillPattern && it.regex }) {
      category.createAction(getString(R.string.notification_add_blocked_pattern, prefillPattern)) {
        saveMatches(key, list + TextMatch(prefillPattern, regex = true))
      }
    }
    val suggestions = quickSuggestionsFor(key).filter { s -> list.none { it.text.equals(s, ignoreCase = true) } }
    if (suggestions.isNotEmpty()) {
      category.action(getString(R.string.notification_words_suggestions_title), suggestions.joinToString(", ")) {
        choose(getString(R.string.notification_words_suggestions_title), suggestions) { picked ->
          saveMatches(key, list + TextMatch(suggestions[picked], regex = false))
          toast(R.string.notification_saved)
        }
      }
    }
    category.createAction(getString(R.string.notification_add_word)) { editMatch(key, list, -1) }
    list.forEachIndexed { index, match ->
      category.actionable(
        title = match.text,
        summary = if (match.regex) getString(R.string.notification_regex) else null,
        actions = {
          listOf(
            PreferenceCustomActions.Entry(getString(R.string.notification_edit)) {
              editMatch(key, list, index)
            },
            PreferenceCustomActions.Entry(getString(R.string.notification_remove)) {
              saveMatches(key, list.filterIndexed { i, _ -> i != index })
            },
          )
        },
      ) {
        editMatch(key, list, index)
      }
    }
  }

  private fun quickSuggestionsFor(key: String): List<String> =
    when (key) {
      NotificationSettings.Companion.Keys.BLOCKED ->
        resources.getStringArray(R.array.notification_blocked_word_suggestions).toList()
      NotificationSettings.Companion.Keys.PRIVATE ->
        resources.getStringArray(R.array.notification_private_word_suggestions).toList()
      else -> emptyList()
    }

  private fun wordDialogMessage(key: String): String =
    when (key) {
      NotificationSettings.Companion.Keys.REQUIRED -> getString(R.string.notification_required_word_message)
      NotificationSettings.Companion.Keys.BLOCKED -> getString(R.string.notification_blocked_word_message)
      NotificationSettings.Companion.Keys.PRIVATE -> getString(R.string.notification_private_word_message)
      else -> ""
    }

  private fun editMatch(key: String, list: List<TextMatch>, index: Int) {
    val current = list.getOrNull(index)
    askText(
      getString(if (current == null) R.string.notification_add_word else R.string.notification_edit),
      current?.text.orEmpty(),
      message = wordDialogMessage(key),
      checkLabels = listOf(getString(R.string.notification_regex)),
      checked = listOf(current?.regex == true),
    ) { text, _, checks ->
      if (text.isEmpty()) return@askText getString(R.string.notification_enter_text)
      if (checks[0] && !TextMatch.isValidRegex(text)) return@askText getString(R.string.notification_invalid_regex)
      val match = TextMatch(text, checks[0])
      saveMatches(key, if (index < 0) list + match else list.mapIndexed { i, m -> if (i == index) match else m })
      null
    }
  }

  private fun editReplacement(list: List<Replacement>, index: Int) {
    val current = list.getOrNull(index)
    askText(
      getString(if (current == null) R.string.notification_add_replacement else R.string.notification_edit),
      current?.find.orEmpty(),
      hint = getString(R.string.notification_replace_find),
      secondHint = getString(R.string.notification_replace_with),
      secondText = current?.replace.orEmpty(),
      message = getString(R.string.notification_replacement_message),
      checkLabels = listOf(getString(R.string.notification_whole_words), getString(R.string.notification_regex)),
      checked = listOf(current?.wholeWord ?: true, current?.regex == true),
    ) { find, replace, checks ->
      if (find.isEmpty()) return@askText getString(R.string.notification_enter_text)
      if (checks[1] && !TextMatch.isValidRegex(find)) return@askText getString(R.string.notification_invalid_regex)
      val replacement = Replacement(find, replace, regex = checks[1], wholeWord = checks[0])
      saveReplacements(if (index < 0) list + replacement else list.mapIndexed { i, r -> if (i == index) replacement else r })
      null
    }
  }

  private fun saveMatches(key: String, list: List<TextMatch>) {
    prefs.edit().putString(key, NotificationSettings.matchesToJson(list)).apply()
    rebuild()
  }

  private fun saveReplacements(list: List<Replacement>) {
    prefs.edit().putString(NotificationSettings.Companion.Keys.REPLACEMENTS, NotificationSettings.replacementsToJson(list)).apply()
    rebuild()
  }

  companion object {
    const val ARG_PREFILL_BLOCKED_PATTERN = "prefill_blocked_pattern"
  }
}

/**
 * Notifications > History: the notifications that arrived since Meridian started, whether each
 * was read, and settings made from one.
 */
class NotificationHistoryFragment : NotificationCodeFragment(R.string.notification_history_title) {
  private val onChange: () -> Unit = { if (isResumed) rebuild() }

  override fun onResume() {
    super.onResume()
    NotificationHistory.addListener(onChange)
  }

  override fun onPause() {
    NotificationHistory.removeListener(onChange)
    super.onPause()
  }

  override fun build(screen: PreferenceGroup) {
    val context = requireContext()
    screen.switch(getString(R.string.notification_history_keep), settings.history) {
      prefs.edit().putBoolean(NotificationSettings.Companion.Keys.HISTORY, it).apply()
      if (!it) NotificationHistory.clear()
    }
    val entries = NotificationHistory.all()
    if (entries.isNotEmpty()) {
      screen.action(getString(R.string.notification_history_clear)) {
        NotificationHistory.clear()
      }
    }
    val list = screen.category(R.string.notification_history_category)
    if (entries.isEmpty()) {
      list.information(getString(R.string.notification_history_empty))
      return
    }
    val time = DateFormat.getTimeFormat(context)
    for (entry in entries) {
      val title = listOf(entry.info.appName, entry.info.title).filter { it.isNotBlank() }.joinToString(": ")
      val summary =
        listOf(time.format(Date(entry.arrivedAtMillis)), outcomeText(context, entry.outcome), entry.spoken)
          .filter { it.isNotBlank() }
          .joinToString(". ")
      list.actionable(
        title = title,
        summary = summary,
        actions = { buildEntryActionEntries(entry) },
      ) { entryActions(entry) }
    }
  }

  private fun buildEntryActionEntries(
    entry: NotificationHistory.Entry
  ): List<PreferenceCustomActions.Entry> {
    val context = requireContext()
    val app = entry.info.appName
    val packageName = entry.info.packageName
    val similar = entry.info.text.ifBlank { entry.info.title }
    return buildList {
      add(
        PreferenceCustomActions.Entry(getString(R.string.notification_history_copy)) {
          context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(
              ClipData.newPlainText(
                app,
                listOf(entry.info.title, entry.info.content)
                  .filter { it.isNotBlank() }
                  .joinToString("\n"),
              )
            )
          toast(R.string.notification_copied)
        }
      )
      add(
        PreferenceCustomActions.Entry(getString(R.string.notification_history_ignore_app, app)) {
          openAppSettings(packageName, AppMode.IGNORE)
        }
      )
      add(
        PreferenceCustomActions.Entry(getString(R.string.notification_history_private_app, app)) {
          openAppSettings(packageName, AppMode.PRIVATE)
        }
      )
      add(
        PreferenceCustomActions.Entry(getString(R.string.notification_history_priority_app, app)) {
          openAppSettings(packageName, AppMode.PRIORITY)
        }
      )
      if (similar.isNotBlank()) {
        add(
          PreferenceCustomActions.Entry(getString(R.string.notification_history_block_similar)) {
            val preference =
              Preference(requireContext()).apply {
                fragment = NotificationWordsFragment::class.java.name
                extras.putString(
                  NotificationWordsFragment.ARG_PREFILL_BLOCKED_PATTERN,
                  NotificationText.similarPattern(similar),
                )
              }
            onPreferenceTreeClick(preference)
          }
        )
      }
    }
  }

  private fun entryActions(entry: NotificationHistory.Entry) {
    val context = requireContext()
    val app = entry.info.appName
    val packageName = entry.info.packageName
    val similar = entry.info.text.ifBlank { entry.info.title }
    val actions =
      buildList<Pair<CharSequence, () -> Unit>> {
        add(
          getString(R.string.notification_history_ignore_app, app) to {
            openAppSettings(packageName, AppMode.IGNORE)
          }
        )
        add(
          getString(R.string.notification_history_private_app, app) to {
            openAppSettings(packageName, AppMode.PRIVATE)
          }
        )
        add(
          getString(R.string.notification_history_priority_app, app) to {
            openAppSettings(packageName, AppMode.PRIORITY)
          }
        )
        if (similar.isNotBlank()) {
          add(
            getString(R.string.notification_history_block_similar) to {
              val preference =
                Preference(requireContext()).apply {
                  fragment = NotificationWordsFragment::class.java.name
                  extras.putString(
                    NotificationWordsFragment.ARG_PREFILL_BLOCKED_PATTERN,
                    NotificationText.similarPattern(similar),
                  )
                }
              onPreferenceTreeClick(preference)
            }
          )
        }
        add(
          getString(R.string.notification_history_copy) to {
            context.getSystemService(ClipboardManager::class.java)
              ?.setPrimaryClip(
                ClipData.newPlainText(
                  app,
                  listOf(entry.info.title, entry.info.content)
                    .filter { it.isNotBlank() }
                    .joinToString("\n"),
                )
              )
            toast(R.string.notification_copied)
          }
        )
      }
    choose(
      listOf(app, entry.info.title).filter { it.isNotBlank() }.joinToString(": "),
      actions.map { it.first },
    ) {
      actions[it].second()
    }
  }

  private fun openAppSettings(packageName: String, mode: AppMode) {
    val preference =
      Preference(requireContext()).apply {
        fragment = NotificationAppFragment::class.java.name
        extras.putString(NotificationCodeFragment.ARG_PACKAGE, packageName)
        extras.putString(NotificationCodeFragment.ARG_SUGGESTED_MODE, mode.name)
      }
    onPreferenceTreeClick(preference)
  }

}

/** The names of the voice profiles, by ID, as the voice profile settings show them. */
internal fun voiceProfileNames(context: Context): Map<String, String> =
  VoiceProfiles.names(
    SharedPreferencesUtils.getSharedPreferences(context),
    context.getString(R.string.voice_profile_default),
  ) {
    context.getString(R.string.voice_profile_new_name, it)
  }
