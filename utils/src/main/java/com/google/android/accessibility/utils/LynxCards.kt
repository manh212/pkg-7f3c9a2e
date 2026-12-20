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

package com.google.android.accessibility.utils

import android.annotation.SuppressLint
import android.graphics.Rect
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.VisibleForTesting
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.utils.traversal.TraversalBudget

object LynxCards {
  private const val CLASS_PREFIX = "com.lynx.tasm.behavior.ui."

  @VisibleForTesting const val MAX_CHILDREN = 200

  @VisibleForTesting const val MAX_SIBLINGS = 12

  private const val MAX_PARENTS = 8

  @SuppressLint("InlinedApi")
  private const val PREFETCH_SIBLINGS =
    AccessibilityNodeInfo.FLAG_PREFETCH_SIBLINGS or AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE

  private val SEPARATOR: CharSequence = ", "

  private class Cards(
    val texts: Map<AccessibilityNodeInfoCompat, List<AccessibilityNodeInfoCompat>>,
    val cards: Map<AccessibilityNodeInfoCompat, AccessibilityNodeInfoCompat>,
  )

  private val parents =
    object : LinkedHashMap<AccessibilityNodeInfoCompat, Cards>(MAX_PARENTS * 2, 0.75f, true) {
      override fun removeEldestEntry(
        eldest: MutableMap.MutableEntry<AccessibilityNodeInfoCompat, Cards>?
      ): Boolean = size > MAX_PARENTS
    }

  @JvmStatic
  fun label(node: AccessibilityNodeInfoCompat): CharSequence? {
    if (!isCard(node) || AccessibilityNodeInfoUtils.focusesTextInsideItems()) return null
    val texts = cardsUnder(node.parent)?.texts?.get(node) ?: return null
    val label = SpannableStringBuilder()
    for (text in texts) {
      val said = text.contentDescription?.takeIf { TextUtils.getTrimmedLength(it) > 0 } ?: text.text
      if (said.isNullOrEmpty() || TextUtils.getTrimmedLength(said) == 0) continue
      if (label.isNotEmpty()) label.append(SEPARATOR)
      label.append(said)
    }
    return label.takeIf { it.isNotEmpty() }
  }

  @JvmStatic
  fun cardOf(node: AccessibilityNodeInfoCompat): AccessibilityNodeInfoCompat? {
    if (!isText(node) || AccessibilityNodeInfoUtils.focusesTextInsideItems()) return null
    return cardsUnder(node.parent)?.cards?.get(node)
  }

  private var revision = 0L

  @JvmStatic
  fun clear() {
    synchronized(parents) {
      revision++
      parents.clear()
    }
  }

  @VisibleForTesting
  @JvmStatic
  fun isCard(node: AccessibilityNodeInfoCompat): Boolean =
    isLynx(node) &&
      node.childCount == 0 &&
      AccessibilityNodeInfoUtils.isClickable(node) &&
      TextUtils.isEmpty(node.text) &&
      TextUtils.isEmpty(node.contentDescription) &&
      TextUtils.isEmpty(node.stateDescription)

  private fun isText(node: AccessibilityNodeInfoCompat): Boolean =
    isLynx(node) &&
      node.childCount == 0 &&
      !AccessibilityNodeInfoUtils.takesFocusWhenVisible(node) &&
      (hasWords(node.text) || hasWords(node.contentDescription))

  private fun hasWords(text: CharSequence?): Boolean =
    text != null && TextUtils.getTrimmedLength(text) > 0

  private fun isLynx(node: AccessibilityNodeInfoCompat): Boolean =
    node.className?.startsWith(CLASS_PREFIX) == true

  private fun cardsUnder(parent: AccessibilityNodeInfoCompat?): Cards? {
    if (parent == null) return null
    val revisionAtRead = synchronized(parents) {
      parents[parent]?.let { return it }
      revision
    }
    val cards = read(parent)
    synchronized(parents) {
      if (revisionAtRead != revision) return null
      parents[parent] = cards
    }
    return cards
  }

  private fun read(parent: AccessibilityNodeInfoCompat): Cards {
    val texts = HashMap<AccessibilityNodeInfoCompat, MutableList<AccessibilityNodeInfoCompat>>()
    val cards = HashMap<AccessibilityNodeInfoCompat, AccessibilityNodeInfoCompat>()
    val count = minOf(parent.childCount, MAX_CHILDREN)
    if (count > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      parent.unwrap().getChild(0, PREFETCH_SIBLINGS)
    }
    var card: AccessibilityNodeInfoCompat? = null
    val cardBounds = Rect()
    val bounds = Rect()
    var checked = 0
    for (i in 0 until count) {
      TraversalBudget.check()
      val child = parent.getChild(i) ?: continue
      if (isCard(child)) {
        card = child.takeIf { AccessibilityNodeInfoUtils.isVisible(it) }
        child.getBoundsInScreen(cardBounds)
        checked = 0
        continue
      }
      val current = card ?: continue
      if (++checked > MAX_SIBLINGS) {
        card = null
        continue
      }
      if (!isText(child) || !AccessibilityNodeInfoUtils.isVisible(child)) continue
      child.getBoundsInScreen(bounds)
      if (bounds.isEmpty || !cardBounds.contains(bounds)) continue
      texts.getOrPut(current) { ArrayList() }.add(child)
      cards[child] = current
    }
    return Cards(texts, cards)
  }
}
