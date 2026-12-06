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

package com.google.android.accessibility.talkback.taskassistant

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock

/**
 * Holds the most recent system-supplied assist context (screenshot, web URI, and extracted text)
 * captured when the user invokes Meridian as the Android default digital assistant (e.g. via
 * power button long-press, corner swipe, or headset button).
 */
object MeridianAssistContext {
  private const val MAX_AGE_MS = 60_000L
  private const val MAX_TEXT_CHARS = 4_000

  @Volatile private var screenshot: Bitmap? = null
  @Volatile private var webUri: Uri? = null
  @Volatile private var assistText: String? = null
  @Volatile private var assistAtMs: Long = 0L
  @Volatile private var screenshotAtMs: Long = 0L

  @Synchronized
  fun updateAssist(structure: AssistStructure?, content: AssistContent?) {
    assistAtMs = SystemClock.elapsedRealtime()
    webUri = content?.webUri
    assistText = structure?.let(::extractText)?.takeIf { it.isNotBlank() }
  }

  @Synchronized
  fun updateScreenshot(bitmap: Bitmap?) {
    screenshotAtMs = SystemClock.elapsedRealtime()
    val previous = screenshot
    screenshot = bitmap?.let { src ->
      runCatching { src.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
    }
    if (previous != null && previous !== screenshot && !previous.isRecycled) {
      previous.recycle()
    }
  }

  @Synchronized
  fun freshWebUri(): Uri? = if (isFresh(assistAtMs)) webUri else null

  @Synchronized
  fun freshAssistText(): String? = if (isFresh(assistAtMs)) assistText else null

  @Synchronized
  fun freshScreenshot(): Bitmap? {
    val bmp = screenshot
    if (!isFresh(screenshotAtMs) || bmp == null || bmp.isRecycled) return null
    return bmp
  }

  @Synchronized
  fun clear() {
    val previous = screenshot
    screenshot = null
    webUri = null
    assistText = null
    assistAtMs = 0L
    screenshotAtMs = 0L
    if (previous != null && !previous.isRecycled) {
      previous.recycle()
    }
  }

  private fun isFresh(timestamp: Long): Boolean =
    timestamp > 0L && (SystemClock.elapsedRealtime() - timestamp) in 0..MAX_AGE_MS

  private fun extractText(structure: AssistStructure): String {
    val out = StringBuilder()
    val count = structure.windowNodeCount
    for (i in 0 until count) {
      val root = structure.getWindowNodeAt(i).rootViewNode ?: continue
      collectNodeText(root, out)
      if (out.length >= MAX_TEXT_CHARS) break
    }
    return out.toString().trim()
  }

  private fun collectNodeText(node: AssistStructure.ViewNode, out: StringBuilder) {
    if (out.length >= MAX_TEXT_CHARS) return
    val text = node.text?.toString()?.trim().orEmpty()
    val desc = node.contentDescription?.toString()?.trim().orEmpty()
    val piece = text.ifEmpty { desc }
    if (piece.isNotEmpty()) {
      if (out.isNotEmpty()) out.append('\n')
      out.append(piece.take(MAX_TEXT_CHARS - out.length))
    }
    val children = node.childCount
    for (i in 0 until children) {
      if (out.length >= MAX_TEXT_CHARS) break
      collectNodeText(node.getChildAt(i), out)
    }
  }
}
