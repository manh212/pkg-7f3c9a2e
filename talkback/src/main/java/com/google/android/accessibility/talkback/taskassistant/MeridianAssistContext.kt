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
  private val main = android.os.Handler(android.os.Looper.getMainLooper())
  private var generation = 0L
  private var screenshot: Bitmap? = null
  private var webUri: Uri? = null
  private var assistText: String? = null
  private var sourcePackage = ""
  private var privateContent = false
  private var assistAtMs = -1L
  private var screenshotAtMs = -1L

  @Synchronized fun begin(): Long {
    clear()
    return generation
  }

  @Synchronized fun token(): Long = generation

  @Synchronized fun updateAssist(structure: AssistStructure?, content: AssistContent?, token: Long = generation) {
    if (token != generation) return
    assistAtMs = SystemClock.elapsedRealtime()
    sourcePackage = structure?.activityComponent?.packageName.orEmpty()
    webUri = content?.webUri?.takeIf { it.scheme in setOf("http", "https") }
    privateContent = false
    assistText = structure?.let(::extractText)?.takeIf { it.isNotBlank() }
    expire(token)
  }

  @Synchronized fun updateScreenshot(bitmap: Bitmap?, token: Long = generation) {
    if (token != generation) return
    screenshot?.takeUnless { it.isRecycled }?.recycle()
    screenshot = bitmap?.let { src ->
      runCatching {
        val scale = minOf(1.0, 1024.0 / maxOf(src.width, src.height))
        val scaled = Bitmap.createScaledBitmap(src, maxOf(1, (src.width * scale).toInt()), maxOf(1, (src.height * scale).toInt()), true)
        val copy = scaled.copy(Bitmap.Config.ARGB_8888, false)
        if (scaled !== src) scaled.recycle()
        copy
      }.getOrNull()
    }
    screenshotAtMs = SystemClock.elapsedRealtime()
    expire(token)
  }

  @Synchronized fun freshWebUri(packageName: String? = null): Uri? =
    if (isFresh(assistAtMs) && (packageName == null || packageName == sourcePackage)) webUri else null

  @Synchronized fun freshAssistText(packageName: String? = null): String? =
    if (isFresh(assistAtMs) && (packageName == null || packageName == sourcePackage)) assistText else null

  @Synchronized fun freshScreenshot(packageName: String? = null): Bitmap? =
    screenshot?.takeIf { !privateContent && (packageName == null || packageName == sourcePackage) && isFresh(screenshotAtMs) && !it.isRecycled }?.copy(Bitmap.Config.ARGB_8888, false)

  @Synchronized fun clear() {
    generation++
    main.removeCallbacksAndMessages(null)
    screenshot?.takeUnless { it.isRecycled }?.recycle()
    screenshot = null
    webUri = null
    assistText = null
    sourcePackage = ""
    privateContent = false
    assistAtMs = -1L
    screenshotAtMs = -1L
  }

  private fun expire(token: Long) {
    main.postDelayed({ synchronized(this) { if (token == generation) clear() } }, MAX_AGE_MS)
  }

  private fun isFresh(timestamp: Long): Boolean =
    timestamp >= 0L && (SystemClock.elapsedRealtime() - timestamp) in 0 until MAX_AGE_MS

  private fun extractText(structure: AssistStructure): String {
    val out = StringBuilder()
    var remaining = 1800
    fun collect(node: AssistStructure.ViewNode, depth: Int) {
      if (--remaining < 0 || depth > 40 || out.length >= MAX_TEXT_CHARS) { privateContent = true; return }
      if (privateInput(node.inputType) || TaskProtocol.isCredentialRequest(
          node.hint.orEmpty() + " " + node.idEntry.orEmpty().replace('_', ' '))) {
        privateContent = true; return
      }
      val piece = node.text?.toString()?.trim().orEmpty().ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
      if (piece.isNotEmpty()) {
        if (out.isNotEmpty() && out.length < MAX_TEXT_CHARS) out.append('\n')
        out.append(piece.take(MAX_TEXT_CHARS - out.length))
      }
      for (i in 0 until node.childCount) {
        if (remaining <= 0 || out.length >= MAX_TEXT_CHARS) { privateContent = true; break }
        collect(node.getChildAt(i), depth + 1)
      }
    }
    for (i in 0 until minOf(structure.windowNodeCount, 20)) {
      structure.getWindowNodeAt(i).rootViewNode?.let { collect(it, 0) }
      if (remaining <= 0 || out.length >= MAX_TEXT_CHARS) { privateContent = true; break }
    }
    return out.toString().trim()
  }

  internal fun privateInput(inputType: Int): Boolean {
    val kind = inputType and android.text.InputType.TYPE_MASK_CLASS
    val variation = inputType and android.text.InputType.TYPE_MASK_VARIATION
    return kind == android.text.InputType.TYPE_CLASS_TEXT && variation in setOf(
      android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
      android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
      android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) ||
      kind == android.text.InputType.TYPE_CLASS_NUMBER && variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
  }
}
