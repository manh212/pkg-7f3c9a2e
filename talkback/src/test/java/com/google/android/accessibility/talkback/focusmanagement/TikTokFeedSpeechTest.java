/* Copyright 2026 Meridian contributors. Licensed under the Apache License, Version 2.0. */
package com.google.android.accessibility.talkback.focusmanagement;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.actor.NodeActionPerformer.NodeActionRecord;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo;
import com.google.android.accessibility.talkback.interpreters.ScrollPositionInterpreter;
import com.google.android.accessibility.utils.AccessibilityNode;
import com.google.android.accessibility.utils.AppEnhancementPlugins;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.TikTokAccessibilityHelper;
import com.google.android.accessibility.utils.input.ScrollEventInterpreter.ScrollEventInterpretation;
import com.google.android.accessibility.utils.output.ScrollActionRecord;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import java.util.Collections;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class TikTokFeedSpeechTest {
  private static final String TRILL = "com.ss.android.ugc.trill";
  private static final Rect FULL = new Rect(0, 0, 1080, 2340);
  private final AccessibilityWindowInfo window = new AccessibilityWindowInfo();
  private NodeActionRecord action;
  private final TikTokFeedSpeech speech = new TikTokFeedSpeech(() -> action);
  private long nextId = 100;

  @Before public void before() {
    FormFactorUtils.initialize(RuntimeEnvironment.getApplication());
    shadowOf(window).setId(7);
    shadowOf(window).setType(AccessibilityWindowInfo.TYPE_APPLICATION);
    shadowOf(window).setBoundsInScreen(FULL);
  }

  @After public void reset() {
    AppEnhancementPlugins.setPlugins(0, 0, Collections.emptyList());
    speech.clear();
  }

  private AccessibilityNodeInfoCompat node(String cls, AccessibilityNodeInfoCompat parent) {
    AccessibilityNodeInfo n =
        AccessibilityNodeInfo.obtain(new View(RuntimeEnvironment.getApplication()));
    n.setPackageName(parent == null ? TRILL : parent.getPackageName());
    n.setClassName(cls);
    n.setVisibleToUser(true);
    n.setBoundsInScreen(FULL);
    ReflectionHelpers.setField(n, "mSourceNodeId", nextId++);
    ReflectionHelpers.setField(n, "mWindowId", 7);
    shadowOf(n).setAccessibilityWindowInfo(window);
    if (parent != null) shadowOf(parent.unwrap()).addChild(n);
    return AccessibilityNodeInfoCompat.wrap(n);
  }

  private AccessibilityNodeInfoCompat pager() {
    AccessibilityNodeInfoCompat p = node("androidx.viewpager.widget.ViewPager", null);
    p.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PAGE_DOWN);
    return p;
  }

  private AccessibilityEvent event(AccessibilityNodeInfoCompat source, int type, long time) {
    AccessibilityEvent e = AccessibilityEvent.obtain(type);
    e.setPackageName(source.getPackageName());
    e.setEventTime(time);
    shadowOf(e).setSourceNode(source.unwrap());
    shadowOf(e).setWindowId(7);
    return e;
  }

  private void flip(AccessibilityNodeInfoCompat p, long time) {
    ScrollPositionInterpreter positions = new ScrollPositionInterpreter(speech);
    positions.setVerboseAnnouncement(true);
    positions.onScrollEvent(event(p, AccessibilityEvent.TYPE_VIEW_SCROLLED, time),
        new ScrollEventInterpretation(ScrollActionRecord.ACTION_MANUAL_SCROLL,
            TraversalStrategy.SEARCH_FOCUS_FORWARD, true, false, true, false, -1), null);
    assertNull(ReflectionHelpers.getField(positions, "eventDeduplicated"));
  }

  @Test public void survivesLateTicksWithOrWithoutPlugin() {
    int bit = AppEnhancementPlugins.TIKTOK;
    for (String pkg : new String[] {TRILL, "com.zhiliaoapp.musically", "com.ss.android.ugc.aweme"}) {
      for (int mode = 0; mode < 3; mode++) {
        AppEnhancementPlugins.setPlugins(mode == 0 ? 0 : bit, mode == 2 ? bit : 0,
            Collections.emptyList());
        assertEquals(mode == 1, TikTokAccessibilityHelper.isTikTokPackage(pkg));
        AccessibilityNodeInfoCompat p = pager();
        p.setPackageName(pkg);
        AccessibilityNodeInfoCompat bar = node("android.widget.SeekBar", p);
        flip(p, 20);
        assertTrue(speech.muteUpdate(event(bar, AccessibilityEvent.TYPE_VIEW_SELECTED, 21), bar));
        assertTrue(speech.muteUpdate(
            event(bar, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 60000), bar));
        assertTrue(speech.inFeed(node("android.widget.ProgressBar", p)));
        speech.clear();
        assertFalse(speech.inFeed(node("android.widget.TextView", p)));
      }
    }
  }

  @Test public void deliberateActionsDoNotUnmuteTheNextClip() {
    AccessibilityNodeInfoCompat p = pager();
    AccessibilityNodeInfoCompat bar = node("android.widget.SeekBar", p);
    AccessibilityNodeInfoCompat button = node("android.widget.Button", p);
    flip(p, 100);
    for (int source : new int[] {FocusActionInfo.LOGICAL_NAVIGATION,
        FocusActionInfo.TOUCH_EXPLORATION, FocusActionInfo.KEYBOARD_SHORTCUT_REFOCUS}) {
      FocusActionInfo user = FocusActionInfo.builder().setSourceAction(source).build();
      for (AccessibilityNodeInfoCompat n : new AccessibilityNodeInfoCompat[] {bar, button}) {
        AccessibilityEvent focus = event(n, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED, 110);
        assertFalse(speech.muteFocus(focus, n, user));
        assertTrue(speech.muteFocus(focus, n, null));
      }
    }
    action = new NodeActionRecord(AccessibilityNodeInfo.ACTION_CLICK,
        AccessibilityNode.takeOwnership(button.unwrap()), 115);
    assertFalse(speech.muteUpdate(
        event(button, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 116), button));
    action = new NodeActionRecord(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
        AccessibilityNode.takeOwnership(bar.unwrap()), 120);
    assertFalse(speech.muteUpdate(event(bar, AccessibilityEvent.TYPE_VIEW_SELECTED, 125), bar));
    assertTrue(speech.muteUpdate(event(button, AccessibilityEvent.TYPE_VIEW_SELECTED, 125), button));
    flip(p, 130);
    assertTrue(speech.superseded(bar.unwrap(), 120));
    assertTrue(speech.muteUpdate(event(bar, AccessibilityEvent.TYPE_VIEW_SELECTED, 126), bar));
    assertTrue(speech.muteUpdate(event(bar, AccessibilityEvent.TYPE_VIEW_SELECTED, 140), bar));
    assertTrue(speech.muteUpdate(event(bar, AccessibilityEvent.TYPE_VIEW_SELECTED, 9000), bar));
  }

  @Test public void rangeBeforeFirstTurnRequiresVerticalPageActions() {
    AccessibilityNodeInfoCompat p = pager();
    AccessibilityNodeInfoCompat range = node("android.widget.ProgressBar", p);
    assertTrue(speech.inFeed(range));
    assertFalse(speech.inFeed(node("android.widget.Button", p)));
    p.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PAGE_LEFT);
    assertFalse(speech.inFeed(range));
  }

  @Test public void indexedSubtreeDoesNotQueueAnotherPosition() {
    AccessibilityNodeInfoCompat p = pager();
    ScrollPositionInterpreter positions = new ScrollPositionInterpreter(speech);
    ScrollEventInterpretation scroll = new ScrollEventInterpretation(
        ScrollActionRecord.ACTION_MANUAL_SCROLL, TraversalStrategy.SEARCH_FOCUS_FORWARD,
        false, false, true, false, -1);
    positions.onScrollEvent(event(p, AccessibilityEvent.TYPE_VIEW_SCROLLED, 1), scroll, null);
    AccessibilityEvent subtree = event(p, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 1000);
    subtree.setContentChangeTypes(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE);
    assertTrue(speech.onScroll(subtree, ScrollActionRecord.ACTION_MANUAL_SCROLL));
    assertTrue(speech.inFeed(node("android.widget.TextView", p)));
    assertFalse(speech.onScroll(subtree, ScrollActionRecord.ACTION_AUTO_SCROLL));
  }

  @Test public void notAnAppOrWindowMute() {
    AccessibilityNodeInfoCompat p = pager();
    AccessibilityEvent scroll = event(p, AccessibilityEvent.TYPE_VIEW_SCROLLED, 10);
    assertFalse(speech.onScroll(scroll, ScrollActionRecord.ACTION_AUTO_SCROLL));
    scroll.setScrollDeltaX(32);
    assertFalse(speech.onScroll(scroll, ScrollActionRecord.ACTION_MANUAL_SCROLL));
    p.setBoundsInScreen(new Rect(0, 0, 600, 500));
    assertFalse(speech.onScroll(event(p, AccessibilityEvent.TYPE_VIEW_SCROLLED, 20),
        ScrollActionRecord.ACTION_MANUAL_SCROLL));
    p.setBoundsInScreen(FULL);
    flip(p, 30);
    assertFalse(speech.inFeed(node("android.widget.EditText", p)));
    assertFalse(speech.inFeed(node("android.widget.TextView", node("android.widget.ListView", p))));
    assertFalse(speech.inFeed(node("android.widget.TextView", pager())));
    AccessibilityNodeInfoCompat text = node("android.widget.TextView", p);
    AccessibilityEvent content = event(text, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 2000);
    assertTrue(speech.muteUpdate(content, text));
    content.setContentChangeTypes(AccessibilityEvent.CONTENT_CHANGE_TYPE_ERROR);
    assertFalse(speech.muteUpdate(content, text));
    content.setContentChangeTypes(AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT);
    shadowOf(content).setWindowId(12);
    assertFalse(speech.muteUpdate(content, text));
    assertFalse(speech.muteUpdate(content, null));
    for (String id : new String[] {"ttlive_toolbar_default", "shop_detail", "search_results",
        "comment_thread", "dialog_root"}) {
      text.setViewIdResourceName(TRILL + ":id/" + id);
      assertFalse(speech.inFeed(text));
    }
    AccessibilityNodeInfoCompat other = pager();
    other.setPackageName(TRILL + ".other");
    assertFalse(speech.onScroll(event(other, AccessibilityEvent.TYPE_VIEW_SCROLLED, 40),
        ScrollActionRecord.ACTION_MANUAL_SCROLL));
    assertFalse(speech.inFeed(node("android.widget.SeekBar", other)));
  }
}
