package com.google.android.accessibility.talkback.remotecontrol

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.text.Normalizer
import java.util.Locale

/**
 * Guards high-impact remote clicks on the host device (finance, deletion/uninstall,
 * permissions/security, and sending messages/posts), requiring explicit host confirmation
 * when enabled (default: ON). Intentionally excludes phone calls and app installation.
 */
object RemoteActionGuard {

  const val PREF_CONFIRM_IMPORTANT = "pref_remote_control_confirm_important"

  private val DIACRITICS = Regex("\\p{Mn}+")
  private val NON_ALNUM = Regex("[^a-z0-9]+")

  private val BENIGN_EXCLUSIONS = Regex(
    "\\b(backspace|xoa ky tu|xoa chu|xoa noi dung tim kiem|xoa tim kiem|clear query|clear search|clear text|delete key)\\b"
  )

  private val DIRECT_FINANCE = Regex(
    "\\b(chuyen tien|thanh toan|mua ngay|mua hang|dat hang|xac nhan giao dich|nap tien|rut tien|" +
      "pay|pay now|transfer|checkout|purchase|buy now|confirm payment|place order|send money)\\b"
  )

  private val DIRECT_DELETE_RESET = Regex(
    "\\b(xoa|xoa vinh vien|xoa tat ca|xoa tai khoan|go cai dat|go bo|dat lai|khoi phuc cai dat goc|" +
      "dinh dang|delete|remove|uninstall|erase|wipe|factory reset|reset phone|clear all data|clear data)\\b"
  )

  private val DIRECT_SECURITY_PERMISSION = Regex(
    "\\b(cap quyen|cho phep|luon cho phep|chi lan nay|cho phep khi dung ung dung|" +
      "doi mat khau|tat khoa man hinh|grant|allow|allow all the time|while using the app|only this time|" +
      "change password)\\b"
  )

  private val DIRECT_SEND_MESSAGE = Regex(
    "\\b(gui|gui tin nhan|gui di|gui email|gui thu|gui ngay|dang|dang bai|binh luan|chia se ngay|" +
      "send|send message|post|publish|reply and send)\\b"
  )

  private val FINANCE_CONTEXT = Regex(
    "(momo|zalopay|vnpay|vietcombank|techcombank|mbbank|mbmobile|bidv|agribank|vpbank|" +
      "tpbank|sacombank|vietinbank|shopeepay|banking|payment|checkout|" +
      "\\b(ngan hang|vi dien tu|thanh toan|chuyen tien|mb bank|acb|vcb)\\b)"
  )

  private val SECURITY_CONTEXT = Regex(
    "(permissioncontroller|\\b(quyen truy cap|permission|permissions|tro nang|" +
      "accessibility|quan tri thiet bi|device admin)\\b)"
  )

  private val CONTEXT_CONFIRM_BUTTON = Regex(
    "\\b(xac nhan|tiep tuc|dong y|hoan tat|kich hoat|bat|" +
      "confirm|submit|continue|activate|enable|turn on|ok|yes)\\b"
  )

  fun isConfirmImportantEnabled(context: Context): Boolean =
    SharedPreferencesUtils.getSharedPreferences(context)
      .getBoolean(PREF_CONFIRM_IMPORTANT, true)

  fun normalize(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val replaced = raw
      .replace('đ', 'd')
      .replace('Đ', 'D')
      .lowercase(Locale.ROOT)
    val decomposed = Normalizer.normalize(replaced, Normalizer.Form.NFD)
    return NON_ALNUM.replace(DIACRITICS.replace(decomposed, ""), " ").trim()
  }

  /**
   * Returns a concise display label if clicking this node should prompt the host for confirmation,
   * or null if the action is routine (including phone calls, app installation, and IME keys).
   */
  fun matchImportantAction(
    nodeLabel: String?,
    viewId: String? = null,
    packageName: String? = null,
    screenContext: String? = null,
    isImeWindow: Boolean = false,
  ): String? {
    if (isImeWindow) return null
    val display = nodeLabel?.trim().orEmpty()
    val normLabel = normalize(display)
    if (normLabel.isEmpty()) return null
    if (BENIGN_EXCLUSIONS.containsMatchIn(normLabel)) return null

    val normViewId = normalize(viewId)
    val normPkg = normalize(packageName)
    val normScreen = normalize(screenContext)
    val combinedContext = listOf(normPkg, normViewId, normScreen)
      .filter { it.isNotEmpty() }
      .joinToString(" ")

    val isImportant =
      DIRECT_FINANCE.containsMatchIn(normLabel) ||
        DIRECT_DELETE_RESET.containsMatchIn(normLabel) ||
        DIRECT_SECURITY_PERMISSION.containsMatchIn(normLabel) ||
        DIRECT_SEND_MESSAGE.containsMatchIn(normLabel) ||
        (FINANCE_CONTEXT.containsMatchIn(combinedContext) && CONTEXT_CONFIRM_BUTTON.containsMatchIn(normLabel)) ||
        (SECURITY_CONTEXT.containsMatchIn(combinedContext) && CONTEXT_CONFIRM_BUTTON.containsMatchIn(normLabel))

    if (!isImportant) return null
    return if (display.length > 80) display.take(77).trimEnd() + "..." else display
  }

  fun matchImportantNode(
    node: AccessibilityNodeInfo?,
    screenContext: String? = null,
    isImeWindow: Boolean = false,
  ): String? {
    if (node == null || isImeWindow) return null
    val label = extractNodeLabel(node)
    return matchImportantAction(
      nodeLabel = label,
      viewId = node.viewIdResourceName,
      packageName = node.packageName?.toString(),
      screenContext = screenContext,
      isImeWindow = isImeWindow,
    )
  }

  fun extractNodeLabel(node: AccessibilityNodeInfo, depth: Int = 0): String {
    val parts = mutableListOf<String>()
    fun addPart(cs: CharSequence?) {
      val s = cs?.toString()?.trim().orEmpty()
      if (s.isNotEmpty() && !parts.contains(s)) parts.add(s)
    }
    addPart(node.contentDescription)
    addPart(node.text)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      addPart(node.stateDescription)
    }
    if (parts.isEmpty() && depth < 2) {
      val count = node.childCount.coerceAtMost(8)
      for (i in 0 until count) {
        val child = node.getChild(i) ?: continue
        val childLabel = extractNodeLabel(child, depth + 1)
        if (childLabel.isNotEmpty()) {
          addPart(childLabel)
        }
      }
    }
    return parts.joinToString(" ").trim()
  }

  fun isActivationGesture(service: TalkBackService, gestureId: Int): Boolean {
    if (
      gestureId == AccessibilityService.GESTURE_DOUBLE_TAP ||
      gestureId == AccessibilityService.GESTURE_DOUBLE_TAP_AND_HOLD
    ) {
      return true
    }
    val action = service.gestureShortcutMapping?.getActionKeyFromGestureId(gestureId) ?: return false
    return isActivationAction(service, action)
  }

  fun isLongClickGesture(service: TalkBackService, gestureId: Int): Boolean {
    if (gestureId == AccessibilityService.GESTURE_DOUBLE_TAP_AND_HOLD) return true
    val action = service.gestureShortcutMapping?.getActionKeyFromGestureId(gestureId) ?: return false
    return action == service.getString(R.string.shortcut_value_perform_long_click_action)
  }

  fun isActivationAction(context: Context, action: String): Boolean {
    return action == context.getString(R.string.shortcut_value_perform_click_action) ||
      action == context.getString(R.string.shortcut_value_perform_long_click_action)
  }

  fun isLongClickAction(context: Context, action: String): Boolean {
    return action == context.getString(R.string.shortcut_value_perform_long_click_action)
  }
}
