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

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.SystemClock
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.Filter
import com.google.android.accessibility.utils.Role
import java.util.Locale

/**
 * Finds the pages of the home screen, such as "Home screen 1 of 2" in the Pixel Launcher, which
 * hold the app icons or lie behind them, and the view behind the lock screen. Touch exploration
 * leaves them out, so touching between icons says nothing; swiping still reaches them.
 */
object HomeScreenPages {
  private const val HOME_CHECK_INTERVAL_MS = 60_000L
  private const val SYSTEM_UI_PACKAGE = "com.android.systemui"

  private var homePackage: String? = null
  private var homeCheckedAt = 0L

  /**
   * Whether [node] can't be clicked and either belongs to the home app and holds items that can
   * take focus themselves or covers a third of its window or more, or is a view with no children
   * covering a third of the lock screen. The Pixel Launcher puts a view the size of the screen,
   * with no children, behind the icons, and Android's lock screen puts one called "Lock screen"
   * behind the clock and notifications. Cards in the launcher's recent apps can be clicked.
   */
  @JvmStatic
  fun isPage(context: Context, node: AccessibilityNodeInfoCompat): Boolean {
    val packageName = node.packageName?.toString() ?: return false
    if (AccessibilityNodeInfoUtils.isClickable(node)) {
      return false
    }
    if (packageName == SYSTEM_UI_PACKAGE) {
      return node.childCount == 0 &&
        coversWindow(node) &&
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    }
    if (packageName != homePackage(context)) {
      return false
    }
    return coversWindow(node) ||
      AccessibilityNodeInfoUtils.hasMatchingDescendant(
        node,
        Filter.node { it.isVisibleToUser && AccessibilityNodeInfoUtils.isAccessibilityFocusable(it) },
      )
  }

  private fun coversWindow(node: AccessibilityNodeInfoCompat): Boolean {
    val window = node.window ?: return false
    val windowBounds = Rect()
    window.getBoundsInScreen(windowBounds)
    val bounds = Rect()
    node.getBoundsInScreen(bounds)
    val windowArea = windowBounds.width().toLong() * windowBounds.height()
    return windowArea > 0 && bounds.width().toLong() * bounds.height() * 3 >= windowArea
  }

  /** Whether [packageName] is the home app's. */
  @JvmStatic
  fun isHomePackage(context: Context, packageName: CharSequence?): Boolean =
    packageName != null && packageName.toString() == homePackage(context)

  private const val MAX_WORKSPACE_ANCESTOR_DEPTH = 4

  @JvmStatic
  fun isWorkspace(context: Context, node: AccessibilityNodeInfoCompat): Boolean {
    if (!isHomePackage(context, node.packageName)) {
      return false
    }
    if (isWorkspaceClass(node.className) || hasWorkspaceViewId(node)) {
      return true
    }
    return node.isScrollable && coversWindow(node) && !isVerticalListContainer(node)
  }

  internal fun isWorkspaceClass(className: CharSequence?): Boolean {
    val simpleName = className?.toString()?.substringAfterLast('.') ?: return false
    return simpleName == "Workspace" ||
      simpleName.endsWith("Workspace") ||
      simpleName == "PagedView" ||
      simpleName.endsWith("PagedView") ||
      simpleName == "ScreenView" ||
      simpleName.endsWith("ScreenView")
  }

  internal fun hasWorkspaceViewId(node: AccessibilityNodeInfoCompat): Boolean {
    var current: AccessibilityNodeInfoCompat? = node
    var depth = 0
    while (current != null && depth <= MAX_WORKSPACE_ANCESTOR_DEPTH) {
      val viewId = current.viewIdResourceName?.lowercase(Locale.ROOT)
      if (
        viewId != null &&
          (viewId.contains("workspace") ||
            viewId.contains("paged_view") ||
            viewId.contains("screen_view"))
      ) {
        return true
      }
      current = current.parent
      depth++
    }
    return false
  }

  private fun isVerticalListContainer(node: AccessibilityNodeInfoCompat): Boolean {
    val role = Role.getRole(node)
    if (
      role == Role.ROLE_LIST ||
        role == Role.ROLE_GRID ||
        role == Role.ROLE_SCROLL_VIEW ||
        role == Role.ROLE_WEB_VIEW
    ) {
      return true
    }
    val className = node.className?.toString() ?: return false
    return className.contains("RecyclerView") ||
      className.contains("ListView") ||
      className.contains("GridView") ||
      className.contains("ScrollView")
  }

  private fun homePackage(context: Context): String? {
    val now = SystemClock.uptimeMillis()
    if (homeCheckedAt == 0L || now - homeCheckedAt > HOME_CHECK_INTERVAL_MS) {
      homeCheckedAt = now
      homePackage =
        context.packageManager
          .resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY,
          )
          ?.activityInfo
          ?.packageName
    }
    return homePackage
  }
}
