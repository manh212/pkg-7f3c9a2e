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

package com.google.android.accessibility.talkback.commands

import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import com.google.android.accessibility.material.preference.AccessibilitySuitePreferenceCategory
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.gesture.GestureProfiles
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.talkback.gesture.TapTextEditor
import com.google.android.accessibility.talkback.notifications.NotificationCodeFragment
import com.google.android.accessibility.talkback.preference.base.GestureListPreference
import com.google.android.accessibility.talkback.preference.base.PreferenceCustomActions

class GestureProfilesFragment : NotificationCodeFragment(R.string.title_pref_gesture_profiles) {

  override fun build(screen: PreferenceGroup) {
    val context = requireContext()
    val profiles = GestureProfiles.read(prefs)
    val choices = GestureProfiles.choices(context, prefs)
    val activeId = GestureProfiles.activeId(prefs)
    val active = choices.indexOfFirst { it.first == activeId }
    screen.action(getString(R.string.title_pref_gesture_profile_in_use), choices[active].second) {
      choose(getString(R.string.title_pref_gesture_profile_in_use), choices.map { it.second }, active) {
        GestureProfiles.select(context, prefs, choices[it].first)?.let { name -> listView?.announceForAccessibility(name) }
        rebuild()
      }
    }
    screen.createAction(getString(R.string.title_pref_add_gesture_profile)) { add() }
    for (profile in profiles) {
      val isActive = profile.id == activeId
      screen.actionableLink(
        title = profile.name,
        summary = if (isActive) getString(R.string.settings_profile_in_use) else null,
        screen = GestureProfileFragment::class.java,
        actions = {
          buildList {
            if (!isActive) {
              add(
                PreferenceCustomActions.Entry(getString(R.string.sound_theme_use)) {
                  GestureProfiles.select(context, prefs, profile.id)?.let { name ->
                    listView?.announceForAccessibility(name)
                  }
                  rebuild()
                }
              )
            }
            add(
              PreferenceCustomActions.Entry(getString(R.string.voice_profile_rename)) {
                renameProfile(profile)
              }
            )
            add(
              PreferenceCustomActions.Entry(getString(R.string.title_pref_delete_gesture_profile)) {
                confirm(
                  getString(R.string.voice_profile_delete_confirm, profile.name),
                  R.string.voice_profile_delete,
                ) {
                  GestureProfiles.write(prefs, GestureProfiles.read(prefs).filterNot { it.id == profile.id })
                  if (prefs.getString(GestureProfiles.ACTIVE_KEY, "") == profile.id) {
                    GestureProfiles.select(context, prefs, "")
                  }
                  rebuild()
                }
              }
            )
          }
        },
      ) {
        putString(GestureProfileFragment.ARG_ID, profile.id)
      }
    }
  }

  private fun renameProfile(profile: GestureProfiles.Profile) {
    askText(
      getString(R.string.voice_profile_rename),
      profile.name,
      hint = getString(R.string.title_pref_voice_profile_name),
    ) { name, _, _ ->
      val all = GestureProfiles.read(prefs)
      when {
        name.isEmpty() -> ""
        nameTaken(all, name, profile.id) -> getString(R.string.gesture_profile_name_taken, name)
        else -> {
          GestureProfiles.write(
            prefs,
            all.map { if (it.id == profile.id) it.copy(name = name) else it },
          )
          rebuild()
          null
        }
      }
    }
  }

  private fun add() {
    val profiles = GestureProfiles.read(prefs)
    var number = profiles.size + 1
    while (nameTaken(profiles, getString(R.string.gesture_profile_new_name, number), null)) {
      number++
    }
    askText(
      getString(R.string.title_pref_add_gesture_profile),
      getString(R.string.gesture_profile_new_name, number),
      hint = getString(R.string.title_pref_voice_profile_name),
    ) { name, _, _ ->
      val all = GestureProfiles.read(prefs)
      when {
        name.isEmpty() -> ""
        nameTaken(all, name, null) -> getString(R.string.gesture_profile_name_taken, name)
        else -> {
          GestureProfiles.write(prefs, all + GestureProfiles.Profile(GestureProfiles.newId(), name, emptyMap()))
          rebuild()
          null
        }
      }
    }
  }
}

class GestureProfileFragment : NotificationCodeFragment(R.string.title_pref_gesture_profiles) {

  private val id: String by lazy { requireArguments().getString(ARG_ID).orEmpty() }

  private var categories: List<CommandBindings.GestureCategory> = emptyList()

  // The dialog that asks for a tap-text label, while it is open.
  private var tapTextDialog: AlertDialog? = null

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    preferenceManager.setStorageDeviceProtected()

    categories = readGestureCategories(this)
    super.onCreatePreferences(savedInstanceState, rootKey)
  }

  override fun onDestroyView() {
    tapTextDialog?.dismiss()
    tapTextDialog = null
    super.onDestroyView()
  }

  private val profile: GestureProfiles.Profile?
    get() = GestureProfiles.read(prefs).firstOrNull { it.id == id }

  override fun getTitle(): CharSequence = profile?.name ?: getText(R.string.title_pref_gesture_profiles)

  override fun build(screen: PreferenceGroup) {
    val profile = profile
    if (profile == null) {

      activity?.onBackPressedDispatcher?.onBackPressed()
      return
    }
    val all = GestureProfiles.read(prefs)
    val index = all.indexOfFirst { it.id == id }
    screen.action(getString(R.string.voice_profile_rename)) { rename() }
    if (index > 0) {
      screen.action(getString(R.string.voice_profile_move_up)) { move(-1) }
    }
    if (index < all.size - 1) {
      screen.action(getString(R.string.voice_profile_move_down)) { move(1) }
    }
    screen.action(getString(R.string.title_pref_delete_gesture_profile)) {
      confirm(getString(R.string.voice_profile_delete_confirm, profile.name), R.string.voice_profile_delete) {
        GestureProfiles.write(prefs, GestureProfiles.read(prefs).filterNot { it.id == id })
        if (prefs.getString(GestureProfiles.ACTIVE_KEY, "") == id) {
          GestureProfiles.select(requireContext(), prefs, "")
        }
        activity?.onBackPressedDispatcher?.onBackPressed()
      }
    }
    screen.createAction(getString(R.string.tap_text_add)) { addTapText() }

    val context = requireContext()
    for (category in categories) {
      val group = AccessibilitySuitePreferenceCategory(context)

      group.key = category.key
      group.title = category.title
      screen.addPreference(group)
      for (slot in category.gestures) {
        val key = GestureProfiles.rowKey(id, GestureShortcutMapping.getPrefKeyWithGestureSet(slot.key, 0))
        GestureListPreference(context, key, slot.name, GestureProfiles.DEFAULT_VALUE).also {
          it.isPersistent = false
          it.isIconSpaceReserved = false
          it.setCommandWithoutProfile(slot.value(context, prefs))
          group.addPreference(it)
        }
      }
    }
    collapseCategories()
  }

  override fun onDisplayPreferenceDialog(preference: Preference) {
    if (preference is GestureListPreference) {
      GestureListPreference.showCommandList(this, preference)
    } else {
      super.onDisplayPreferenceDialog(preference)
    }
  }

  private fun rename() {
    val profile = profile ?: return
    askText(getString(R.string.voice_profile_rename), profile.name, hint = getString(R.string.title_pref_voice_profile_name)) {
      name, _, _ ->
      when {
        name.isEmpty() -> ""
        nameTaken(GestureProfiles.read(prefs), name, id) -> getString(R.string.gesture_profile_name_taken, name)
        else -> {
          update { it.copy(name = name) }
          requireActivity().title = name
          null
        }
      }
    }
  }

  private fun move(by: Int) {
    val all = GestureProfiles.read(prefs).toMutableList()
    val index = all.indexOfFirst { it.id == id }
    val target = index + by
    if (index < 0 || target !in all.indices) return
    all.add(target, all.removeAt(index))
    GestureProfiles.write(prefs, all)
    rebuild()
    val neighbour = all[target - by].name
    announce(
      getString(if (by < 0) R.string.voice_profile_moved_above else R.string.voice_profile_moved_below, neighbour)
    )
  }

  private fun announce(text: CharSequence) {
    listView?.announceForAccessibility(text)
  }

  private fun update(change: (GestureProfiles.Profile) -> GestureProfiles.Profile) {
    GestureProfiles.write(prefs, GestureProfiles.read(prefs).map { if (it.id == id) change(it) else it })
    rebuild()
  }

  /**
   * Adds a "Tự nhấn trên màn hình" action: the gesture first, then its labels. The dialog
   * opens with the labels that gesture already has in this profile, one per line, so another
   * label is appended to them instead of replacing them.
   */
  private fun addTapText() {
    val slots = categories.flatMap { it.gestures }
    choose(getString(R.string.tap_text_choose_gesture), slots.map { it.name }) { index ->
      val slot = slots[index]
      val key = GestureProfiles.rowKey(id, GestureShortcutMapping.getPrefKeyWithGestureSet(slot.key, 0))
      // The profile's row overrides the base value when it is set; otherwise the gesture
      // runs the base value, so that is the list the new label is appended to.
      val current = prefs.getString(key, null) ?: slot.value(requireContext(), prefs)
      tapTextDialog = TapTextEditor.show(requireContext(), current) { composed ->
        GestureListPreference.save(requireContext(), key, composed)
        rebuild()
      }
    }
  }

  companion object {
    const val ARG_ID = "id"
  }
}

private fun NotificationCodeFragment.nameTaken(
  profiles: List<GestureProfiles.Profile>,
  name: String,
  exceptId: String?,
): Boolean =
  name.equals(getString(R.string.gesture_profile_default), ignoreCase = true) ||
    profiles.any { it.id != exceptId && it.name.equals(name, ignoreCase = true) }
