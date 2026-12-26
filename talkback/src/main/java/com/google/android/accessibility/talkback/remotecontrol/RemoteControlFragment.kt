package com.google.android.accessibility.talkback.remotecontrol

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.utils.SharedPreferencesUtils

open class RemoteControlFragment : TalkbackBaseFragment(R.xml.remote_control_preferences) {

  private var statusPref: Preference? = null
  private var trustedDevicesPref: Preference? = null
  private val stateListener: (RemoteControlManager.UiState) -> Unit = { st ->
    updateStatusUi(st)
  }

  override fun getTitle(): CharSequence = getString(R.string.title_pref_remote_control)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    statusPref = findPreference("pref_remote_control_status")
    statusPref?.setOnPreferenceClickListener {
      if (RemoteControlManager.isActiveSession()) {
        RemoteControlManager.disconnect("ui_button")
      }
      true
    }

    findPreference<Preference>("pref_remote_control_connect")?.setOnPreferenceClickListener {
      showCodeDialog(
        title = getString(R.string.remote_control_connect_title),
        prefill = "",
        positiveLabel = "Kết nối",
      ) { code ->
        RemoteControlManager.startController(requireContext(), code)
      }
      true
    }

    findPreference<Preference>("pref_remote_control_host")?.setOnPreferenceClickListener {
      val ctx = requireContext()
      if (hasAcceptedHostConsent(ctx)) {
        openHostCodeDialog(ctx)
      } else {
        showHostConsentDialog(ctx) {
          markHostConsentAccepted(ctx)
          openHostCodeDialog(ctx)
        }
      }
      true
    }

    trustedDevicesPref = findPreference("pref_remote_control_trusted_devices")
    trustedDevicesPref?.setOnPreferenceClickListener {
      showTrustedDevicesDialog(requireContext())
      true
    }

    updateStatusUi(RemoteControlManager.currentState())
    refreshTrustedDevicesPreference()
  }

  override fun onResume() {
    super.onResume()
    RemoteControlManager.addListener(stateListener)
    refreshTrustedDevicesPreference()
  }

  override fun onPause() {
    RemoteControlManager.removeListener(stateListener)
    super.onPause()
  }

  private fun updateStatusUi(st: RemoteControlManager.UiState) {
    val pref = statusPref ?: return
    pref.summary = st.statusText
  }

  private fun refreshTrustedDevicesPreference() {
    val ctx = context ?: return
    val pref = trustedDevicesPref ?: return
    val devices = RemoteTrustedDevices.list(ctx)
    pref.isVisible = devices.isNotEmpty()
  }

  private fun showTrustedDevicesDialog(ctx: Context) {
    val devices = RemoteTrustedDevices.list(ctx)
    if (devices.isEmpty()) {
      refreshTrustedDevicesPreference()
      return
    }
    val labels = devices.map { "${it.name} — ${it.mode.labelVi}" }.toTypedArray()
    val builder = AlertDialog.Builder(ctx)
      .setTitle(getString(R.string.remote_control_trusted_devices_title))
      .setItems(labels) { _, which ->
        val selected = devices.getOrNull(which) ?: return@setItems
        showSingleTrustedDeviceDialog(ctx, selected)
      }
      .setNegativeButton("Đóng", null)
    if (devices.size >= 2) {
      builder.setNeutralButton("Xóa tất cả") { _, _ ->
        confirmClearAllTrustedDevices(ctx)
      }
    }
    builder.show()
  }

  private fun showSingleTrustedDeviceDialog(ctx: Context, device: RemoteTrustedDevices.TrustedDevice) {
    val actions = arrayOf(
      "Đổi chế độ quyền (${device.mode.labelVi})",
      "Xóa khỏi danh sách tin cậy",
    )
    AlertDialog.Builder(ctx)
      .setTitle(device.name)
      .setItems(actions) { _, which ->
        when (which) {
          0 -> showChangeTrustedModeDialog(ctx, device)
          1 -> {
            RemoteTrustedDevices.remove(ctx, device.deviceId)
            refreshTrustedDevicesPreference()
            if (RemoteTrustedDevices.list(ctx).isNotEmpty()) {
              showTrustedDevicesDialog(ctx)
            }
          }
        }
      }
      .setNegativeButton("Hủy", null)
      .show()
  }

  private fun showChangeTrustedModeDialog(ctx: Context, device: RemoteTrustedDevices.TrustedDevice) {
    val modes = RemoteSessionMode.values()
    val labels = modes.map { it.dialogOptionVi }.toTypedArray()
    val currentIdx = modes.indexOf(device.mode).coerceAtLeast(0)
    AlertDialog.Builder(ctx)
      .setTitle("Chọn chế độ cho ${device.name}")
      .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
        val chosen = modes.getOrNull(which) ?: return@setSingleChoiceItems
        RemoteTrustedDevices.updateMode(ctx, device.deviceId, chosen)
        dialog.dismiss()
        refreshTrustedDevicesPreference()
        showTrustedDevicesDialog(ctx)
      }
      .setNegativeButton("Hủy", null)
      .show()
  }

  private fun confirmClearAllTrustedDevices(ctx: Context) {
    AlertDialog.Builder(ctx)
      .setTitle("Xóa tất cả thiết bị tin cậy")
      .setMessage("Các thiết bị trước đây sẽ cần bạn xác nhận lại khi kết nối. Bạn có chắc muốn xóa tất cả không?")
      .setPositiveButton("Xóa tất cả") { _, _ ->
        RemoteTrustedDevices.clearAll(ctx)
        refreshTrustedDevicesPreference()
      }
      .setNegativeButton("Hủy", null)
      .show()
  }

  private fun openHostCodeDialog(ctx: Context) {
    val saved = RemoteControlManager.getSavedHostCode(ctx)
    showCodeDialog(
      title = getString(R.string.remote_control_host_title),
      prefill = saved,
      positiveLabel = "Bắt đầu",
    ) { code ->
      RemoteControlManager.startHost(ctx, code)
    }
  }

  private fun showHostConsentDialog(ctx: Context, onAccepted: () -> Unit) {
    AlertDialog.Builder(ctx)
      .setTitle("Cảnh báo bảo mật khi cho phép điều khiển")
      .setMessage(HOST_CONSENT_MESSAGE)
      .setPositiveButton("Tôi đồng ý và đã hiểu tất cả") { _, _ ->
        onAccepted()
      }
      .setNegativeButton("Hủy", null)
      .show()
  }

  private fun showCodeDialog(
    title: String,
    prefill: String,
    positiveLabel: String,
    onSubmit: (String) -> Unit,
  ) {
    val ctx = context ?: return
    val input = EditText(ctx).apply {
      inputType = InputType.TYPE_CLASS_NUMBER
      filters = arrayOf(InputFilter.LengthFilter(6))
      hint = CODE_INPUT_LABEL
      contentDescription = CODE_INPUT_LABEL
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
      .setNegativeButton("Hủy", null)
      .show()
  }

  companion object {
    internal const val PREF_HOST_CONSENT_ACCEPTED = "pref_remote_control_host_consent_accepted"
    internal const val CODE_INPUT_LABEL = "Nhập mật mã bảo vệ 6 chữ số"
    internal const val HOST_CONSENT_MESSAGE =
      "Khi cho phép máy khác điều khiển điện thoại này, người điều khiển có thể thực hiện gần như mọi thao tác giống như đang cầm trực tiếp máy của bạn:\n\n" +
        "• Chạm, rê khám phá toàn bộ màn hình và nghe nội dung đang hiển thị.\n" +
        "• Mở ứng dụng, bấm nút, thực hiện mọi cử chỉ điều khiển.\n" +
        "• Nhập trực tiếp văn bản, mật khẩu, mã xác nhận và gửi hoặc nhận tệp.\n\n" +
        "Hãy hết sức thận trọng và chỉ cung cấp mã bảo vệ cho người bạn thực sự tin tưởng.\n\n" +
        "Bạn có thể tạm dừng quyền điều khiển bất kỳ lúc nào bằng cách nhấn phím giảm âm lượng, hoặc dừng hẳn ngay lập tức bằng cách nhấn phím tăng âm lượng."

    internal fun hasAcceptedHostConsent(context: Context): Boolean =
      SharedPreferencesUtils.getSharedPreferences(context)
        .getBoolean(PREF_HOST_CONSENT_ACCEPTED, false)

    internal fun markHostConsentAccepted(context: Context) {
      SharedPreferencesUtils.getSharedPreferences(context)
        .edit()
        .putBoolean(PREF_HOST_CONSENT_ACCEPTED, true)
        .apply()
    }
  }
}
