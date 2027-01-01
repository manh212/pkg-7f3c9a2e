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

package com.google.android.accessibility.talkback.focusmanagement

import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.ScrollableNodeInfo
import com.google.android.accessibility.utils.traversal.TraversalStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import com.google.android.accessibility.test.FlaggedNodeShadow
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [FlaggedNodeShadow::class])
class HomeScreenPagesAndPagerTest {

  @Test
  fun switchingPagesOnlyGatesAutomaticNavigationOnRealPages() {
    val page = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.viewpager.widget.ViewPager"
      isScrollable = true
      isVisibleToUser = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }
    val feed = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.recyclerview.widget.RecyclerView"
      packageName = "com.facebook.katana"
      viewIdResourceName = "com.facebook.katana:id/viewpager_feed"
      isVisibleToUser = true
      isScrollable = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_DOWN)
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_UP)
    }
    Shadows.shadowOf(page).addChild(feed)
    val pager = AccessibilityNodeInfoCompat.wrap(page)
    val list = AccessibilityNodeInfoCompat.wrap(feed)
    val saved = AccessibilityNodeInfoUtils.isAutoSwitchPageEnabled()
    try {
      for (enabled in listOf(false, true, false)) {
        FocusProcessorForLogicalNavigation.setAutoSwitchPage(enabled)
        assertEquals(!enabled, FocusProcessorForLogicalNavigation.blocksAutomaticPageTurn(null, pager))
        assertFalse(FocusProcessorForLogicalNavigation.blocksAutomaticPageTurn(null, list))
        for (direction in listOf(TraversalStrategy.SEARCH_FOCUS_FORWARD, TraversalStrategy.SEARCH_FOCUS_BACKWARD)) {
          assertEquals(enabled, ScrollableNodeInfo.findScrollableNodeForDirection(direction, pager, true, false) != null)
          assertEquals(list, ScrollableNodeInfo.findScrollableNodeForDirection(direction, list, true, false)?.node)
        }
        assertTrue(AccessibilityNodeInfoUtils.supportsAction(pager, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
        assertTrue(AccessibilityNodeInfoUtils.supportsAction(pager, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))
      }
    } finally {
      FocusProcessorForLogicalNavigation.setAutoSwitchPage(saved)
    }
  }

  @Test
  fun workspaceClassDetectionCoversOemLaunchers() {
    assertTrue(HomeScreenPages.isWorkspaceClass("com.android.launcher3.Workspace"))
    assertTrue(HomeScreenPages.isWorkspaceClass("com.miui.home.launcher.MiuiWorkspace"))
    assertTrue(HomeScreenPages.isWorkspaceClass("com.oem.launcher.PagedView"))
    assertTrue(HomeScreenPages.isWorkspaceClass("com.miui.home.launcher.ScreenView"))
    assertFalse(HomeScreenPages.isWorkspaceClass("androidx.recyclerview.widget.RecyclerView"))
  }

  @Test
  fun workspaceViewIdDetectionCoversMiuiHomeAncestor() {
    val workspace = AccessibilityNodeInfo.obtain().apply {
      packageName = "com.miui.home"
      className = "android.view.View"
      viewIdResourceName = "com.miui.home:id/workspace"
    }
    val scrollableChild = AccessibilityNodeInfo.obtain().apply {
      packageName = "com.miui.home"
      className = "android.view.View"
      viewIdResourceName = ""
      isScrollable = true
    }
    Shadows.shadowOf(workspace).addChild(scrollableChild)

    assertTrue(HomeScreenPages.hasWorkspaceViewId(AccessibilityNodeInfoCompat.wrap(scrollableChild)))

    val regularNode = AccessibilityNodeInfo.obtain().apply {
      packageName = "com.miui.home"
      className = "androidx.recyclerview.widget.RecyclerView"
      viewIdResourceName = "com.miui.home:id/all_apps_list"
    }
    assertFalse(HomeScreenPages.hasWorkspaceViewId(AccessibilityNodeInfoCompat.wrap(regularNode)))
  }

  @Test
  fun isPagerCoversViewPager2RecyclerChildAndComposePageActions() {
    val viewPager2 = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.viewpager2.widget.ViewPager2"
    }
    val innerRecycler = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.recyclerview.widget.RecyclerView"
      isScrollable = true
    }
    Shadows.shadowOf(viewPager2).addChild(innerRecycler)

    assertTrue(FocusProcessorForLogicalNavigation.isPager(AccessibilityNodeInfoCompat.wrap(innerRecycler)))

    val composePager = AccessibilityNodeInfo.obtain().apply {
      className = "android.view.View"
      isScrollable = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_RIGHT)
    }
    assertTrue(FocusProcessorForLogicalNavigation.isPager(AccessibilityNodeInfoCompat.wrap(composePager)))

    val regularList = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.recyclerview.widget.RecyclerView"
      isScrollable = true
    }
    assertFalse(FocusProcessorForLogicalNavigation.isPager(AccessibilityNodeInfoCompat.wrap(regularList)))
  }

  @Test
  fun findScrollableForWrapAroundSkipsPagerAncestorsAndKeepsVerticalList() {
    val viewPager = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.viewpager.widget.ViewPager"
      isVisibleToUser = true
      isScrollable = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }
    val headerCartButton = AccessibilityNodeInfo.obtain().apply {
      className = "android.widget.FrameLayout"
      viewIdResourceName = "com.shopee.vn:id/buttonCart"
      isVisibleToUser = true
    }
    Shadows.shadowOf(viewPager).addChild(headerCartButton)

    assertNull(
      FocusProcessorForLogicalNavigation.findScrollableForWrapAround(
        AccessibilityNodeInfoCompat.wrap(headerCartButton),
        AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD,
      )
    )

    val verticalList = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.recyclerview.widget.RecyclerView"
      isVisibleToUser = true
      isScrollable = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }
    val listItem = AccessibilityNodeInfo.obtain().apply {
      className = "android.widget.TextView"
      isVisibleToUser = true
    }
    val pageContainer = AccessibilityNodeInfo.obtain().apply {
      className = "android.widget.FrameLayout"
      isVisibleToUser = true
    }
    Shadows.shadowOf(viewPager).addChild(pageContainer)
    Shadows.shadowOf(pageContainer).addChild(verticalList)
    Shadows.shadowOf(verticalList).addChild(listItem)

    val found = FocusProcessorForLogicalNavigation.findScrollableForWrapAround(
      AccessibilityNodeInfoCompat.wrap(listItem),
      AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD,
    )
    assertEquals(AccessibilityNodeInfoCompat.wrap(verticalList), found)

    val viewPager2 = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.viewpager2.widget.ViewPager2"
      isVisibleToUser = true
    }
    val pager2Recycler = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.recyclerview.widget.RecyclerView"
      isVisibleToUser = true
      isScrollable = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }
    val pageItem = AccessibilityNodeInfo.obtain().apply {
      className = "android.widget.TextView"
      isVisibleToUser = true
    }
    Shadows.shadowOf(viewPager2).addChild(pager2Recycler)
    Shadows.shadowOf(pager2Recycler).addChild(pageItem)

    assertNull(
      FocusProcessorForLogicalNavigation.findScrollableForWrapAround(
        AccessibilityNodeInfoCompat.wrap(pageItem),
        AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD,
      )
    )
  }

  @Test
  fun findScrollableForWrapAroundSkipsHorizontalSidewaysContainer() {
    val horizontalScroll = AccessibilityNodeInfo.obtain().apply {
      className = "android.widget.HorizontalScrollView"
      isVisibleToUser = true
      isScrollable = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT)
    }
    val item = AccessibilityNodeInfo.obtain().apply {
      className = "android.widget.TextView"
      isVisibleToUser = true
    }
    Shadows.shadowOf(horizontalScroll).addChild(item)

    assertNull(
      FocusProcessorForLogicalNavigation.findScrollableForWrapAround(
        AccessibilityNodeInfoCompat.wrap(item),
        AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD,
      )
    )
  }

  @Test
  fun isPagerDoesNotMisclassifyFacebookFeedOrHorizontalLists() {
    // Classic ViewPager hosting a vertical feed RecyclerView directly (e.g., Facebook Home tab).
    val viewPager = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.viewpager.widget.ViewPager"
      isScrollable = true
    }
    val facebookFeed = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.recyclerview.widget.RecyclerView"
      viewIdResourceName = "android:id/list"
      isScrollable = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_DOWN)
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_UP)
    }
    Shadows.shadowOf(viewPager).addChild(facebookFeed)

    assertTrue(FocusProcessorForLogicalNavigation.isPager(AccessibilityNodeInfoCompat.wrap(viewPager)))
    assertFalse(FocusProcessorForLogicalNavigation.isPager(AccessibilityNodeInfoCompat.wrap(facebookFeed)))

    // Horizontal RecyclerView (e.g., Facebook Stories or horizontal carousel) with page actions.
    val horizontalCarousel = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.recyclerview.widget.RecyclerView"
      isScrollable = true
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT)
      addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_RIGHT)
    }
    assertFalse(
      FocusProcessorForLogicalNavigation.isPager(AccessibilityNodeInfoCompat.wrap(horizontalCarousel))
    )

    // ViewPager2 with a content list that has an explicit resource id is not the pager itself.
    val viewPager2 = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.viewpager2.widget.ViewPager2"
    }
    val contentList = AccessibilityNodeInfo.obtain().apply {
      className = "androidx.recyclerview.widget.RecyclerView"
      viewIdResourceName = "android:id/list"
      isScrollable = true
    }
    Shadows.shadowOf(viewPager2).addChild(contentList)
    assertFalse(FocusProcessorForLogicalNavigation.isPager(AccessibilityNodeInfoCompat.wrap(contentList)))
  }
}
