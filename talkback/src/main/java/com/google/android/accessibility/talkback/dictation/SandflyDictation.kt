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

package com.google.android.accessibility.talkback.dictation

import android.content.Context
import com.google.android.accessibility.talkback.appstore.MeridianReaderGate

object SandflyDictation {

  @Volatile internal var instance: AiDictation? = null

  @JvmStatic
  val isAvailable: Boolean
    get() = instance?.readerEnabled() == true

  @JvmStatic
  val isListening: Boolean
    get() = instance?.isListening == true

  @JvmStatic
  fun listen(onText: (String?) -> Unit): Boolean {
    val dictation = instance
    if (dictation == null) {
      onText(null)
      return false
    }
    return dictation.listen(onText)
  }

  @JvmStatic
  val isTextRecording: Boolean
    get() = instance?.isTextRecording == true

  @JvmStatic
  fun stopTextRecording(): Boolean = instance?.stopTextRecording() == true

  fun listenKeyboard(onText: (String?) -> Unit): Boolean {
    val dictation = instance
    if (dictation == null) {
      onText(null)
      return false
    }
    return dictation.listenKeyboard(onText)
  }

  fun listenOfflineTask(onText: (String?) -> Unit) {
    val dictation = instance
    if (dictation == null) onText(null) else dictation.listenOfflineTask(onText)
  }

  fun cancelOfflineTask() {
    instance?.cancelOfflineTask()
  }

  @JvmStatic
  fun cancel() {
    instance?.cancelListening()
  }

  @JvmStatic
  fun stop() {
    instance?.takeIf { it.isListening }?.start(null)
  }

  @JvmStatic
  fun startOnFocusedEditor(): Boolean {
    val dictation = instance ?: return false
    val service = com.google.android.accessibility.talkback.TalkBackService.getInstance()
    val root = service?.rootInActiveWindow?.let(
      androidx.core.view.accessibility.AccessibilityNodeInfoCompat::wrap
    )
    val a11yFocus = root?.findFocus(
      androidx.core.view.accessibility.AccessibilityNodeInfoCompat.FOCUS_ACCESSIBILITY
    )
    val inputFocus = root?.findFocus(
      androidx.core.view.accessibility.AccessibilityNodeInfoCompat.FOCUS_INPUT
    )
    val target = com.google.android.accessibility.talkback.gesture.EditorTargetResolver.find(
      a11yFocus, null, inputFocus, root
    )
    return dictation.start(target)
  }

  @JvmStatic
  fun isSodaAvailable(context: Context): Boolean =
    SodaModels.supported() && SodaModels.get(context).isInstalled()

  @JvmStatic
  fun transcribePcmSoda(context: Context, pcm: ByteArray): String? {
    if (!MeridianReaderGate.isEnabled(context) || !isSodaAvailable(context) || pcm.isEmpty()) return null
    return SodaTranscriber(context).transcribePcm(pcm)?.takeIf { MeridianReaderGate.isEnabled(context) }
  }
}
