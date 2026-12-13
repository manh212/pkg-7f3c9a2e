package com.google.android.accessibility.utils.output

import com.google.android.accessibility.utils.Performance.PreparedSpeechWork
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationPcmCacheTest {
  @Test
  fun speechPreemptsOnlyStalledOfflinePreparation() {
    assertTrue(NavigationPcmCache.yieldSpeculation(false, false, 1000L, 1048L))
    assertFalse(NavigationPcmCache.yieldSpeculation(false, false, 1000L, 1047L))
    assertFalse(NavigationPcmCache.yieldSpeculation(true, false, 1000L, 1320L))
    assertFalse(NavigationPcmCache.yieldSpeculation(false, true, 1000L, 1320L))
    assertFalse(NavigationPcmCache.yieldSpeculation(false, false, 0L, 1320L))
  }

  @Test
  fun emptyTextUsesBaseTimeout() {
    assertEquals(2_000L, NavigationPcmCache.synthesisTimeoutMs(0))
  }

  @Test
  fun shortTextScalesLinearlyFromBase() {
    assertEquals(2_200L, NavigationPcmCache.synthesisTimeoutMs(100))
  }

  @Test
  fun mediumTextScalesLinearlyBelowCap() {
    assertEquals(2_800L, NavigationPcmCache.synthesisTimeoutMs(400))
  }

  @Test
  fun timeoutReachesCapAtOneThousandChars() {
    assertEquals(4_000L, NavigationPcmCache.synthesisTimeoutMs(1000))
  }

  @Test
  fun justBelowCapIsNotRoundedUp() {
    assertEquals(3_998L, NavigationPcmCache.synthesisTimeoutMs(999))
  }

  @Test
  fun longTextIsCappedAtFourSeconds() {
    assertEquals(4_000L, NavigationPcmCache.synthesisTimeoutMs(1200))
    assertEquals(4_000L, NavigationPcmCache.synthesisTimeoutMs(5000))
  }

  @Test
  fun negativeLengthFallsBackToBaseTimeout() {
    assertEquals(2_000L, NavigationPcmCache.synthesisTimeoutMs(-5))
  }

  /**
   * Q11: pins the exact PreparedSpeechWork names the EventFilter / AsyncTraversalOrder /
   * TraversalTreeCache hooks count (see notes/q11-hooks.md). Only the enum class is
   * touched here — never Performance itself — so this stays plain JUnit with no Android
   * framework. Renaming any of these breaks the coordinator's call sites.
   */
  @Test
  fun q11CounterNamesExist() {
    val names = listOf(
      "STALE_NODE_NOT_HELD",
      "STALE_NODE_GRACED",
      "STALE_NODE_REFRESH_FAILED",
      "NO_TARGET_WEB_PIVOT",
      "NO_TARGET_UNPREDICTABLE",
      "NO_TARGET_SEARCH_EMPTY",
      "NO_TARGET_TARGET_REJECTED",
      "PREPARE_DROP_DEDUP",
      "PREPARE_DROP_STALE_GENERATION",
      "PREPARE_DROP_EPOCH",
      "PREPARE_DROP_TEXT_TOO_LONG",
      "PREPARE_DROP_PCM_GATE",
      "INVALIDATED_ENTRIES",
      "TOUCH_DEFERRED_DIED",
      "IDLE_DEFERRED_DIED",
      "ORDER_BUILD_READY",
      "ORDER_BUILD_STALE",
      "ORDER_BUILD_CANCELLED",
      "ORDER_BUILD_FAILED",
      "NULL_PREDICTION_CACHED",
      "FRAGMENTS_PREPARED",
      "ITEMS_PREPARED",
      "FRAGMENTS_SPOKEN",
      "ITEMS_SPOKEN",
    )
    assertEquals(24, names.size)
    for (name in names) {
      // valueOf throws IllegalArgumentException if the name does not exist.
      assertEquals(name, PreparedSpeechWork.valueOf(name).name)
    }
  }

  /**
   * Q11: the twelve pre-existing values keep their names and their ordinals — the new
   * values are appended only, so dumps from older builds keep their meaning.
   */
  @Test
  fun existingCounterValuesKeepTheirOrder() {
    val existing = listOf(
      "WAITING_FOR_TOUCH",
      "WAITING_FOR_IDLE",
      "MISSING_ORDER",
      "SUPPRESSED_WINDOW",
      "NO_TARGET",
      "STALE_NODE",
      "INELIGIBLE_NODE",
      "EMPTY_SPEECH",
      "PREPARED",
      "INVALIDATED",
      "MISSING_ENTRY",
      "TOO_NEW",
    )
    existing.forEachIndexed { index, name ->
      assertEquals(name, PreparedSpeechWork.valueOf(name).name)
      assertEquals(index, PreparedSpeechWork.valueOf(name).ordinal)
    }
    for (name in listOf("STALE_NODE_NOT_HELD", "FRAGMENTS_SPOKEN", "ITEMS_SPOKEN")) {
      assertTrue(PreparedSpeechWork.valueOf(name).ordinal >= existing.size)
    }
  }

  @Test
  fun interruptedPreparationOnlyRetriesCurrentOfflineWorkOnceWithinOriginalDeadline() {
    assertTrue(NavigationPcmCache.canRetryInterrupted(false, false, 3, 3, 7, 7, 400))
    assertFalse(NavigationPcmCache.canRetryInterrupted(true, false, 3, 3, 7, 7, 400))
    assertFalse(NavigationPcmCache.canRetryInterrupted(false, true, 3, 3, 7, 7, 400))
    assertFalse(NavigationPcmCache.canRetryInterrupted(false, false, 2, 3, 7, 7, 400))
    assertFalse(NavigationPcmCache.canRetryInterrupted(false, false, 3, 3, 6, 7, 400))
    assertFalse(NavigationPcmCache.canRetryInterrupted(false, false, 3, 3, 7, 7, 1201))
  }

  @Test
  fun repeatedEngineTimeoutsAreRateLimited() {
    assertEquals(5_000L, NavigationPcmCache.timeoutBackoffMs(0))
    assertEquals(10_000L, NavigationPcmCache.timeoutBackoffMs(1))
    assertEquals(40_000L, NavigationPcmCache.timeoutBackoffMs(3))
    assertEquals(60_000L, NavigationPcmCache.timeoutBackoffMs(Int.MAX_VALUE))
  }

  @Test
  fun foregroundProgressDelaysSpeculationButMissingCallbacksCannotBlockItForever() {
    assertEquals(250L, NavigationPcmCache.foregroundDelay(1000, 1000, -1))
    assertEquals(25L, NavigationPcmCache.foregroundDelay(1015, 1000, 1015))
    assertEquals(14L, NavigationPcmCache.foregroundDelay(1060, 1000, 1058))
    assertEquals(0L, NavigationPcmCache.foregroundDelay(1250, 1000, 1249))
  }

  @Test
  fun offlineFirstAudioBudgetIncludesQueueWaitAndRetry() {
    assertEquals(2200L, NavigationPcmCache.synthesisDeadline(1000, 1300, 100, false, false, false, 0))
    assertEquals(2200L, NavigationPcmCache.synthesisDeadline(1000, 1800, 100, false, false, false, 0))
    assertEquals(3500L, NavigationPcmCache.synthesisDeadline(1000, 1300, 100, true, false, false, 0))
  }

  @Test
  fun progressAfterFlushKeepsGraceBoundedAndPartialSpeechKeepsItsBudget() {
    assertEquals(1720L, NavigationPcmCache.synthesisDeadline(1000, 1300, 100, false, true, true, 1600))
    assertEquals(3600L, NavigationPcmCache.synthesisDeadline(1000, 1300, 100, false, true, false, 1600))
    assertEquals(7300L, NavigationPcmCache.synthesisDeadline(1000, 1300, 100, false, true, false, 7200))
  }
}
