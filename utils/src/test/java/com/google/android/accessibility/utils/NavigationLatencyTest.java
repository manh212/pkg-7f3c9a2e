package com.google.android.accessibility.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import com.google.android.accessibility.utils.Performance.EventId;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import org.junit.After;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class NavigationLatencyTest {
  private final AtomicLong now = new AtomicLong(1000);
  private final NavigationLatency latency = new NavigationLatency(now::get);
  private final EventId gesture = new EventId(1000, Performance.EVENT_TYPE_GESTURE,
      AccessibilityService.GESTURE_SWIPE_RIGHT);

  private String report() {
    StringBuilder out = new StringBuilder();
    latency.display((format, args) -> out.append(String.format(format, args)).append('\n'));
    return out.toString();
  }

  @Test
  public void separatesBufferEstimateFromTimestampOnset() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.navigationApp(gesture, "tw.nekomimi.nekogram");
    latency.stage(gesture, NavigationLatency.Stage.SCROLL_REQUEST);
    latency.stage(gesture, NavigationLatency.Stage.PLAN_START);
    now.set(1023);
    latency.stage(gesture, NavigationLatency.Stage.ROW_READY);
    latency.queued(gesture, "voice");
    latency.audio("voice", NavigationLatency.Stage.SOUND_SUBMITTED, 1110);
    latency.audio("voice", NavigationLatency.Stage.SOUND_FALLBACK, 1115);
    String output = report();
    assertTrue(output.contains("submitted=110 heard=-1"));
    assertTrue(output.contains("row_ready=23 sound_fallback=115"));
    assertTrue(output.contains("APP_nekogram/SOUND_FALLBACK"));
    assertFalse(output.contains("APP_nekogram/SOUND_HEARD"));
  }

  @Test
  public void peakSurvivesRecentWindowWithoutChangingRecentCounts() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.stage(gesture, NavigationLatency.Stage.ORDER_WAIT);
    now.set(1006);
    latency.stage(gesture, NavigationLatency.Stage.ORDER_RESUMED);
    now.set(1009);
    latency.stage(gesture, NavigationLatency.Stage.PAGE_SCAN);
    now.set(1492);
    latency.stage(gesture, NavigationLatency.Stage.PAGE_SCANNED);
    latency.note(gesture, "page_nodes", 241);
    latency.note(gesture, "page_local", 0);
    latency.queued(gesture, "peak");
    latency.audio("peak", NavigationLatency.Stage.SOUND_SUBMITTED, 2106);
    String first = report();
    assertTrue(first.contains("NAV_DELAY uptime=1000"));
    assertEquals(first.indexOf("NAV_DELAY uptime=1000"), first.lastIndexOf("NAV_DELAY uptime=1000"));
    for (int i = 0; i < 260; i++) {
      long start = 3000L + 200L * i;
      now.set(start);
      EventId next = new EventId(start, Performance.EVENT_TYPE_GESTURE,
          AccessibilityService.GESTURE_SWIPE_RIGHT);
      latency.start(next);
      latency.navigationAction(next);
      latency.queued(next, "u" + i);
      latency.audio("u" + i, NavigationLatency.Stage.SOUND_SUBMITTED, start + 105);
    }
    String output = report();
    assertTrue(output.contains("NAV_DELAY uptime=1000 "));
    assertTrue(output.contains("page_scan=9 page_scanned=492"));
    assertTrue(output.contains("page_nodes=241 page_local=0"));
    assertTrue(output.contains("order_wait_ms=6 scroll_wait_ms=-1"));
    assertTrue(output.contains("APP_ALL_WITHOUT_GOOGLE/SOUND_SUBMITTED: count=256"));
    latency.reset();
    assertFalse(report().contains("NAV_DELAY"));
  }

  @Test
  public void exportSeparatesDeliveryFromMatchingAndKeepsIncompleteSwipes() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.navigationAction(gesture);
    latency.navigationApp(gesture, "private.package.name");
    EventId focus = new EventId(1020, Performance.EVENT_TYPE_ACCESSIBILITY,
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    now.set(1100);
    latency.link(focus, gesture);
    latency.focusMatched(gesture, "tw.nekomimi.nekogram", 1020, 1060);
    assertTrue(latency.awaitingSpeech(focus));
    latency.composed(focus);
    assertFalse(latency.awaitingSpeech(focus));
    now.set(2100);
    String output = report();
    assertTrue(output.contains("APP_nekogram/COMPOSED: count=1"));
    assertTrue(output.contains("event=20 received=60 matched=100 composed=100 submitted=-1"));
    assertFalse(output.contains("private.package.name"));
    latency.reset();
    assertFalse(report().contains("NAV_DELAY"));
  }

  @Test
  public void delayedOutputIsVisibleEvenWhenSubmittedBeforeOneHundredMilliseconds() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.navigationApp(gesture, "tw.nekomimi.nekogram");
    now.set(1050);
    latency.stage(gesture, NavigationLatency.Stage.FOCUS_RULE_START);
    now.set(1060);
    latency.stage(gesture, NavigationLatency.Stage.FOCUS_DESCRIPTION);
    now.set(1070);
    latency.stage(gesture, NavigationLatency.Stage.FOCUS_LABEL);
    now.set(1080);
    latency.stage(gesture, NavigationLatency.Stage.FOCUS_TREE);
    latency.queued(gesture, "private");
    latency.audio("private", NavigationLatency.Stage.SOUND_SUBMITTED, 1090);
    assertFalse(report().contains("NAV_DELAY"));
    latency.audio("private", NavigationLatency.Stage.SOUND_HEARD, 1132);
    String output = report();
    assertTrue(output.contains("NAV_DELAY uptime=1000 app=nekogram"));
    assertTrue(output.contains("submitted=90 heard=132"));
    assertTrue(output.contains("rule_start=50 description=60 label=70 tree=80"));
    assertFalse(output.contains("private"));
  }

  @Test
  public void webAndRejectedActionsDoNotUseTheNativeFocusShortcut() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.markWeb(gesture);
    assertFalse(latency.awaitingSpeech(gesture));
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.failed(gesture, "no_target");
    assertFalse(latency.awaitingSpeech(gesture));
  }

  @Test
  public void timedMeasurementKeepsTheFinalMotionToCallbackInterval() {
    latency.setMeasurementActive(true);
    latency.start(gesture);
    latency.motionEnd(gesture, 988);
    latency.navigationAction(gesture);

    assertEquals(12L, latency.finishMeasurement(10).get(0).inputToCallbackMs);
  }

  @Test
  public void asynchronousScrollAndFocus_keepTheOriginalGestureStart() {
    latency.start(gesture);
    EventId scroll = new EventId(1700, Performance.EVENT_TYPE_ACCESSIBILITY,
        AccessibilityEvent.TYPE_VIEW_SCROLLED);
    EventId focus = new EventId(1800, Performance.EVENT_TYPE_ACCESSIBILITY,
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    now.set(1700);
    latency.link(scroll, gesture);
    now.set(1800);
    latency.link(focus, scroll);
    now.set(1880);
    latency.composed(focus);
    latency.queued(focus, "speech");
    latency.audio("speech", NavigationLatency.Stage.FIRST_PCM, 1900);
    latency.audio("speech", NavigationLatency.Stage.AUDIO_SUBMITTED, 1930);
    String output = report();
    assertTrue(output.contains("NAVIGATION_GESTURE_SWIPE_RIGHT/FIRST_PCM\n    missing=0, count=1, mean=900ms"));
    assertTrue(output.contains("NAVIGATION_GESTURE_SWIPE_RIGHT/AUDIO_SUBMITTED\n    missing=0, count=1, mean=930ms"));
  }

  @Test
  public void repeatedCallbacksAndLaterFragments_doNotCountTwice() {
    latency.start(gesture);
    latency.queued(gesture, "first");
    latency.queued(gesture, "second");
    latency.audio("first", NavigationLatency.Stage.FIRST_PCM, 1040);
    latency.audio("first", NavigationLatency.Stage.FIRST_PCM, 1050);
    latency.audio("second", NavigationLatency.Stage.FIRST_PCM, 1100);
    assertTrue(report().contains("FIRST_PCM\n    missing=0, count=1, mean=40ms"));
  }

  @Test
  public void unrelatedSpeechAndClearedLinks_areNotAttributedToTheLatestSwipe() {
    latency.start(gesture);
    EventId unrelated = new EventId(1100, Performance.EVENT_TYPE_ACCESSIBILITY,
        AccessibilityEvent.TYPE_ANNOUNCEMENT);
    latency.queued(unrelated, "announcement");
    latency.audio("announcement", NavigationLatency.Stage.FIRST_PCM, 1200);
    assertFalse(report().contains("FIRST_PCM"));
    latency.queued(gesture, "swipe");
    latency.clearLinks();
    latency.audio("swipe", NavigationLatency.Stage.FIRST_PCM, 1300);
    assertFalse(report().contains("FIRST_PCM"));
    latency.reset();
    assertFalse(report().contains("NAVIGATION_GESTURE"));
  }

  @Test
  public void deliberateGateWaitIsProcessingTimeNotFrameworkDeliveryTime() {
    now.set(1500);
    Performance performance = new Performance() {
      @Override protected long getUptime() { return now.get(); }
      @Override protected long getTime() { return now.get(); }
    };
    performance.setComputeStatsEnabled(true);
    AccessibilityEvent event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    event.setEventTime(900);
    EventId id = performance.onEventReceived(event, 1000);
    performance.onEventReceivedIfAbsent(event);
    assertEquals(1, performance.getAllEventStats().getCount());
    assertEquals(100, performance.getAllEventStats().getMean());
    performance.onHandlerDone(id);
    assertEquals(500, performance.getStatistics(
        AccessibilityEventUtils.typeToString(event.getEventType()), Performance.STAGE_INLINE_HANDLING).getMean());
    event.recycle();
  }
  @After
  public void resetExperiments() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.TRACE, false);
  }

  @Test
  public void traceReportsAllOutcomesAndBudgetsWithoutDroppingSlowSamples() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.TRACE, true);
    latency.start(gesture);
    latency.motionEnd(gesture, 990);
    latency.queued(gesture, "first");
    latency.audio("first#chunk0", NavigationLatency.Stage.FIRST_PCM, 1051);
    latency.audio("first#chunk0", NavigationLatency.Stage.AUDIO_SUBMITTED, 1060);
    latency.interrupted("first");
    EventId cancelled = new EventId(1100, Performance.EVENT_TYPE_GESTURE,
        AccessibilityService.GESTURE_SWIPE_RIGHT);
    latency.start(cancelled);
    latency.queued(cancelled, "cancelled");
    latency.interrupted("cancelled");
    EventId pending = new EventId(1200, Performance.EVENT_TYPE_GESTURE,
        AccessibilityService.GESTURE_SWIPE_RIGHT);
    latency.start(pending);
    now.set(3000);
    String output = report();
    assertTrue(output.contains("max=51 ms, over20=1, over50=1"));
    assertTrue(output.contains("outcome=interrupted_after_audio"));
    assertTrue(output.contains("outcome=interrupted_before_audio"));
    assertTrue(output.contains("outcome=pending overdue=true"));
    assertTrue(output.contains("input_to_callback_ms=10"));
    latency.reset();
    output = report();
    assertTrue(output.contains("Measurement session uptime: 3000"));
    assertFalse(output.contains("gesture_uptime="));
    assertFalse(output.contains("FIRST_PCM"));
  }

  @Test
  public void onlyNavigationActionsAndTheirLinkedEventsGetImmediateSpeechPriority() {
    latency.start(gesture);
    assertFalse(latency.hasNavigation(gesture));
    latency.navigationAction(gesture);
    EventId focus = new EventId(1100, Performance.EVENT_TYPE_ACCESSIBILITY,
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    latency.link(focus, gesture);
    assertTrue(latency.hasNavigation(focus));
    assertFalse(latency.hasNavigation(new EventId(1100, Performance.EVENT_TYPE_ACCESSIBILITY,
        AccessibilityEvent.TYPE_ANNOUNCEMENT)));
  }
  @Test
  public void lateAudioSubmissionDoesNotEraseAnInterruptionOrCountItTwice() {
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.TRACE, true);
    latency.start(gesture);
    latency.queued(gesture, "speech");
    latency.interrupted("speech");
    assertTrue(report().contains("outcome=interrupted_before_audio"));
    latency.audio("speech#chunk0", NavigationLatency.Stage.AUDIO_SUBMITTED, 1060);
    latency.audio("speech#chunk0", NavigationLatency.Stage.AUDIO_SUBMITTED, 1070);
    String output = report();
    assertTrue(output.contains("outcome=interrupted_after_audio"));
    assertFalse(output.contains("outcome=audio_submitted"));
    assertTrue(output.contains("AUDIO_SUBMITTED\n    missing=0, count=1, mean=60ms"));
  }
  @Test
  public void navigationSplit_separatesNativeAndWebStats() {
    EventId nativeSwipe = new EventId(1000, Performance.EVENT_TYPE_GESTURE,
        AccessibilityService.GESTURE_SWIPE_RIGHT);
    latency.start(nativeSwipe);
    latency.navigationAction(nativeSwipe);
    now.set(1011);
    latency.composed(nativeSwipe);
    latency.queued(nativeSwipe, "native");
    latency.audio("native", NavigationLatency.Stage.AUDIO_SUBMITTED, 1020);

    EventId webSwipe = new EventId(2000, Performance.EVENT_TYPE_GESTURE,
        AccessibilityService.GESTURE_SWIPE_LEFT);
    latency.start(webSwipe);
    latency.navigationAction(webSwipe);
    latency.markWeb(webSwipe);
    now.set(2039);
    latency.composed(webSwipe);
    latency.queued(webSwipe, "web");
    latency.audio("web", NavigationLatency.Stage.AUDIO_SUBMITTED, 2067);

    String output = report();
    assertTrue(output.contains("== Navigation latency split (Native vs WebView) =="));
    assertTrue(output.contains("NAVIGATION_NATIVE/COMPOSED\n    missing=0, count=1, mean=11ms"));
    assertTrue(output.contains("NAVIGATION_NATIVE/AUDIO_SUBMITTED\n    missing=0, count=1, mean=20ms"));
    assertTrue(output.contains("NAVIGATION_WEB/COMPOSED\n    missing=0, count=1, mean=39ms"));
    assertTrue(output.contains("NAVIGATION_WEB/AUDIO_SUBMITTED\n    missing=0, count=1, mean=67ms"));
  }

  @Test
  public void timedMeasurementRejectsZeroOrStaleMotionEnd() {
    latency.setMeasurementActive(true);
    EventId zeroGesture = new EventId(10_000, Performance.EVENT_TYPE_GESTURE,
        AccessibilityService.GESTURE_SWIPE_RIGHT);
    latency.start(zeroGesture);
    latency.motionEnd(zeroGesture, 0);
    latency.navigationAction(zeroGesture);

    EventId staleGesture = new EventId(20_000, Performance.EVENT_TYPE_GESTURE,
        AccessibilityService.GESTURE_SWIPE_LEFT);
    latency.start(staleGesture);
    latency.motionEnd(staleGesture, 1_000);
    latency.navigationAction(staleGesture);

    java.util.List<NavigationLatency.GestureSample> samples = latency.finishMeasurement(10);
    assertEquals(-1L, samples.get(0).inputToCallbackMs);
    assertEquals(-1L, samples.get(1).inputToCallbackMs);
  }

  @Test
  public void navigationCueFollowsOnlyItsFocusEvenWithoutTracing() {
    Performance performance = new Performance();
    EventId focus = new EventId(1020, Performance.EVENT_TYPE_ACCESSIBILITY,
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    assertFalse(performance.beginNavigationCue(null));
    assertFalse(performance.beginNavigationCue(focus));
    assertTrue(performance.beginNavigationCue(gesture));
    assertFalse(performance.beginNavigationCue(gesture));
    performance.linkFeedbackEvent(focus, gesture);
    assertTrue(performance.hasNavigationCue(new EventId(1020, Performance.EVENT_TYPE_ACCESSIBILITY,
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)));
    assertFalse(performance.hasNavigationCue(new EventId(1020, Performance.EVENT_TYPE_ACCESSIBILITY,
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, 1)));
    assertTrue(performance.beginNavigationCue(new EventId(1001, Performance.EVENT_TYPE_GESTURE,
        AccessibilityService.GESTURE_SWIPE_RIGHT)));
    performance.linkFeedbackEvent(focus, null);
    assertFalse(performance.hasNavigationCue(focus));
  }

  @Test
  public void delayedSwipeSeparatesDispatchFromResumptionAndTarget() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    now.set(1001);
    latency.stage(gesture, NavigationLatency.Stage.CUE_DISPATCHED);
    now.set(1004);
    latency.stage(gesture, NavigationLatency.Stage.SCROLL_DEFERRED);
    now.set(1060);
    latency.stage(gesture, NavigationLatency.Stage.SCROLL_RESUMED);
    now.set(1071);
    latency.stage(gesture, NavigationLatency.Stage.SCROLL_MOTION);
    now.set(1080);
    latency.commandSoundSubmitted(gesture, 1013);
    latency.commandSoundSubmitted(gesture, 1017);
    latency.stage(gesture, NavigationLatency.Stage.SCROLL_TARGET);
    String output = report();
    assertTrue(output.contains("CUE_SUBMITTED\n    missing=0, count=1, mean=13ms"));
    assertTrue(output.contains("CUE_DISPATCHED\n    missing=0, count=1, mean=1ms"));
    assertTrue(output.contains("SCROLL_DEFERRED\n    missing=0, count=1, mean=4ms"));
    assertTrue(output.contains("SCROLL_RESUMED\n    missing=0, count=1, mean=60ms"));
    assertTrue(output.contains("SCROLL_TARGET\n    missing=0, count=1, mean=80ms"));
    assertTrue(output.contains("SCROLL_PATH uptime=1000"));
    assertTrue(output.contains("deferred=4 resumed=60"));
    assertTrue(output.contains("motion=71"));
    assertTrue(output.contains("target=80"));
  }

  @Test
  public void separatesWebPcmFromNativeAndRevealFromSearch() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.markWeb(gesture);
    latency.stage(gesture, NavigationLatency.Stage.WEB_REQUEST);
    latency.queued(gesture, "one");
    latency.cacheResult("one#chunk0", false);
    latency.cacheResult("one", true);
    EventId next = new EventId(1001, Performance.EVENT_TYPE_GESTURE,
        AccessibilityService.GESTURE_SWIPE_LEFT);
    now.set(1010);
    latency.start(next);
    latency.navigationAction(next);
    latency.stage(next, NavigationLatency.Stage.SHOW_READY);
    latency.queued(next, "two");
    latency.cacheResult("two", true);
    String output = report();
    assertTrue(output.contains("native=1/1 web=0/1"));
    assertTrue(output.contains("NAVIGATION_WEB/WEB_REQUEST"));
    assertTrue(output.contains("NAVIGATION_NATIVE/SHOW_READY"));
    assertFalse(output.contains("NAVIGATION_NATIVE/SCROLL_READY"));
    latency.reset();
    assertTrue(report().contains("native=0/0 web=0/0"));
  }

  @Test
  public void earlyWebStagesAreWebEvenBeforeTheActorReturns() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.stage(gesture, NavigationLatency.Stage.WEB_REQUEST);
    latency.stage(gesture, NavigationLatency.Stage.WEB_ACCEPTED);
    latency.markWeb(gesture);
    latency.stage(gesture, NavigationLatency.Stage.WEB_FOCUS);
    String output = report();
    assertTrue(output.contains("NAVIGATION_WEB/WEB_REQUEST"));
    assertTrue(output.contains("NAVIGATION_WEB/WEB_ACCEPTED"));
    assertTrue(output.contains("NAVIGATION_WEB/WEB_FOCUS"));
    assertFalse(output.contains("NAVIGATION_NATIVE/WEB_"));
  }

  @Test
  public void rejectedWebAttemptDoesNotMisclassifyNativeFallback() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.stage(gesture, NavigationLatency.Stage.WEB_REQUEST);
    latency.stage(gesture, NavigationLatency.Stage.WEB_REJECTED);
    latency.stage(gesture, NavigationLatency.Stage.SCROLL_REQUEST);
    latency.stage(gesture, NavigationLatency.Stage.SCROLL_ACCEPTED);
    latency.composed(gesture);
    String output = report();
    assertTrue(output.contains("NAVIGATION_WEB/WEB_REJECTED"));
    assertTrue(output.contains("NAVIGATION_NATIVE/SCROLL_ACCEPTED"));
    assertTrue(output.contains("NAVIGATION_NATIVE/COMPOSED"));
    assertFalse(output.contains("NAVIGATION_WEB/COMPOSED"));
  }

  @Test
  public void webContinuationSeparatesDeliveryFromDispatchWithoutReplacingTheFirstEvent() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.markWeb(gesture);
    now.set(1032);
    latency.webFocus(gesture, 1006, 1031);
    now.set(1038);
    latency.stage(gesture, NavigationLatency.Stage.WEB_CONTINUED);
    now.set(1066);
    latency.webFocus(gesture, 1037, 1065);
    now.set(1069);
    latency.stage(gesture, NavigationLatency.Stage.WEB_DISPATCH);
    String output = report();
    assertTrue(output.contains("event=6 received=31 focus=32"));
    assertTrue(output.contains("continued=38 next_event=37 next_received=65 dispatch=69"));
  }

  @Test
  public void attachedTargetRevealIsReportedWithoutAnAutoScrollRequest() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    now.set(1018);
    latency.stage(gesture, NavigationLatency.Stage.REVEAL_REQUEST);
    now.set(1149);
    latency.stage(gesture, NavigationLatency.Stage.REVEAL_VISIBLE);
    now.set(1152);
    latency.stage(gesture, NavigationLatency.Stage.FOCUS_REQUEST);
    String output = report();
    assertTrue(output.contains("SCROLL_PATH uptime=1000"));
    assertTrue(output.contains("reveal=18 visible=149 fallback=-1 focus_request=152"));
  }

  @Test
  public void browserEventDeliveryAndFocusHandlingUseDistinctTimes() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    now.set(1053);
    latency.webFocus(gesture, 1031, 1042);
    String output = report();
    assertTrue(output.contains("NAVIGATION_WEB/WEB_EVENT\n    missing=0, count=1, mean=31ms"));
    assertTrue(output.contains("NAVIGATION_WEB/WEB_RECEIVED\n    missing=0, count=1, mean=42ms"));
    assertTrue(output.contains("NAVIGATION_WEB/WEB_FOCUS\n    missing=0, count=1, mean=53ms"));
  }

  @Test
  public void unknownDeliveryIsNotReplacedByTheProcessingTime() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    now.set(1053);
    latency.webFocus(gesture, 0, -1);
    String output = report();
    assertFalse(output.contains("WEB_EVENT"));
    assertFalse(output.contains("WEB_RECEIVED"));
    assertTrue(output.contains("NAVIGATION_WEB/WEB_FOCUS"));
  }

  @Test
  public void webPathsKeepRejectedRequestsAndActualAudioResultsSeparate() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.markWeb(gesture);
    now.set(1007);
    latency.stage(gesture, NavigationLatency.Stage.WEB_REQUEST);
    now.set(1013);
    latency.stage(gesture, NavigationLatency.Stage.WEB_REJECTED);
    latency.failed(gesture, "not_handled");
    String failed = report();
    assertTrue(failed.contains("WEB_PATH uptime=1000 outcome=not_handled request=7 accepted=-1 rejected=13"));
    assertTrue(failed.contains("submitted=-1 pcm_hit=-1"));
    latency.reset();
    now.set(1000);
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.markWeb(gesture);
    now.set(1008);
    latency.stage(gesture, NavigationLatency.Stage.WEB_REQUEST);
    latency.queued(gesture, "private-utterance");
    latency.cacheResult("private-utterance", true);
    latency.audio("private-utterance", NavigationLatency.Stage.SOUND_SUBMITTED, 1068);
    String success = report();
    assertTrue(success.contains("submitted=68 pcm_hit=1"));
    assertFalse(success.contains("rejected=13"));
  }

  @Test
  public void webStagesSeparateStateInterpretationAndFeedbackComputation() {
    latency.start(gesture);
    latency.navigationAction(gesture);
    latency.stage(gesture, NavigationLatency.Stage.WEB_STATE);
    latency.stage(gesture, NavigationLatency.Stage.WEB_INTERPRETED);
    latency.stage(gesture, NavigationLatency.Stage.WEB_RULE);
    String output = report();
    assertTrue(output.contains("NAVIGATION_WEB/WEB_STATE"));
    assertTrue(output.contains("NAVIGATION_WEB/WEB_INTERPRETED"));
    assertTrue(output.contains("NAVIGATION_WEB/WEB_RULE"));
    assertFalse(output.contains("NAVIGATION_NATIVE/WEB_"));
  }
}
