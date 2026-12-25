package com.google.android.accessibility.talkback.remotecontrol

import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteActionGuardTest {

  private val context get() = RuntimeEnvironment.getApplication()

  @Before
  fun setUp() {
    SharedPreferencesUtils.getSharedPreferences(context).edit().clear().commit()
  }

  @Test
  fun confirmImportantPreference_defaultsToTrue_andCanBeToggledOff() {
    assertTrue(RemoteActionGuard.isConfirmImportantEnabled(context))

    SharedPreferencesUtils.getSharedPreferences(context)
      .edit()
      .putBoolean(RemoteActionGuard.PREF_CONFIRM_IMPORTANT, false)
      .commit()

    assertFalse(RemoteActionGuard.isConfirmImportantEnabled(context))
  }

  @Test
  fun matchImportantAction_matchesFinanceDeleteSecurityAndSendMessage() {
    assertEquals("Chuyển tiền", RemoteActionGuard.matchImportantAction("Chuyển tiền"))
    assertEquals("Thanh toán ngay", RemoteActionGuard.matchImportantAction("Thanh toán ngay"))
    assertEquals(
      "Xác nhận",
      RemoteActionGuard.matchImportantAction("Xác nhận", packageName = "com.mservice.momotransfer"),
    )
    assertEquals("Xóa vĩnh viễn", RemoteActionGuard.matchImportantAction("Xóa vĩnh viễn"))
    assertEquals("Gỡ cài đặt", RemoteActionGuard.matchImportantAction("Gỡ cài đặt"))
    assertEquals("Cho phép", RemoteActionGuard.matchImportantAction("Cho phép"))
    assertEquals(
      "Bật",
      RemoteActionGuard.matchImportantAction("Bật", screenContext = "Dịch vụ trợ năng"),
    )
    assertEquals("Gửi", RemoteActionGuard.matchImportantAction("Gửi"))
    assertEquals("Gửi tin nhắn", RemoteActionGuard.matchImportantAction("Gửi tin nhắn"))
    assertEquals("Send", RemoteActionGuard.matchImportantAction("Send"))
    assertEquals("Đăng bài", RemoteActionGuard.matchImportantAction("Đăng bài"))
  }

  @Test
  fun matchImportantAction_excludesPhoneCallsAppInstallRoutineButtonsAndImeKeys() {
    // Phone calls and app installation are explicitly excluded per user preference
    assertNull(RemoteActionGuard.matchImportantAction("Gọi"))
    assertNull(RemoteActionGuard.matchImportantAction("Gọi điện"))
    assertNull(RemoteActionGuard.matchImportantAction("Gọi video"))
    assertNull(RemoteActionGuard.matchImportantAction("Call"))
    assertNull(
      RemoteActionGuard.matchImportantAction("Cài đặt", packageName = "com.google.android.packageinstaller")
    )
    assertNull(RemoteActionGuard.matchImportantAction("Cài đặt ứng dụng"))
    assertNull(RemoteActionGuard.matchImportantAction("Install"))

    // Routine navigation / non-sensitive controls
    assertNull(RemoteActionGuard.matchImportantAction("Quay lại"))
    assertNull(RemoteActionGuard.matchImportantAction("Tiếp theo"))
    assertNull(RemoteActionGuard.matchImportantAction("Cài đặt chung"))
    assertNull(RemoteActionGuard.matchImportantAction("Phát nhạc"))

    // Keyboard backspace / search clear / IME window keys
    assertNull(RemoteActionGuard.matchImportantAction("Xóa ký tự"))
    assertNull(RemoteActionGuard.matchImportantAction("Backspace"))
    assertNull(RemoteActionGuard.matchImportantAction("Xóa nội dung tìm kiếm"))
    assertNull(RemoteActionGuard.matchImportantAction("Gửi", isImeWindow = true))
  }
}
