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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeScreenPagesAndPagerTest {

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
    Shadows.shadowOf(scrollableChild).setParent(workspace)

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
    Shadows.shadowOf(innerRecycler).setParent(viewPager2)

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
}
