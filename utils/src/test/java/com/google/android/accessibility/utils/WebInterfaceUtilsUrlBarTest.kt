package com.google.android.accessibility.utils

import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebInterfaceUtilsUrlBarTest {
  private fun findBar(packageName: String, resourceId: String): AccessibilityNodeInfoCompat? {
    val context = RuntimeEnvironment.getApplication()
    val root = AccessibilityNodeInfo.obtain(View(context)).apply {
      this.packageName = packageName
      className = "android.widget.FrameLayout"
      isVisibleToUser = true
      setBoundsInScreen(Rect(0, 0, 1080, 2340))
    }
    val bar = AccessibilityNodeInfo.obtain(View(context)).apply {
      this.packageName = packageName
      viewIdResourceName = resourceId
      className = "android.widget.EditText"
      isVisibleToUser = true
      setBoundsInScreen(Rect(0, 0, 1080, 150))
    }
    shadowOf(root).addChild(bar)
    return WebInterfaceUtils.findUrlBar(AccessibilityNodeInfoCompat.wrap(root))
  }

  @Test
  fun findsUrlBarsForAdditionalBrowsers() {
    val cases = listOf(
      "com.coccoc.trinhduyet" to "com.coccoc.trinhduyet:id/url_bar",
      "com.brave.browser" to "com.brave.browser:id/url_bar",
      "com.chrome.canary" to "com.chrome.canary:id/url_bar",
      "com.vivaldi.browser" to "com.vivaldi.browser:id/url_bar",
      "com.duckduckgo.mobile.android" to "com.duckduckgo.mobile.android:id/omnibarTextInput",
      "org.mozilla.fenix" to "org.mozilla.fenix:id/mozac_browser_toolbar_url_view",
      "org.mozilla.fenix" to "org.mozilla.fenix:id/mozac_browser_toolbar_edit_url_view",
      "org.mozilla.focus" to "org.mozilla.focus:id/mozac_browser_toolbar_url_view",
      "org.mozilla.focus" to "org.mozilla.focus:id/mozac_browser_toolbar_edit_url_view",
      "com.kiwibrowser.browser" to "com.kiwibrowser.browser:id/url_bar",
    )
    for ((pkg, id) in cases) {
      val result = findBar(pkg, id)
      assertNotNull("Expected URL bar for $pkg ($id)", result)
      assertEquals(id, result?.viewIdResourceName)
    }
  }

  @Test
  fun returnsNullForUnlistedResourceId() {
    assertNull(findBar("com.brave.browser", "com.brave.browser:id/other_view"))
  }
}
