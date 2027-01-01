/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.android.accessibility.talkback.collapse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.collapse.CollapseScript.Field;
import com.google.android.accessibility.talkback.collapse.CollapseTestTrees.FacebookCommentTree;
import com.google.android.accessibility.talkback.collapse.CollapseTestTrees.YouTubeTree;
import com.google.android.accessibility.talkback.compositor.CompositorUtils;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import com.google.android.accessibility.utils.AppEnhancementPlugins;
import com.google.android.accessibility.utils.Filter;
import com.google.android.accessibility.utils.ScrollableNodeInfo;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.traversal.OrderedTraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategyUtils;
import java.util.Collections;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import com.google.android.accessibility.test.FlaggedNodeShadow;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = FlaggedNodeShadow.class)
public class CollapseEngineTest {
  private static final Filter<AccessibilityNodeInfoCompat> CLICKABLE_FOCUSABLE =
      new Filter<AccessibilityNodeInfoCompat>() {
        @Override
        public boolean accept(AccessibilityNodeInfoCompat node) {
          return node.isClickable() && node.isFocusable();
        }
      };

  /** A minimal composite script whose double-tap redirects to the body field. */
  private static final class FakeCompositeScript extends CollapseScript {
    FakeCompositeScript() {
      super("com.example.fake", Pattern.COMPOSITE_ROOT, /* maxActions= */ 4);
    }

    @Override
    public Activation activation() {
      return Activation.DESCENDANT_FIELD;
    }

    @Override
    public String activationFieldId() {
      return "body";
    }

    @Override
    public String selectionFieldId() {
      return "body";
    }

    @Override
    protected List<Field> resolveFields(ItemScan scan) {
      AccessibilityNodeInfoCompat body = null;
      int longest = 0;
      for (AccessibilityNodeInfoCompat node : scan.clickables()) {
        CharSequence text = node.getText();
        if (text != null && text.length() > longest) {
          longest = text.length();
          body = node;
        }
      }
      return body == null ? null : List.of(new Field("body", body, body.getText()));
    }
  }

  private Context context;
  private SharedPreferences prefs;

  @Before
  public void setUp() {
    AppEnhancementPlugins.setPlugins(
        AppEnhancementPlugins.ZALO
            | AppEnhancementPlugins.MESSENGER
            | AppEnhancementPlugins.FACEBOOK
            | AppEnhancementPlugins.YOUTUBE
            | AppEnhancementPlugins.PLAY_STORE
            | AppEnhancementPlugins.CHATGPT
            | AppEnhancementPlugins.BAOMOI,
        0,
        Collections.emptyList());
    CollapseScripts.setDynamicScripts(Collections.emptyMap());
    context = RuntimeEnvironment.getApplication();
    prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs.edit().clear().commit();
  }

  @After
  public void tearDown() {
    AppEnhancementPlugins.setPlugins(0, 0, Collections.emptyList());
    CollapseScripts.setDynamicScripts(Collections.emptyMap());
  }

  private void setCollapseEnabled(boolean enabled) {
    prefs
        .edit()
        .putBoolean(context.getString(R.string.pref_collapse_list_item_actions_key), enabled)
        .commit();
    if (enabled) {
      AppEnhancementPlugins.setPlugins(
          AppEnhancementPlugins.ZALO
              | AppEnhancementPlugins.MESSENGER
              | AppEnhancementPlugins.FACEBOOK
              | AppEnhancementPlugins.YOUTUBE
              | AppEnhancementPlugins.PLAY_STORE
              | AppEnhancementPlugins.CHATGPT
              | AppEnhancementPlugins.BAOMOI,
          0,
          Collections.emptyList());
    } else {
      AppEnhancementPlugins.setPlugins(0, 0, Collections.emptyList());
    }
    CollapseScripts.setDynamicScripts(Collections.emptyMap());
  }

  @Test
  public void switchOff_filterUnchangedAndNoRepresentative() {
    setCollapseEnabled(false);
    AccessibilityNodeInfoCompat list = CollapseTestTrees.list(CollapseTestTrees.YOUTUBE_PACKAGE);
    YouTubeTree tree = CollapseTestTrees.youTubeItem(list, 0);

    assertSame(
        CLICKABLE_FOCUSABLE, CollapseEngine.composeNodeFilter(context, CLICKABLE_FOCUSABLE));
    assertNull(CollapseEngine.matchRepresentative(context, tree.primary));
    assertNull(CollapseEngine.composedLabel(context, tree.primary));
    assertSame(tree.channel, CollapseEngine.touchTarget(context, tree.channel));
  }

  @Test
  public void switchOn_filterKeepsOnlyRepresentativesInsideCollapsedItems() {
    setCollapseEnabled(true);
    AccessibilityNodeInfoCompat list = CollapseTestTrees.list(CollapseTestTrees.YOUTUBE_PACKAGE);
    YouTubeTree first = CollapseTestTrees.youTubeItem(list, 0);
    YouTubeTree second = CollapseTestTrees.youTubeItem(list, 700);
    AccessibilityNodeInfoCompat toolbarButton =
        CollapseTestTrees.node(null, "android.widget.Button");
    toolbarButton.setClickable(true);
    toolbarButton.setFocusable(true);
    toolbarButton.setPackageName(CollapseTestTrees.YOUTUBE_PACKAGE);

    Filter<AccessibilityNodeInfoCompat> filter =
        CollapseEngine.composeNodeFilter(context, CLICKABLE_FOCUSABLE);

    assertTrue(filter.accept(first.primary));
    assertTrue(filter.accept(second.primary));
    assertFalse(filter.accept(first.channel));
    assertFalse(filter.accept(first.menu));
    assertFalse(filter.accept(first.item));
    assertTrue("nodes outside any item keep the base filter", filter.accept(toolbarButton));
  }

  @Test
  public void packageGate_structureAloneIsNotEnough() {
    setCollapseEnabled(true);
    AccessibilityNodeInfoCompat list = CollapseTestTrees.list("com.example.unknown");
    YouTubeTree tree = CollapseTestTrees.youTubeItem(list, 0);

    assertNull(
        CollapseEngine.matchContaining(tree.channel, CollapseScripts.all()));
    Filter<AccessibilityNodeInfoCompat> filter =
        CollapseEngine.composeNodeFilter(context, CLICKABLE_FOCUSABLE);
    assertTrue(filter.accept(tree.channel));
  }

  @Test
  public void switchOn_touchTargetIsTheRepresentative() {
    setCollapseEnabled(true);
    AccessibilityNodeInfoCompat list = CollapseTestTrees.list(CollapseTestTrees.FACEBOOK_PACKAGE);
    FacebookCommentTree tree = CollapseTestTrees.facebookComment(list);

    assertEquals(tree.root, CollapseEngine.touchTarget(context, tree.like));
    assertEquals(tree.root, CollapseEngine.touchTarget(context, tree.root));
  }

  @Test
  public void compositeScriptWithoutOptIn_unflaggedRoot_doesNotMatch() {
    AccessibilityNodeInfoCompat list = CollapseTestTrees.list("com.example.fake");
    list.setScrollable(true);
    AccessibilityNodeInfoCompat root = CollapseTestTrees.item(list);
    CollapseTestTrees.bounds(root, 0, 0, 1080, 400);
    AccessibilityNodeInfoCompat shortButton =
        CollapseTestTrees.node(root, "android.widget.Button");
    shortButton.setClickable(true);
    shortButton.setFocusable(true);
    shortButton.setText("Hi");
    AccessibilityNodeInfoCompat body = CollapseTestTrees.node(root, "android.widget.Button");
    body.setClickable(true);
    body.setFocusable(true);
    body.setText("A much longer body text");
    CollapseTestTrees.applyPackage(root, "com.example.fake");

    assertNull(CollapseEngine.match(new FakeCompositeScript(), root));
  }

  @Test
  public void switchOn_unflaggedFacebookComment_filterAdmitsOnlyTheRoot() {
    setCollapseEnabled(true);
    AccessibilityNodeInfoCompat list = CollapseTestTrees.list(CollapseTestTrees.FACEBOOK_PACKAGE);
    list.setScrollable(true);
    FacebookCommentTree tree = CollapseTestTrees.facebookCommentWithPhoto(list);

    Filter<AccessibilityNodeInfoCompat> filter =
        CollapseEngine.composeNodeFilter(context, CLICKABLE_FOCUSABLE);

    // The frame has no clickable/focusable flags, yet as a matched representative it is
    // the item's only stop; every child is hidden from swipe navigation.
    assertTrue(filter.accept(tree.root));
    assertFalse(filter.accept(tree.avatar));
    assertFalse(filter.accept(tree.like));
    assertFalse(filter.accept(tree.photoWrapper));
    assertEquals(tree.root, CollapseEngine.touchTarget(context, tree.like));
    String separator = CompositorUtils.getSeparator();
    assertEquals(
        "Nguyen Van A" + separator + "1 day" + separator + "Hoang Tuan looks great in this photo",
        CollapseEngine.composedLabel(context, tree.root));
  }

  @Test
  public void compositeScript_activationAndSelectionRedirectToTheBodyField() {
    AccessibilityNodeInfoCompat list = CollapseTestTrees.list("com.example.fake");
    AccessibilityNodeInfoCompat root = CollapseTestTrees.item(list);
    root.setClickable(true);
    root.setFocusable(true);
    CollapseTestTrees.bounds(root, 0, 0, 1080, 400);
    AccessibilityNodeInfoCompat shortButton =
        CollapseTestTrees.node(root, "android.widget.Button");
    shortButton.setClickable(true);
    shortButton.setFocusable(true);
    shortButton.setText("Hi");
    AccessibilityNodeInfoCompat body = CollapseTestTrees.node(root, "android.widget.Button");
    body.setClickable(true);
    body.setFocusable(true);
    body.setText("A much longer body text");
    CollapseTestTrees.applyPackage(root, "com.example.fake");

    CollapsedItem item =
        CollapseEngine.match(new FakeCompositeScript(), root);

    assertEquals(body, item.activationTarget());
    assertEquals(body, item.selectionTarget());
    assertEquals("A much longer body text", item.composedLabel());
  }

  @Test
  public void autoScrollEdgeCheck_withCollapseFilter_treatsLastVisibleYouTubeItemAsEdge() {
    setCollapseEnabled(true);
    AccessibilityNodeInfoCompat windowRoot =
        CollapseTestTrees.node(null, "android.widget.FrameLayout");
    windowRoot.setPackageName(CollapseTestTrees.YOUTUBE_PACKAGE);
    CollapseTestTrees.bounds(windowRoot, 0, 0, 1080, 2400);

    AccessibilityNodeInfoCompat list =
        CollapseTestTrees.node(windowRoot, "androidx.recyclerview.widget.RecyclerView");
    list.setScrollable(true);
    list.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD);
    CollapseTestTrees.bounds(list, 0, 200, 1080, 2200);

    YouTubeTree video = CollapseTestTrees.youTubeItem(list, /* top= */ 200);

    AccessibilityNodeInfoCompat bottomTab =
        CollapseTestTrees.node(windowRoot, "android.widget.Button");
    bottomTab.setClickable(true);
    bottomTab.setFocusable(true);
    bottomTab.setContentDescription("Trang chủ");
    CollapseTestTrees.bounds(bottomTab, 0, 2200, 270, 2400);
    CollapseTestTrees.applyPackage(windowRoot, CollapseTestTrees.YOUTUBE_PACKAGE);

    ScrollableNodeInfo scrollableInfo = new ScrollableNodeInfo(list, /* rtl= */ false);
    OrderedTraversalStrategy strategy = new OrderedTraversalStrategy(windowRoot);

    // Without the collapse filter transform, visible collapsed child buttons inside the video card
    // trick the edge check into thinking the RecyclerView still has focusable items ahead.
    assertFalse(
        TraversalStrategyUtils.isAutoScrollEdgeListItem(
            video.primary,
            scrollableInfo,
            /* ignoreDescendantsOfPivot= */ false,
            TraversalStrategy.SEARCH_FOCUS_FORWARD,
            /* focusFinder= */ null,
            strategy));

    // With CollapseEngine composed in, the collapsed child buttons are skipped so the last visible
    // video card is recognized as the auto-scroll edge.
    assertTrue(
        TraversalStrategyUtils.isAutoScrollEdgeListItem(
            video.primary,
            scrollableInfo,
            /* ignoreDescendantsOfPivot= */ false,
            TraversalStrategy.SEARCH_FOCUS_FORWARD,
            /* focusFinder= */ null,
            strategy,
            base -> CollapseEngine.composeNodeFilter(context, base)));
  }
}
