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

package com.google.android.accessibility.talkback.compositor

import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.focusmanagement.NavigationTarget
import com.google.android.accessibility.talkback.focusmanagement.ColumnWrap
import com.google.android.accessibility.talkback.focusmanagement.TraversalTreeCache
import com.google.android.accessibility.utils.LatencyExperiments
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.Performance.PreparedSpeechWork
import com.google.android.accessibility.utils.WindowCachePolicy

/**
 * The announcements of the nodes that a swipe from the focused node would most likely reach,
 * worked out while the user listens, so that a swipe can speak one without working it out then.
 *
 * They are thrown away when anything in the window changes, even text, and after [MAX_AGE_MS]. An
 * announcement is kept per node and per kind of swipe target it was worked out for, so the
 * announcement of a node as the next plain target does not stand in for it as the next heading, or
 * the other way round. Keeping other still-valid targets after one hit allows optional multi-item
 * lookahead to help a short burst of swipes.
 */
object PreparedFocusSpeech {
  /** How long a prepared announcement is kept, in case a change came without an event. */
  const val MAX_AGE_MS = 5_000L

  /**
   * How long before a swipe an announcement must have been prepared to be used. One prepared just
   * before may predate a change whose event has not arrived yet, so the swipe reads the node again.
   */
  const val MIN_AGE_MS = 100L

  private const val NO_WINDOW_ID = -1
  private const val MAX_PREPARED_ANNOUNCEMENTS = 10
  private const val WINDOW_ACTIVATION_CHANGES =
    AccessibilityEvent.WINDOWS_CHANGE_ACTIVE or AccessibilityEvent.WINDOWS_CHANGE_FOCUSED

  /** Wasted preparation rounds in a row after which a window's preparation pauses. */
  private const val MAX_WASTED_STREAK = 3

  /** Stepped pause durations for a window that keeps wasting preparations (1.5s -> 3s -> 5s). */
  private const val SUPPRESSION_BASE_MS = 1_500L
  private const val SUPPRESSION_MAX_MS = 5_000L

  /** Rolling window and event count that identify a rapidly churning window (e.g., active chat). */
  private const val CHURN_WINDOW_MS = 2_000L
  private const val CHURN_EVENT_THRESHOLD = 10
  private const val SUBTREE_CHURN_EVENT_THRESHOLD = 24
  private const val SUBTREE_CHURN_SUPPRESSION_MS = 2_000L

  /**
   * An announcement of focusing [node], which was read from the app to prepare it, and
   * [containerTitle], the title of the container that working it out left focus in, which giving it
   * must leave focus in too.
   */
  data class Origin(val window: Int, val inList: Boolean, val collection: Int, val title: String)

  class Prepared(
    val node: AccessibilityNodeInfoCompat,
    val feedback: EventFeedback,
    val containerTitle: CharSequence,
    val targetType: Int,
    internal val fingerprint: List<Any?>?,
    val columnWrap: Int = ColumnWrap.NONE,
  ) {
    internal var origin: Origin? = null
    internal var needsCheck = false
    internal var verifyChat = false
    var isCheckedAfterChange = false
      internal set
    private val uniqueId = node.uniqueId
    internal fun validIdentity(other: AccessibilityNodeInfoCompat) =
      !other.isPassword && uniqueId == other.uniqueId

    internal val time = SystemClock.uptimeMillis()
    internal val version = contentVersion

    internal fun isFor(other: AccessibilityNodeInfoCompat): Boolean = node == other

    internal fun isFor(other: AccessibilityNodeInfoCompat, otherTargetType: Int): Boolean =
      node == other && targetType == otherTargetType
  }

  private var contentVersion = 0L
  private var changes = 0L

  @JvmStatic fun changeCount(): Long = changes
  private val prepared = ArrayList<Prepared>(MAX_PREPARED_ANNOUNCEMENTS)
  private var windowId = NO_WINDOW_ID

  /** Preparations thrown away unused in a row, and the window they were made for. */
  private var wastedStreak = 0
  private var wastedWindowId = NO_WINDOW_ID

  /** The window preparation is paused for, when the pause ends, and consecutive suppression count. */
  private var suppressedWindowId = NO_WINDOW_ID
  private var lastSuppressedWindowId = NO_WINDOW_ID
  private var suppressedUntilMs = 0L
  private var suppressionStrikes = 0

  /** Recent content-change timestamps for detecting rapid UI churn in a single window. */
  private var churnWindowId = NO_WINDOW_ID
  private val churnTimestamps = ArrayDeque<Long>(CHURN_EVENT_THRESHOLD)
  private var subtreeChurnWindowId = NO_WINDOW_ID
  private val subtreeChurnTimestamps = ArrayDeque<Long>(SUBTREE_CHURN_EVENT_THRESHOLD)

  /** Keeps [feedback] as the announcement of focusing [node]; see [Prepared]. */
  @JvmStatic
  @JvmOverloads
  fun put(
    node: AccessibilityNodeInfoCompat,
    feedback: EventFeedback,
    containerTitle: CharSequence,
    targetType: Int = NavigationTarget.TARGET_DEFAULT,
  ) = put(node, feedback, containerTitle, targetType, fingerprintOf(node))

  @JvmStatic
  fun putFromPrediction(
    node: AccessibilityNodeInfoCompat,
    feedback: EventFeedback,
    containerTitle: CharSequence,
    targetType: Int,
    columnWrap: Int,
    changesAtRead: Long,
  ) = put(
    node, feedback, containerTitle, targetType, fingerprintOf(node),
    columnWrap, checkBeforeUse = changesAtRead != changes,
  )

  @JvmStatic
  @JvmOverloads
  fun putSnapshot(
    node: AccessibilityNodeInfoCompat, feedback: EventFeedback, containerTitle: CharSequence,
    targetType: Int, columnWrap: Int, changesAtRead: Long, fingerprint: List<Any?>?, origin: Origin,
    verifyChat: Boolean = false,
  ) {
    if (verifyChat && fingerprint == null) return
    if (node.isPassword || (changesAtRead != changes && fingerprint == null)) return
    put(node, feedback, containerTitle, targetType, fingerprint, columnWrap, changesAtRead != changes)
    prepared.last().origin = origin
    prepared.last().verifyChat = verifyChat
  }

  @JvmStatic
  fun onUnpreparedFocus(node: AccessibilityNodeInfoCompat?) {
    if (node == null || node.windowId != windowId || windowId == NO_WINDOW_ID ||
      !LatencyExperiments.Feature.SCOPED_CACHE.enabled()) {
      clear()
      return
    }
    prepared.removeAll { it.isFor(node) || it.fingerprint == null }
    prepared.forEach { it.needsCheck = true }
  }

  @JvmStatic
  fun peekCurrent(node: AccessibilityNodeInfoCompat, targetType: Int, origin: Origin): Prepared? =
    find(node, targetType)?.takeIf {
      !it.verifyChat && !it.needsCheck && (it.origin == null || it.origin == origin)
    }

  @JvmStatic
  @JvmOverloads
  fun takeForNavigation(
    node: AccessibilityNodeInfoCompat, targetType: Int, columnWrap: Int, origin: Origin,
    verifyChat: Boolean = false,
  ): Prepared? {
    val entry = find(node, targetType)
    if (entry != null && entry.verifyChat != verifyChat) return null
    if (entry?.origin != null && entry.origin != origin) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.DIFFERENT_CONTEXT)
      return null
    }
    if (entry != null && entry.columnWrap != columnWrap) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.DIFFERENT_WRAP)
      return null
    }
    return consume(node, entry, columnWrap)
  }

  internal fun put(
    node: AccessibilityNodeInfoCompat,
    feedback: EventFeedback,
    containerTitle: CharSequence,
    targetType: Int,
    fingerprint: List<Any?>?,
    columnWrap: Int = ColumnWrap.NONE,
    checkBeforeUse: Boolean = false,
  ) {
    if (node.isPassword) return
    if (node.windowId != windowId) {
      clear()
      windowId = node.windowId
      if (node.windowId != wastedWindowId) {
        // A different window took over: waste in the old one says nothing about this one.
        wastedWindowId = node.windowId
        wastedStreak = 0
      }
    }
    prepared.removeAll { it.isFor(node, targetType) }
    if (prepared.size >= MAX_PREPARED_ANNOUNCEMENTS) {
      val oldest = prepared.minByOrNull { it.time }
      if (oldest != null) prepared.remove(oldest)
    }
    prepared += Prepared(node, feedback, containerTitle, targetType, fingerprint, columnWrap)
      .also { it.needsCheck = checkBeforeUse }
    Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.PREPARED)
  }

  /** Returns whether an announcement of focusing [node] as a [targetType] target is kept. */
  @JvmStatic
  @JvmOverloads
  fun has(node: AccessibilityNodeInfoCompat, targetType: Int = NavigationTarget.TARGET_DEFAULT): Boolean =
    find(node, targetType)?.let { !it.verifyChat && !it.needsCheck } == true

  /**
   * Returns an old-enough announcement of focusing [node]. Other still-valid targets are retained
   * for subsequent swipes; content-changing events and age limits still invalidate the cache.
   */
  @JvmStatic
  @JvmOverloads
  fun peek(node: AccessibilityNodeInfoCompat, targetType: Int = NavigationTarget.TARGET_DEFAULT): Prepared? =
    checked(node, targetType)

  @JvmStatic
  fun take(node: AccessibilityNodeInfoCompat): Prepared? = takeForType(node, null)

  @JvmStatic
  fun take(node: AccessibilityNodeInfoCompat, targetType: Int): Prepared? = takeForType(node, targetType)

  @JvmStatic
  fun take(node: AccessibilityNodeInfoCompat, targetType: Int, columnWrap: Int): Prepared? =
    takeForType(node, targetType, columnWrap)

  private fun takeForType(
    node: AccessibilityNodeInfoCompat, targetType: Int?, columnWrap: Int? = null,
  ): Prepared? {
    return consume(node, find(node, targetType), columnWrap)
  }

  private fun consume(node: AccessibilityNodeInfoCompat, entry: Prepared?, columnWrap: Int?): Prepared? {
    val found = entry?.let { checkedEntry(node, it) }
    if (found == null || (columnWrap != null && columnWrap != found.columnWrap)) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.MISSING_ENTRY)
      return null
    }
    if (!LatencyExperiments.Feature.FRESH_PREPARED.enabled() &&
        !isOldEnough(found.time, SystemClock.uptimeMillis())) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.TOO_NEW)
      return null
    }
    prepared.remove(found)
    // A preparation was used: the window is earning its preparations again.
    wastedStreak = 0
    if (windowId == suppressedWindowId) {
      suppressedWindowId = NO_WINDOW_ID
    }
    lastSuppressedWindowId = NO_WINDOW_ID
    suppressionStrikes = 0
    return found
  }

  /** Whether an announcement prepared at [preparedTime] may be used at [now]; see [MIN_AGE_MS]. */
  @JvmStatic
  fun isOldEnough(preparedTime: Long, now: Long): Boolean = now - preparedTime >= MIN_AGE_MS

  /** Forgets all announcements. */
  @JvmStatic
  fun clear() {
    contentVersion++
    prepared.clear()
    windowId = NO_WINDOW_ID
  }

  /** Forgets all announcements if [event] can change what a node in their window says. */
  @JvmStatic
  fun onAccessibilityEvent(event: AccessibilityEvent) {
    if (event.eventType and TraversalTreeCache.IGNORED_EVENT_TYPES == 0) {
      changes++
      if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
        event.windowId != NO_WINDOW_ID &&
        !(LatencyExperiments.Feature.SCOPED_CACHE.enabled() &&
          WindowCachePolicy.isNonStructuralContent(event))) {
        val nowMs = SystemClock.uptimeMillis()
        if (LatencyExperiments.Feature.SCOPED_CACHE.enabled() &&
          (event.contentChangeTypes == AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE ||
            event.contentChangeTypes == 0)) {
          recordSubtreeContentChangeChurn(event.windowId, nowMs)
        } else {
          recordContentChangeChurn(event.windowId, nowMs)
        }
      }
    }
    if (prepared.isEmpty()) {
      return
    }
    val activationChange = event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
      event.windowChanges and WINDOW_ACTIVATION_CHANGES != 0
    if (!activationChange && !canChange(event.eventType, event.windowId, windowId)) {
      return
    }
    val previousSize = prepared.size
    val clearWindowsChange = event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
      (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || activationChange)
    if (activationChange || event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
      clearWindowsChange ||
      (!LatencyExperiments.Feature.SCOPED_CACHE.enabled() &&
        event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
        event.contentChangeTypes == 0)) {
      prepared.clear()
    } else if (LatencyExperiments.Feature.SCOPED_CACHE.enabled() &&
      event.windowId == windowId && WindowCachePolicy.isNonStructuralContent(event)) {
      prepared.removeAll { entry ->
        when {
          TraversalTreeCache.holds(entry.node) -> !TraversalTreeCache.holdsCurrent(entry.node)
          entry.fingerprint == null -> true
          else -> {
            entry.needsCheck = true
            false
          }
        }
      }
    } else {
      prepared.removeAll { it.fingerprint == null }
      prepared.forEach { it.needsCheck = true }
    }
    if (prepared.size != previousSize) {
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.INVALIDATED)
      // Q11e: INVALIDATED counts events; INVALIDATED_ENTRIES counts the entries the
      // event actually wiped, so the loss per event is measurable.
      Performance.getInstance().onPreparedSpeechWork(
        PreparedSpeechWork.INVALIDATED_ENTRIES, previousSize - prepared.size)
    }
    if (prepared.isEmpty()) {
      noteWasted()
      clear()
    }
  }

  /**
   * Tracks rapid `TYPE_WINDOW_CONTENT_CHANGED` bursts on a single window. When a window churns
   * heavily (such as an active chat list or typing/live-update feed), pauses background preparation
   * for [SUPPRESSION_MS] (30 s) on that window only so other apps remain unaffected.
   */
  private fun recordContentChangeChurn(eventWindowId: Int, nowMs: Long) {
    if (eventWindowId != churnWindowId) {
      churnWindowId = eventWindowId
      churnTimestamps.clear()
    }
    while (churnTimestamps.isNotEmpty() && nowMs - churnTimestamps.first() > CHURN_WINDOW_MS) {
      churnTimestamps.removeFirst()
    }
    churnTimestamps.addLast(nowMs)
    if (churnTimestamps.size >= CHURN_EVENT_THRESHOLD) {
      churnTimestamps.clear()
      armSuppression(eventWindowId, nowMs)
      wastedWindowId = eventWindowId
      wastedStreak = MAX_WASTED_STREAK
      if (windowId == eventWindowId && prepared.isNotEmpty()) {
        if (LatencyExperiments.Feature.SCOPED_CACHE.enabled()) {
          prepared.removeAll { it.fingerprint == null }
          prepared.forEach { it.needsCheck = true }
        } else {
          clear()
        }
      }
    }
  }

  /**
   * Tracks `CONTENT_CHANGE_TYPE_SUBTREE` bursts separately when scoped caching is active. Subtree
   * updates do not wipe fingerprinted entries, so only sustained high-frequency storms pause
   * preparation briefly without clearing valid fingerprinted entries.
   */
  private fun recordSubtreeContentChangeChurn(eventWindowId: Int, nowMs: Long) {
    if (eventWindowId != subtreeChurnWindowId) {
      subtreeChurnWindowId = eventWindowId
      subtreeChurnTimestamps.clear()
    }
    while (subtreeChurnTimestamps.isNotEmpty() &&
      nowMs - subtreeChurnTimestamps.first() > CHURN_WINDOW_MS) {
      subtreeChurnTimestamps.removeFirst()
    }
    subtreeChurnTimestamps.addLast(nowMs)
    if (subtreeChurnTimestamps.size >= SUBTREE_CHURN_EVENT_THRESHOLD) {
      subtreeChurnTimestamps.clear()
      suppressedWindowId = eventWindowId
      suppressedUntilMs = nowMs + SUBTREE_CHURN_SUPPRESSION_MS
      if (windowId == eventWindowId && prepared.isNotEmpty()) {
        prepared.removeAll { it.fingerprint == null }
        prepared.forEach { it.needsCheck = true }
      }
    }
  }

  /** A set of preparations died unused: count it, and pause a window that keeps doing it. */
  private fun armSuppression(targetWindowId: Int, nowMs: Long) {
    if (lastSuppressedWindowId != targetWindowId) {
      suppressionStrikes = 0
      lastSuppressedWindowId = targetWindowId
    }
    suppressionStrikes++
    val shift = (suppressionStrikes - 1).coerceIn(0, 2)
    val durationMs = minOf(SUPPRESSION_BASE_MS shl shift, SUPPRESSION_MAX_MS)
    suppressedWindowId = targetWindowId
    suppressedUntilMs = nowMs + durationMs
  }

  private fun noteWasted() {
    if (windowId != wastedWindowId) {
      wastedWindowId = windowId
      wastedStreak = 0
      suppressionStrikes = 0
    }
    wastedStreak++
    if (wastedStreak >= MAX_WASTED_STREAK) {
      armSuppression(windowId, SystemClock.uptimeMillis())
    }
  }

  /**
   * Whether preparing announcements around [node] is worth its main-thread cost. It is not, for
   * a while, in a window whose preparations kept dying unused — a churning chat window, say,
   * where a swipe then falls back to composing on the spot, exactly as without preparation.
   * After [MAX_WASTED_STREAK] wastes in a row, preparation pauses for that window until
   * [SUPPRESSION_MS] passes, after which one preparation is let through and a further waste
   * re-arms the pause at once. A window that never changes under the focus never wastes a
   * preparation, so a static list is prepared exactly as before.
   */
  @JvmStatic
  fun shouldPrepare(node: AccessibilityNodeInfoCompat): Boolean {
    if (node.windowId != suppressedWindowId) {
      return true
    }
    if (SystemClock.uptimeMillis() >= suppressedUntilMs) {
      suppressedWindowId = NO_WINDOW_ID
      wastedStreak = 0
      if (churnWindowId == node.windowId) {
        churnTimestamps.clear()
      }
      if (subtreeChurnWindowId == node.windowId) {
        subtreeChurnTimestamps.clear()
      }
      return true
    }
    return false
  }

  /**
   * Whether an event of [type] from the window [eventWindowId] can change what a node in the window
   * [preparedWindowId] says. Unlike the saved reading order, any content change counts, even of
   * text or state alone.
   */
  @JvmStatic
  fun canChange(type: Int, eventWindowId: Int, preparedWindowId: Int): Boolean =
    type and TraversalTreeCache.IGNORED_EVENT_TYPES == 0 &&
      ((!LatencyExperiments.Feature.SCOPED_CACHE.enabled() &&
        (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
          type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)) ||
        eventWindowId == NO_WINDOW_ID ||
        eventWindowId == preparedWindowId)

  /** Forgets all announcements before Backtalk performs [actionId], if it can change the nodes. */
  @JvmStatic
  fun onNodeAction(actionId: Int) {
    if (TraversalTreeCache.changesNodes(actionId)) {
      changes++
      clear()
    }
  }

  private fun checked(node: AccessibilityNodeInfoCompat, targetType: Int?): Prepared? {
    val entry = find(node, targetType) ?: return null
    return checkedEntry(node, entry)
  }

  private fun checkedEntry(node: AccessibilityNodeInfoCompat, entry: Prepared): Prepared? {
    if (!entry.needsCheck && !entry.verifyChat) return entry
    if (runCatching { node.refresh() }.getOrDefault(false) &&
      entry.validIdentity(node) && node.isVisibleToUser &&
      (!entry.verifyChat || EventFilter.canVerifyChatText(node)) &&
      entry.fingerprint != null && entry.fingerprint == fingerprintOf(node)) {
      entry.needsCheck = false
      Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.RECHECK_REUSED)
      entry.isCheckedAfterChange = true
      return entry
    }
    prepared.remove(entry)
    Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.INVALIDATED)
    return null
  }

  private fun fingerprintOf(node: AccessibilityNodeInfoCompat): List<Any?>? =
    runCatching { NodeFingerprint.of(node) }.getOrNull()

  private fun find(node: AccessibilityNodeInfoCompat, targetType: Int?): Prepared? {
    if (prepared.isEmpty()) return null
    val now = SystemClock.uptimeMillis()
    prepared.removeAll {
      now - it.time > MAX_AGE_MS || it.version != contentVersion ||
        (it.isFor(node) && !it.validIdentity(node))
    }
    return prepared.firstOrNull {
      if (targetType == null) it.isFor(node) else it.isFor(node, targetType)
    }
  }
}
