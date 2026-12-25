package com.google.android.accessibility.talkback.remotecontrol

import android.app.AlertDialog
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment

open class RemoteControlFragment : TalkbackBaseFragment(R.xml.remote_control_preferences) {

  private var statusPref: Preference? = null
  private var sendFilePref: Preference? = null
  private var sendFolderPref: Preference? = null

  private val pickFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    val ctx = context ?: return@registerForActivityResult
    if (uri != null) {
      RemoteFileTransfer.sendDocumentUri(ctx, uri)
    }
  }

  private val pickFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
    val ctx = context ?: return@registerForActivityResult
    if (uri != null) {
      RemoteFileTransfer.sendFolderTreeUri(ctx, uri)
    }
  }

  private val stateListener: (RemoteControlManager.UiState) -> Unit = { st ->
    updateStatusUi(st)
  }

  override fun getTitle(): CharSequence = getString(R.string.title_pref_remote_control)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    statusPref = findPreference("pref_remote_control_status")
    sendFilePref = findPreference("pref_remote_control_send_file")
    sendFolderPref = findPreference("pref_remote_control_send_folder")

    statusPref?.setOnPreferenceClickListener {
      if (RemoteControlManager.isActiveSession()) {
        RemoteControlManager.disconnect("ui_button")
      }
      true
    }

    findPreference<Preference>("pref_remote_control_connect")?.setOnPreferenceClickListener {
      showCodeDialog(
        title = getString(R.string.remote_control_connect_title),
        hint = "Nhập mã 6 số của thiết bị kia",
        prefill = "",
        positiveLabel = "Kết nối",
      ) { code ->
        RemoteControlManager.startController(requireContext(), code)
      }
      true
    }

    findPreference<Preference>("pref_remote_control_host")?.setOnPreferenceClickListener {
      val saved = RemoteControlManager.getSavedHostCode(requireContext())
      showCodeDialog(
        title = getString(R.string.remote_control_host_title),
        hint = "Tự đặt mã 6 số (sẽ được ghi nhớ)",
        prefill = saved,
        positiveLabel = "Bắt đầu chờ kết nối",
      ) { code ->
        RemoteControlManager.startHost(requireContext(), code)
      }
      true
    }

    sendFilePref?.setOnPreferenceClickListener {
      if (!RemoteControlManager.isConnected()) {
        RemoteControlManager.speakLocal("Cần kết nối hai thiết bị trước khi gửi tệp.", interrupt = true)
      } else {
        pickFileLauncher.launch(arrayOf("*/*"))
      }
      true
    }

    sendFolderPref?.setOnPreferenceClickListener {
      if (!RemoteControlManager.isConnected()) {
        RemoteControlManager.speakLocal("Cần kết nối hai thiết bị trước khi gửi thư mục.", interrupt = true)
      } else {
        pickFolderLauncher.launch(null)
      }
      true
    }

    updateStatusUi(RemoteControlManager.currentState())
  }

  override fun onResume() {
    super.onResume()
    RemoteControlManager.addListener(stateListener)
  }

  override fun onPause() {
    RemoteControlManager.removeListener(stateListener)
    super.onPause()
  }

  private fun updateStatusUi(st: RemoteControlManager.UiState) {
    val pref = statusPref ?: return
    pref.summary = if (st.role != RemoteControlManager.Role.IDLE) {
      "${st.statusText} — Chạm để ngắt kết nối"
    } else {
      st.statusText
    }
    val connected = st.role == RemoteControlManager.Role.CONTROLLER_CONNECTED ||
      st.role == RemoteControlManager.Role.HOST_CONNECTED
    sendFilePref?.isEnabled = connected
    sendFolderPref?.isEnabled = connected
  }

  private fun showCodeDialog(
    title: String,
    hint: String,
    prefill: String,
    positiveLabel: String,
    onSubmit: (String) -> Unit,
  ) {
    val ctx = context ?: return
    val input = EditText(ctx).apply {
      inputType = InputType.TYPE_CLASS_NUMBER
      filters = arrayOf(InputFilter.LengthFilter(6))
      setHint(hint)
      if (prefill.isNotEmpty()) {
        setText(prefill)
        setSelection(prefill.length)
      }
    }
    AlertDialog.Builder(ctx)
      .setTitle(title)
      .setView(input)
      .setPositiveButton(positiveLabel) { _, _ ->
        onSubmit(input.text?.toString().orEmpty())
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }
}
