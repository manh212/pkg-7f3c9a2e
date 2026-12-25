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
    pref.summary = st.statusText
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
