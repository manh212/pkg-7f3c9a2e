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

package com.google.android.accessibility.talkback.speechdictionary

import androidx.preference.PreferenceGroup
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.PreferencesActivityUtils
import com.google.android.accessibility.talkback.preference.base.ActionablePreference
import com.google.android.accessibility.talkback.preference.base.PreferenceCustomActions
import com.google.android.accessibility.talkback.notifications.NotificationCodeFragment
import com.google.android.accessibility.talkback.notifications.Replacement
import com.google.android.accessibility.talkback.notifications.TextMatch

/** Speech > Speech dictionary: the entries, each with the app it is used in. */
class SpeechDictionaryFragment : NotificationCodeFragment(R.string.title_pref_speech_dictionary) {

  private var filterAppPackage: String? = null
  private var filterAppLabel: String? = null

  override fun build(screen: PreferenceGroup) {
    val entries = SpeechDictionary.read(prefs)
    screen.createAction(getString(R.string.notification_add_replacement)) { edit(entries, -1) }
    val appScoped =
      entries
        .filter { it.app.isNotEmpty() }
        .distinctBy { it.app }
        .sortedBy { it.appName.ifEmpty { it.app }.lowercase() }
    if (appScoped.isNotEmpty()) {
      val filterTitle = getString(R.string.speech_dictionary_filter_app)
      val filterSummary = filterAppLabel ?: getString(R.string.speech_dictionary_all_apps)
      screen.action(filterTitle, filterSummary) {
        val labels =
          listOf(getString(R.string.speech_dictionary_all_apps)) +
            appScoped.map { it.appName.ifEmpty { it.app } }
        choose(filterTitle, labels) { choice ->
          if (choice == 0) {
            filterAppPackage = null
            filterAppLabel = null
          } else {
            val selected = appScoped[choice - 1]
            filterAppPackage = selected.app
            filterAppLabel = selected.appName.ifEmpty { selected.app }
          }
          rebuild()
        }
      }
    }
    entries.forEachIndexed { index, entry ->
      val activeFilter = filterAppPackage
      if (activeFilter != null && entry.app != activeFilter) return@forEachIndexed
      val title = describe(entry.replacement)
      val summary =
        listOfNotNull(
            entry.appName.takeIf { entry.app.isNotEmpty() },
            getString(R.string.notification_regex).takeIf { entry.replacement.regex },
          )
          .joinToString(", ")
          .ifEmpty { null }
      screen.addPreference(
        ActionablePreference(requireContext()) {
          listOf(
            PreferenceCustomActions.Entry(getString(R.string.notification_edit)) {
              edit(entries, index)
            },
            PreferenceCustomActions.Entry(getString(R.string.notification_choose_app)) {
              chooseApp { app, name ->
                save(entries.replace(index, entry.copy(app = app, appName = name)), R.string.notification_saved)
              }
            },
            PreferenceCustomActions.Entry(getString(R.string.notification_remove)) {
              save(entries.filterIndexed { i, _ -> i != index }, R.string.granular_editing_deleted)
            },
          )
        }.apply {
          this.title = title
          this.summary = summary
          setOnPreferenceClickListener {
            edit(entries, index)
            true
          }
        }
      )
    }
  }

  private fun describe(replacement: Replacement): String =
    when {
      replacement.replace.isEmpty() -> getString(R.string.speech_dictionary_not_said, replacement.find)
      else ->
        getString(
          R.string.notification_replacement_item,
          replacement.find,
          if (replacement.replace.isBlank()) getString(R.string.granular_editing_space) else replacement.replace,
        )
    }

  private fun edit(entries: List<DictionaryEntry>, index: Int) {
    val current = entries.getOrNull(index)
    askText(
      getString(if (current == null) R.string.notification_add_replacement else R.string.notification_edit),
      current?.replacement?.find.orEmpty(),
      hint = getString(R.string.notification_replace_find),
      secondHint = getString(R.string.notification_replace_with),
      secondText = current?.replacement?.replace.orEmpty(),
      checkLabels = listOf(getString(R.string.notification_whole_words), getString(R.string.notification_regex)),
      checked = listOf(current?.replacement?.wholeWord ?: true, current?.replacement?.regex == true),
    ) { find, replace, checks ->
      if (find.isEmpty()) return@askText getString(R.string.notification_enter_text)
      if (checks[1] && !TextMatch.isValidRegex(find)) return@askText getString(R.string.notification_invalid_regex)
      val replacement = Replacement(find, replace, regex = checks[1], wholeWord = checks[0])
      save(
        if (current == null) entries + DictionaryEntry(replacement)
        else entries.replace(index, current.copy(replacement = replacement))
      )
      null
    }
  }

  /** Asks for the app an entry is used in, with All apps first, and calls [then] with it. */
  private fun chooseApp(then: (String, String) -> Unit) =
    chooseApp(getString(R.string.speech_dictionary_all_apps), then)

  private fun save(entries: List<DictionaryEntry>, announcementRes: Int = R.string.notification_saved) {
    SpeechDictionary.write(prefs, entries)
    PreferencesActivityUtils.announceText(announcementRes, requireContext())
    rebuild()
  }

  private fun <T> List<T>.replace(index: Int, item: T): List<T> =
    mapIndexed { i, old -> if (i == index) item else old }
}
