package com.google.android.accessibility.talkback.appstore

import org.junit.Assert.*
import org.junit.Test

class LauncherLayoutIntentTest {
  @Test fun logExamplesPreserveTheAppAndCoordinates() {
    val first = LauncherLayoutIntent.parse("di chuyển ứng dụng Facebook lên hàng một cột một")!!
    assertEquals("Facebook", first.label)
    assertTrue(first.move)
    assertEquals(1, first.row)
    assertEquals(1, first.column)
    assertEquals(0, first.page)
    val page = LauncherLayoutIntent.parse("di chuyển ứng dụng Facebook vào hàng một cột một trang một")!!
    assertEquals(1, page.page)
    val add = LauncherLayoutIntent.parse("đưa ứng dụng Gmail vào màn hình chính")!!
    assertEquals("Gmail", add.label)
    assertFalse(add.move)
    assertEquals(0, add.row)
  }

  @Test fun payloadsAndInvalidCoordinatesAreNotLayoutActions() {
    for (command in listOf("nhắn tin đưa Gmail vào màn hình chính", "đừng di chuyển Facebook vào hàng 1 cột 1", "di chuyển Facebook vào hàng 0 cột 1", "đưa Gmail vào hàng 1 cột 1 trang 999")) {
      assertNull(command, LauncherLayoutIntent.parse(command))
    }
  }
}
