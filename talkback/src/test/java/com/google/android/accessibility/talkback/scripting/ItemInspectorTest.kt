/*
 * Copyright 2026 Backtalk contributors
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

package com.google.android.accessibility.talkback.scripting

import android.content.ClipboardManager
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ItemInspectorTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  private fun node(build: AccessibilityNodeInfo.() -> Unit): AccessibilityNodeInfo =
    AccessibilityNodeInfo.obtain().apply {
      isVisibleToUser = true
      isEnabled = true
      build()
    }

  @Test
  fun buttonGivesTextsAndItemsInsideUnderHeadings() {
    val button = node {
      contentDescription = "New post"
      isClickable = true
    }
    val icon = node { text = "Plus" }
    shadowOf(button).addChild(icon)

    val text = ItemInspector.plainText(context, ItemInspector.report(context, AccessibilityNodeInfoCompat.wrap(button)))

    assertTrue(text, text.startsWith("Texts\ndescription: New post\n\nItems inside\nlevel 1: text: Plus\n\nScript details\n"))
    assertTrue(text, text.contains("No id, so script rules can't name it"))
    assertFalse(text, text.contains("\ntext: New post"))
  }

  @Test
  fun headingGivesHintAndState() {
    val heading = node {
      text = "New post"
      isHeading = true
      hintText = "Title"
      stateDescription = "Draft"
      viewIdResourceName = "com.example:id/title"
    }

    val text = ItemInspector.plainText(context, ItemInspector.report(context, AccessibilityNodeInfoCompat.wrap(heading)))

    assertTrue(text, text.startsWith("Texts\ntext: New post\nhint: Title\nstate: Draft\n\nScript details\nid: com.example:id/title"))
    assertFalse(text, text.contains("Items inside"))
    assertFalse(text, text.contains("No id"))
  }

  @Test
  fun showOpensWindowWithHeadingsAndCopyCopiesAll() {
    val button = node {
      contentDescription = "New post"
      isClickable = true
    }
    val compat = AccessibilityNodeInfoCompat.wrap(button)

    assertNull(ItemInspector.show(context, compat))
    val intent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
    val activity = Robolectric.buildActivity(ItemDetailsActivity::class.java, intent).setup().get()
    val headings = mutableListOf<String>()
    val lines = mutableListOf<String>()
    fun walk(view: View) {
      if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
      else if (view is TextView && view !is Button) {
        if (ViewCompat.isAccessibilityHeading(view)) headings.add(view.text.toString()) else lines.add(view.text.toString())
      }
    }
    walk(activity.window.decorView)
    assertEquals(listOf("Item details", "Texts", "Script details"), headings.take(3))
    assertTrue(lines.toString(), lines.contains("description: New post"))

    assertEquals("Copied item details", ItemInspector.copy(context, compat))
    val clip = context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
    assertTrue(clip, clip.startsWith("Texts\ndescription: New post"))
    assertEquals("No item has focus", ItemInspector.copy(context, null))
  }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ItemInspectorInnerTreeTest {
  private fun node(className: String, description: String? = null, text: String? = null, clickable: Boolean = false) =
    AccessibilityNodeInfo.obtain().apply {
      this.className = className
      contentDescription = description
      this.text = text
      isClickable = clickable
      isVisibleToUser = true
    }

  private fun row(list: AccessibilityNodeInfo, name: String): AccessibilityNodeInfo {
    val row = node("android.widget.Button", description = "$name, 2 mutual friends", clickable = true)
    val shadow = shadowOf(row)
    shadow.addChild(node("android.widget.TextView", text = name))
    shadow.addChild(node("android.widget.Button", description = "Add Friend", clickable = true))
    shadow.addChild(node("android.widget.Button", description = "Remove $name", clickable = true))
    shadowOf(list).addChild(row)
    return row
  }

  @Test
  fun itemsInside_showEachItemsLevelAndClass() {
    val list = node("androidx.recyclerview.widget.RecyclerView")
    val row = AccessibilityNodeInfoCompat.wrap(row(list, "Allison Broderick"))
    val inside =
      ItemInspector.report(RuntimeEnvironment.getApplication(), row)
        .first { it.title == com.google.android.accessibility.talkback.R.string.item_details_inside }
        .lines
    assertEquals(
      listOf(
        "level 1: TextView; text: Allison Broderick",
        "level 1: Button; clickable; description: Add Friend",
        "level 1: Button; clickable; description: Remove Allison Broderick",
      ),
      inside.map { ItemInspector.lineText(it) },
    )
  }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ItemInspectorExportTest {
  @Test
  fun captureRootTree_includesBoundsStandardAndCustomActionsAndFocusedPath() {
    val root =
      AccessibilityNodeInfo.obtain().apply {
        packageName = "com.example.app"
        className = "android.widget.FrameLayout"
        isVisibleToUser = true
        isEnabled = true
        setBoundsInScreen(android.graphics.Rect(0, 0, 1080, 2400))
      }
    val btn =
      AccessibilityNodeInfo.obtain().apply {
        packageName = "com.example.app"
        className = "androidx.appcompat.widget.AppCompatButton"
        viewIdResourceName = "com.example.app:id/like_btn"
        contentDescription = "Like"
        isVisibleToUser = true
        isEnabled = true
        isClickable = true
        isAccessibilityFocused = true
        setBoundsInScreen(android.graphics.Rect(10, 20, 210, 120))
        addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        addAction(AccessibilityNodeInfo.AccessibilityAction(99999, "React"))
      }
    shadowOf(root).addChild(btn)

    val snapshot = ItemInspector.captureRootTree(AccessibilityNodeInfoCompat.wrap(root))
    assertEquals("0/0", snapshot.focusedPath)
    assertEquals(2, snapshot.totalNodes)
    assertFalse(snapshot.truncated)

    val childJson = snapshot.rootJson.getJSONArray("children").getJSONObject(0)
    assertEquals("AppCompatButton", childJson.getString("class"))
    assertEquals("androidx.appcompat.widget.AppCompatButton", childJson.getString("fullClass"))
    val bounds = childJson.getJSONArray("bounds")
    assertEquals(listOf(10, 20, 210, 120), (0 until 4).map { bounds.getInt(it) })
    val actions = childJson.getJSONArray("actions")
    val actionList = (0 until actions.length()).map { actions.getString(it) }
    assertTrue(actionList.toString(), actionList.contains("CLICK"))
    assertTrue(actionList.toString(), actionList.contains("CUSTOM:React (99999)"))
  }

  @Test
  fun buildAndSaveExport_writesJsonFileWithSchemaV2() {
    val context = RuntimeEnvironment.getApplication()
    val root =
      AccessibilityNodeInfo.obtain().apply {
        packageName = "com.example.app"
        className = "android.widget.LinearLayout"
        text = "Hello"
        isVisibleToUser = true
        isEnabled = true
        setBoundsInScreen(android.graphics.Rect(0, 0, 1080, 2400))
      }
    val result = ItemInspector.buildAndSaveExport(context, AccessibilityNodeInfoCompat.wrap(root))
    assertTrue(result != null)
    assertTrue(result!!.file.isFile)
    assertTrue(result.file.name.endsWith(".json"))
    assertEquals(2, result.json.getInt("schemaVersion"))
    assertEquals(1, result.json.getJSONArray("pages").length())
  }
}
