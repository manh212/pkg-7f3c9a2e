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

package com.google.android.accessibility.talkback.soundthemes

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.webkit.MimeTypeMap
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.accessibility.AccessibilityViewCommand
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import com.google.android.accessibility.material.preference.AccessibilitySuitePreference
import com.google.android.accessibility.talkback.controlsounds.ControlSounds
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.individualfeedback.FeedbackItem
import com.google.android.accessibility.talkback.individualfeedback.SoundPreview
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * A row for each of Meridian's sounds in the theme in use, where the user can choose a sound file
 * to play in its place. Files are copied in on a background thread.
 */
class ThemeSoundsFragment : TalkbackBaseFragment() {
  private var draftId: String? = null
  private var closing = false
  private var discardDialog: AlertDialog? = null
  private lateinit var prefs: SharedPreferences
  private val soundPreview = SoundPreview()
  private var libraryPlayer: MediaPlayer? = null
  internal val executor: ExecutorService = Executors.newSingleThreadExecutor()
  private val rows = ArrayList<SoundRow>()
  private var resetPreference: Preference? = null

  // The item a sound file is being chosen for, kept in case the screen is recreated meanwhile.
  private var choosingFor: String? = null

  private val chooseSound: ActivityResultLauncher<Array<String>> =
    registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      val item = SoundThemes.SOUNDS.firstOrNull { it.key == choosingFor }
      choosingFor = null
      if (uri != null && item != null) setSound(item, uri)
    }

  private val exportTheme = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
    if (uri != null) {
      val context = requireContext().applicationContext
      val activity = requireActivity()
      val id = SoundThemes.activeId(prefs)
      if (!closing && available()) executor.execute {
        val message = SoundThemeExport.message(context, prefs, id, uri)
        activity.runOnUiThread {
          if (isAdded && !closing) showMessage(message)
          else com.google.android.accessibility.talkback.preference.PreferencesActivityUtils.announceText(message, context)
        }
      }
    }
  }

  public override fun getTitle(): CharSequence {
    val context = requireContext()
    val id = arguments?.getString(ARG_DRAFT)
    val theme = if (id != null) SoundThemes.theme(context, id) else
      SoundThemes.active(context, SharedPreferencesUtils.getSharedPreferences(context))
    // A draft that is gone closes the editor on resume.
    if (theme == null) return getString(R.string.theme_create)
    return getString(R.string.title_pref_theme_sounds_of, SoundThemesFragment.nameOf(context, theme))
  }

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    val context = requireContext()
    draftId = arguments?.getString(ARG_DRAFT)
    prefs = draftId?.let { id ->
      context.createDeviceProtectedStorageContext().getSharedPreferences(SoundThemes.draftPreferencesName(id), Context.MODE_PRIVATE).apply {
        edit().putString(SoundThemes.PREF_ACTIVE, id).apply()
      }
    } ?: SharedPreferencesUtils.getSharedPreferences(context)
    choosingFor = savedInstanceState?.getString(STATE_CHOOSING_FOR)
    // Like every settings screen, so that nothing is ever saved outside Meridian's settings.
    preferenceManager.setStorageDeviceProtected()
    draftId?.let { preferenceManager.sharedPreferencesName = SoundThemes.draftPreferencesName(it) }
    val screen = preferenceManager.createPreferenceScreen(context)
    preferenceScreen = screen

    if (draftId != null) {
      fun action(title: Int, click: () -> Unit) {
        screen.addPreference(AccessibilitySuitePreference(context).apply {
          setTitle(title)
          isPersistent = false
          isIconSpaceReserved = false
          setOnPreferenceClickListener { click(); true }
        })
      }
      requireActivity().onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() { confirmDiscard() }
      })
      action(R.string.theme_create_save) { saveDraft() }
      action(R.string.sound_theme_export) {
        try {
          val theme = resolveTheme() ?: return@action
          if (!closing) exportTheme.launch("${theme.manifest.name}.zip")
        } catch (e: ActivityNotFoundException) {
          showMessage(getString(R.string.sound_theme_no_picker))
        }
      }
    }

    val reset =
      AccessibilitySuitePreference(context).apply {
        setTitle(R.string.title_pref_theme_sounds_reset)
        isPersistent = false
        isIconSpaceReserved = false
        setOnPreferenceClickListener {
          confirmReset()
          true
        }
      }
    screen.addPreference(reset)
    resetPreference = reset

    val sounds =
      PreferenceCategory(context).apply {
        setTitle(R.string.theme_sounds_category)
        isIconSpaceReserved = false
      }
    screen.addPreference(sounds)
    rows.clear()
    val categories = linkedMapOf<Int, PreferenceCategory>()
    for (item in SoundThemes.SOUNDS) {
      val categoryTitle = when {
        item.key.startsWith("asst_") -> R.string.semantic_group_assistant
        item.key.startsWith("dictation_") -> R.string.semantic_group_dictation
        item.key.startsWith("photo_") -> R.string.semantic_group_photo
        item.key.startsWith("recorder_") -> R.string.semantic_group_recorder
        item.key.startsWith("control_") -> R.string.semantic_group_controls
        item.key.startsWith("vietnamese_") || item.key.startsWith("braille_") -> R.string.semantic_group_keyboards
        item.key.startsWith("stopwatch_") || item.key in setOf("clock_announcement", "countdown_finished") -> R.string.semantic_group_timers
        item.key == "notification_before" -> R.string.semantic_group_notifications
        else -> R.string.theme_sounds_category
      }
      val category = if (categoryTitle == R.string.theme_sounds_category) sounds else
        categories.getOrPut(categoryTitle) {
          PreferenceCategory(context).apply {
            setTitle(categoryTitle)
            isIconSpaceReserved = false
            screen.addPreference(this)
          }
        }
      val row =
        SoundRow(
          context,
          item,
          preview = { preview(item) },
          setNone = {
            if (!closing && available()) {
              SoundThemes.setNone(context, prefs, item)
              refresh()
            }
          },
          resetDefault = {
            if (!closing && available()) {
              SoundThemes.removeSound(context, prefs, item)
              refresh()
            }
          },
          chooseFile = { if (!closing && available()) launchChooser(item) },
          canPreview = {
            val theme = currentTheme()
            theme != null &&
              !SoundThemes.isNone(context, theme, item) &&
              (SoundThemes.soundFiles(theme)[item.key] != null ||
                SoundThemes.hasOwnSound(context, item.key))
          },
          isNone = { currentTheme()?.let { SoundThemes.isNone(context, it, item) } ?: false },
          canReset = {
            val theme = currentTheme()
            theme != null &&
              (item.key in SoundThemes.overrides(theme) || item.key in theme.manifest.sounds)
          },
        )
      row.setOnPreferenceClickListener {
        showChoices(item)
        true
      }
      category.addPreference(row)
      rows += row
    }
    refresh()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString(STATE_CHOOSING_FOR, choosingFor)
  }

  override fun onPause() {
    super.onPause()
    soundPreview.stop()
    stopLibrarySound()
  }

  override fun onDestroy() {
    super.onDestroy()
    discardDialog?.dismiss()
    executor.shutdown()
  }

  override fun onResume() {
    super.onResume()
    if (::prefs.isInitialized) available()
  }

  /**
   * Whether the draft being edited, if any, is still there, and marks it as in use so that it is
   * kept. If it is gone, closes the editor.
   */
  private fun available(): Boolean {
    val context = context ?: return false
    val id = draftId ?: return true
    if (SoundThemes.touchDraft(context, id)) return true
    if (!closing) {
      closing = true
      Toast.makeText(context, R.string.theme_create_draft_missing, Toast.LENGTH_LONG).show()
      requireActivity().finish()
    }
    return false
  }

  /** The theme being edited, or null if it is a draft that is gone, without closing the editor. */
  private fun currentTheme(): SoundTheme? {
    val context = context ?: return null
    val id = draftId ?: return SoundThemes.active(context, prefs)
    return SoundThemes.theme(context, id)
  }

  /** The theme being edited, or null if it is a draft that is gone. */
  private fun resolveTheme(): SoundTheme? {
    if (!available()) return null
    val context = requireContext()
    val id = draftId ?: return SoundThemes.active(context, prefs)
    return SoundThemes.theme(context, id)
  }

  private fun preview(item: FeedbackItem) {
    if (!closing && available()) soundPreview.play(requireContext(), prefs, item)
  }

  private fun saveDraft() {
    if (closing || !available()) return
    closing = true
    val activity = requireActivity()
    val app = requireContext().applicationContext
    val id = draftId!!
    executor.execute {
      var published = false
      try {
        SoundThemes.saveSettings(app, prefs)
        val saved = SoundThemes.saveDraft(app, id)
        published = true
        SoundThemes.activate(app, SharedPreferencesUtils.getSharedPreferences(app), saved.id)
      } catch (error: IOException) {
        if (!published) activity.runOnUiThread {
          closing = false
          if (isAdded && available()) {
            if (error is SoundThemes.DuplicateThemeException) askForNewName()
            else showMessage(getString(R.string.theme_create_save_failed))
          }
        }
      } catch (error: RuntimeException) {
        if (!published) activity.runOnUiThread {
          closing = false
          if (isAdded) showMessage(getString(R.string.theme_create_save_failed))
        }
      } finally {
        // The draft no longer exists after publishing, even if activation failed.
        if (published) activity.runOnUiThread { activity.finish() }
      }
    }
  }

  private fun askForNewName() {
    val context = requireContext()
    val form = ThemeForm(context)
    val input = form.field(R.string.theme_create_name, SoundThemeManifest.MAX_NAME_LENGTH).apply {
      setText(resolveTheme()?.manifest?.name)
    }
    val dialog = AlertDialog.Builder(context)
      .setTitle(R.string.theme_create_duplicate).setView(form.view)
      .setNegativeButton(android.R.string.cancel, null)
      .setPositiveButton(android.R.string.ok, null).create()
    var renaming = false
    dialog.setOnShowListener {
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        if (renaming || closing || !available()) return@setOnClickListener
        val name = input.text.toString().trim()
        if (name.isEmpty()) {
          input.error = getString(R.string.theme_create_name_required)
          input.requestFocus()
          return@setOnClickListener
        }
        val app = context.applicationContext
        val activity = requireActivity()
        val id = draftId!!
        renaming = true
        executor.execute {
          val renamed =
            try {
              SoundThemes.renameDraft(app, id, name)
              true
            } catch (error: IOException) {
              false
            }
          activity.runOnUiThread {
            if (!isAdded || closing) return@runOnUiThread
            renaming = false
            if (renamed) {
              dialog.dismiss()
              saveDraft()
            } else if (available()) {
              showMessage(getString(R.string.theme_create_save_failed))
            }
          }
        }
      }
    }
    dialog.show()
    input.requestFocus()
  }

  private fun confirmDiscard() {
    if (closing || discardDialog?.isShowing == true) return
    discardDialog = AlertDialog.Builder(requireContext())
      .setTitle(R.string.theme_create_discard_title)
      .setPositiveButton(R.string.theme_create_discard) { _, _ ->
        closing = true
        val app = requireContext().applicationContext
        val activity = requireActivity()
        val id = draftId!!
        // Finish copying any chosen sounds before deleting the draft.
        executor.execute {
          SoundThemes.discardDraft(app, id)
          activity.runOnUiThread { activity.finish() }
        }
      }
      .setNegativeButton(R.string.theme_create_keep_editing, null)
      .show()
  }

  /** Shows which sounds the theme replaces, and offers resetting only when it replaces some. */
  private fun refresh() {
    val context = context ?: return
    val theme = resolveTheme() ?: return
    val custom = SoundThemes.overrides(theme)
    for (row in rows) {
      row.summary =
        context.getString(
          when {
            SoundThemes.isNone(context, theme, row.item) -> R.string.theme_sound_summary_no_sound
            row.item.key in custom -> R.string.theme_sound_summary_custom
            SoundThemes.defaultSoundFile(theme, row.item) != null -> R.string.theme_sound_summary_default
            isControlSound(row.item) &&
              !SoundThemes.hasOwnSound(context, row.item.key) -> R.string.theme_sound_summary_none
            !SoundThemes.hasOwnSound(context, row.item.key) -> R.string.theme_sound_summary_no_sound
            else -> R.string.theme_sound_summary_default
          }
        )
    }
    val hasCustomModifications = custom.isNotEmpty() || theme.manifest.sounds.isNotEmpty()
    resetPreference?.isEnabled = hasCustomModifications
  }

  private fun showChoices(item: FeedbackItem) {
    val context = requireContext()
    if (closing || !available()) return
    val theme = resolveTheme() ?: return
    val isNone = SoundThemes.isNone(context, theme, item)
    val hasCustom = item.key in SoundThemes.overrides(theme)
    val hasSound = SoundThemes.soundFiles(theme)[item.key] != null
    val choices = ArrayList<Pair<Int, () -> Unit>>()
    choices +=
      R.string.theme_sound_choose to
        {
          launchChooser(item)
        }
    choices +=
      R.string.theme_sound_choose_library to
        {
          showLibrary(item)
        }
    if (!isNone && (hasSound || SoundThemes.hasOwnSound(context, item.key))) {
      choices += R.string.theme_sound_preview to { preview(item) }
    }
    if (!isNone) {
      choices +=
        R.string.theme_sound_none to
          {
            if (!closing && available()) {
              SoundThemes.setNone(context, prefs, item)
              refresh()
            }
          }
    }
    if (hasCustom || item.key in theme.manifest.sounds) {
      val label =
        when {
          !theme.isBuiltIn && isControlSound(item) &&
            !SoundThemes.hasOwnSound(context, item.key) -> R.string.theme_sound_remove
          else -> R.string.theme_sound_use_default
        }
      choices +=
        label to
          {
            if (!closing && available()) {
              SoundThemes.removeSound(context, prefs, item)
              refresh()
            }
          }
    }
    AlertDialog.Builder(context)
      .setTitle(getString(R.string.theme_sound_dialog_title, getString(item.title), item.key))
      .setItems(choices.map { getString(it.first) }.toTypedArray()) { _, which ->
        choices[which].second()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showLibrary(item: FeedbackItem) {
    if (closing || !available()) return
    val context = requireContext()
    val names = ArrayList<String>()
    names += getString(R.string.theme_sound_library_default)
    names += SOUND_LIBRARY.map { it.name }
    val listView = ListView(context)
    listView.accessibilityDelegate =
      object : View.AccessibilityDelegate() {
        override fun onRequestSendAccessibilityEvent(
          host: ViewGroup,
          child: View,
          event: AccessibilityEvent,
        ): Boolean {
          if (event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
            val position = listView.getPositionForView(child)
            if (position == 0) playDefaultSound(item)
            else if (position > 0) playLibrarySound(SOUND_LIBRARY[position - 1].resId)
          }
          return super.onRequestSendAccessibilityEvent(host, child, event)
        }
      }
    listView.adapter =
      object : BaseAdapter() {
        override fun getCount(): Int = names.size

        override fun getItem(position: Int): Any = names[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
          val density = context.resources.displayMetrics.density
          val view =
            (convertView as? TextView)
              ?: TextView(context).apply {
                setPadding((16 * density).toInt(), (12 * density).toInt(), (16 * density).toInt(), (12 * density).toInt())
                textSize = 18f
              }
          view.text = names[position]
          return view
        }
      }
    val dialog =
      AlertDialog.Builder(context)
        .setTitle(getString(R.string.theme_sound_dialog_title, getString(item.title), item.key))
        .setView(listView)
        .setNegativeButton(android.R.string.cancel, null)
        .create()
    listView.setOnItemClickListener { _, _, position, _ ->
      dialog.dismiss()
      if (position == 0) {
        if (!closing && available()) {
          SoundThemes.removeSound(context, prefs, item)
          refresh()
          preview(item)
        }
      } else {
        setLibrarySound(item, SOUND_LIBRARY[position - 1])
      }
    }
    dialog.setOnDismissListener {
      stopLibrarySound()
      soundPreview.stop()
    }
    dialog.show()
  }

  private fun setLibrarySound(item: FeedbackItem, sound: LibrarySound) {
    if (closing || !available()) return
    val context = requireContext().applicationContext
    val activity = requireActivity()
    executor.execute {
      val result =
        try {
          context.resources.openRawResource(sound.resId).use {
            SoundThemes.setSound(context, prefs, item, it, "ogg")
          }
        } catch (e: IOException) {
          SoundThemes.Result.FAILED
        } catch (e: RuntimeException) {
          SoundThemes.Result.FAILED
        }
      activity.runOnUiThread {
        if (!isAdded || closing) return@runOnUiThread
        refresh()
        when (result) {
          SoundThemes.Result.OK -> preview(item)
          SoundThemes.Result.TOO_LARGE -> showMessage(getString(R.string.theme_sound_too_large))
          SoundThemes.Result.NOT_AUDIO -> showMessage(getString(R.string.theme_sound_not_audio))
          SoundThemes.Result.FAILED -> showMessage(getString(R.string.theme_sound_failed))
        }
      }
    }
  }

  private fun playLibrarySound(resId: Int) {
    stopLibrarySound()
    soundPreview.stop()
    val context = requireContext()
    val attributes =
      AudioAttributes.Builder()
        .setUsage(FailoverTextToSpeech.speechUsage(context))
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    libraryPlayer =
      MediaPlayer.create(context, resId, attributes, 0)?.apply {
        setOnCompletionListener {
          if (libraryPlayer === it) {
            libraryPlayer = null
          }
          it.release()
        }
        start()
      }
  }

  private fun playDefaultSound(item: FeedbackItem) {
    stopLibrarySound()
    soundPreview.stop()
    val context = requireContext()
    val theme = currentTheme() ?: return
    val file = SoundThemes.defaultSoundFile(theme, item)
    if (file != null) {
      val attributes = AudioAttributes.Builder()
        .setUsage(FailoverTextToSpeech.speechUsage(context))
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
      val created = MediaPlayer()
      try {
        created.setAudioAttributes(attributes)
        created.setDataSource(file.path)
        created.prepare()
        libraryPlayer = created
        created.setOnCompletionListener {
          if (libraryPlayer === it) libraryPlayer = null
          it.release()
        }
        created.start()
      } catch (e: Exception) {
        if (libraryPlayer === created) libraryPlayer = null
        created.release()
      }
    } else {
      val resId = OriginalFeatureSounds.originalResource(item.key)
        ?: context.resources.getIdentifier(item.resourceNames.first(), "raw", context.packageName)
      if (resId != 0) playLibrarySound(resId)
    }
  }

  private fun stopLibrarySound() {
    libraryPlayer?.release()
    libraryPlayer = null
  }

  private fun launchChooser(item: FeedbackItem) {
    choosingFor = item.key
    try {
      chooseSound.launch(SOUND_TYPES)
    } catch (e: ActivityNotFoundException) {
      // Watches have no document picker.
      choosingFor = null
      showMessage(getString(R.string.sound_theme_no_picker))
    }
  }

  private fun confirmReset() {
    val context = requireContext()
    AlertDialog.Builder(context)
      .setMessage(R.string.theme_sounds_reset_confirm)
      .setPositiveButton(R.string.theme_sounds_reset_button) { _, _ ->
        if (!closing && available()) {
          SoundThemes.removeAllSounds(context, prefs)
          refresh()
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun setSound(item: FeedbackItem, uri: Uri) {
    if (closing || !available()) return
    val context = requireContext().applicationContext
    val extension = extensionOf(context, uri)
    val activity = requireActivity()
    executor.execute {
      val result =
        try {
          context.contentResolver.openInputStream(uri)?.use {
            SoundThemes.setSound(context, prefs, item, it, extension)
          } ?: SoundThemes.Result.FAILED
        } catch (e: IOException) {
          SoundThemes.Result.FAILED
        } catch (e: RuntimeException) {
          // Another app's provider can throw anything, such as SecurityException.
          SoundThemes.Result.FAILED
        }
      activity.runOnUiThread {
        if (!isAdded || closing) return@runOnUiThread
        refresh()
        when (result) {
          SoundThemes.Result.OK -> preview(item)
          SoundThemes.Result.TOO_LARGE -> showMessage(getString(R.string.theme_sound_too_large))
          SoundThemes.Result.NOT_AUDIO -> showMessage(getString(R.string.theme_sound_not_audio))
          SoundThemes.Result.FAILED -> showMessage(getString(R.string.theme_sound_failed))
        }
      }
    }
  }

  private fun showMessage(message: CharSequence) {
    AlertDialog.Builder(requireContext())
      .setMessage(message)
      .setPositiveButton(android.R.string.ok, null)
      .show()
  }

  /** Returns the extension of a chosen file, from its name, or else from its type. */
  private fun extensionOf(context: Context, uri: Uri): String {
    val name =
      try {
        context.contentResolver
          .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
          ?.use { if (it.moveToFirst()) it.getString(0) else null }
      } catch (e: RuntimeException) {
        null
      }
    SoundThemes.extensionOf(name)?.let {
      return it
    }
    val type = context.contentResolver.getType(uri)
    val fromType = type?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
    return SoundThemes.extensionOf("sound.$fromType") ?: DEFAULT_EXTENSION
  }

  /** A row for one sound, with accessibility actions. */
  private class SoundRow(
    context: Context,
    val item: FeedbackItem,
    private val preview: () -> Unit,
    private val setNone: () -> Unit,
    private val resetDefault: () -> Unit,
    private val chooseFile: () -> Unit,
    private val canPreview: () -> Boolean,
    private val isNone: () -> Boolean,
    private val canReset: () -> Boolean,
  ) : AccessibilitySuitePreference(context) {
    init {
      key = "pref_theme_sound_${item.key}"
      isPersistent = false
      isIconSpaceReserved = false
      setTitle(item.title)
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
      super.onBindViewHolder(holder)
      // Rows are reused for other sounds, so every bind replaces the action.
      if (canPreview()) {
        val previewLabel = context.getString(R.string.theme_sound_preview)
        ViewCompat.replaceAccessibilityAction(
          holder.itemView,
          AccessibilityActionCompat(ACTION_PREVIEW, previewLabel),
          previewLabel,
          AccessibilityViewCommand { _, _ ->
            preview()
            true
          },
        )
      } else {
        ViewCompat.removeAccessibilityAction(holder.itemView, ACTION_PREVIEW)
      }

      if (!isNone()) {
        val noneLabel = context.getString(R.string.theme_sound_action_set_none)
        ViewCompat.replaceAccessibilityAction(
          holder.itemView,
          AccessibilityActionCompat(ACTION_NONE, noneLabel),
          noneLabel,
          AccessibilityViewCommand { _, _ ->
            setNone()
            true
          },
        )
      } else {
        ViewCompat.removeAccessibilityAction(holder.itemView, ACTION_NONE)
      }

      if (canReset()) {
        val resetLabel = context.getString(R.string.theme_sound_use_default)
        ViewCompat.replaceAccessibilityAction(
          holder.itemView,
          AccessibilityActionCompat(ACTION_RESET, resetLabel),
          resetLabel,
          AccessibilityViewCommand { _, _ ->
            resetDefault()
            true
          },
        )
      } else {
        ViewCompat.removeAccessibilityAction(holder.itemView, ACTION_RESET)
      }

      val chooseLabel = context.getString(R.string.theme_sound_choose)
      ViewCompat.replaceAccessibilityAction(
        holder.itemView,
        AccessibilityActionCompat(ACTION_CHOOSE, chooseLabel),
        chooseLabel,
        AccessibilityViewCommand { _, _ ->
          chooseFile()
          true
        },
      )
    }
  }

  companion object {
    const val ARG_DRAFT = "theme_draft"
    val ACTION_PREVIEW = R.id.accessibility_custom_action_0
    val ACTION_NONE = R.id.accessibility_custom_action_1
    val ACTION_RESET = R.id.accessibility_custom_action_2
    val ACTION_CHOOSE = R.id.accessibility_custom_action_3
    const val STATE_CHOOSING_FOR = "choosing_for"
    const val DEFAULT_EXTENSION = "wav"
    val SOUND_TYPES = arrayOf("audio/*", "application/ogg")

    fun isControlSound(item: FeedbackItem): Boolean = item.key in ControlSounds.SOUNDS

  }
}
