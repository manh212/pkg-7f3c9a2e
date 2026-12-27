package com.google.android.accessibility.talkback.focusmanagement.interpreter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.UniversalAccessibilityHelper;
import java.util.Collections;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class OverlayTouchTargetResolverTest {

  @Before
  public void resetOverlayCache() {
    OverlayTouchTargetResolver.clearFallbackCacheForTests();
  }

  private static void initializeNode(
      AccessibilityNodeInfo info,
      String pkg,
      String className,
      String viewId,
      String contentDesc,
      Rect bounds,
      boolean clickable,
      boolean focusable) {
    info.setPackageName(pkg);
    info.setClassName(className);
    if (viewId != null) {
      info.setViewIdResourceName(viewId);
    }
    info.setContentDescription(contentDesc);
    info.setBoundsInScreen(new Rect(bounds));
    info.setClickable(clickable);
    info.setFocusable(focusable);
    info.setEnabled(true);
    info.setVisibleToUser(true);
  }

  private static class TestFrame extends FrameLayout {
    private final String pkg;
    private final String className;
    private final String viewId;
    private final Rect bounds;

    TestFrame(Context context, String pkg, String className, String viewId, Rect bounds) {
      super(context);
      this.pkg = pkg;
      this.className = className;
      this.viewId = viewId;
      this.bounds = bounds;
      setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
      super.onInitializeAccessibilityNodeInfo(info);
      initializeNode(
          info, pkg, className, viewId, null, bounds, /* clickable= */ false, /* focusable= */ false);
    }
  }

  private static class TestNodeView extends View {
    private final String pkg;
    private final String className;
    private final String viewId;
    private final String contentDesc;
    private final Rect bounds;
    private final boolean clickable;
    private final boolean focusable;

    TestNodeView(
        Context context,
        String pkg,
        String className,
        String viewId,
        String contentDesc,
        Rect bounds,
        boolean clickable,
        boolean focusable) {
      super(context);
      this.pkg = pkg;
      this.className = className;
      this.viewId = viewId;
      this.contentDesc = contentDesc;
      this.bounds = bounds;
      this.clickable = clickable;
      this.focusable = focusable;
      setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
      setClickable(clickable);
      setFocusable(focusable);
      setContentDescription(contentDesc);
      setEnabled(true);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
      super.onInitializeAccessibilityNodeInfo(info);
      initializeNode(info, pkg, className, viewId, contentDesc, bounds, clickable, focusable);
    }
  }

  @Test
  public void virtualExplorationHitsCommentLikeAndEmptyVideoSpace() {
    String pkg = "com.ss.android.ugc.trill";
    Context context = RuntimeEnvironment.getApplication();

    TestFrame rootView =
        new TestFrame(
            context,
            pkg,
            "android.widget.FrameLayout",
            null,
            new Rect(0, 0, 1080, 2400));
    TestFrame pagerView =
        new TestFrame(
            context,
            pkg,
            "androidx.viewpager.widget.ViewPager",
            pkg + ":id/viewpager",
            new Rect(0, 0, 1080, 2250));
    TestNodeView likeView =
        new TestNodeView(
            context,
            pkg,
            "android.widget.Button",
            pkg + ":id/ga1",
            "Thích video. 199 lượt thích",
            new Rect(930, 1100, 1060, 1240),
            /* clickable= */ true,
            /* focusable= */ true);
    TestNodeView commentView =
        new TestNodeView(
            context,
            pkg,
            "android.widget.Button",
            pkg + ":id/era",
            "Đọc hoặc viết bình luận. 2 bình luận",
            new Rect(930, 1260, 1060, 1400),
            /* clickable= */ true,
            /* focusable= */ true);
    TestNodeView overlayView =
        new TestNodeView(
            context,
            pkg,
            "android.view.View",
            pkg + ":id/long_press_layout",
            "Video",
            new Rect(0, 0, 1080, 2250),
            /* clickable= */ true,
            /* focusable= */ true);

    rootView.addView(pagerView);
    pagerView.addView(likeView);
    pagerView.addView(commentView);
    pagerView.addView(overlayView);
    rootView.layout(0, 0, 1080, 2400);
    pagerView.layout(0, 0, 1080, 2250);
    likeView.layout(930, 1100, 1060, 1240);
    commentView.layout(930, 1260, 1060, 1400);
    overlayView.layout(0, 0, 1080, 2250);

    AccessibilityNodeInfoCompat root =
        AccessibilityNodeInfoCompat.wrap(rootView.createAccessibilityNodeInfo());
    AccessibilityNodeInfoCompat pagerNode =
        AccessibilityNodeInfoCompat.wrap(pagerView.createAccessibilityNodeInfo());
    AccessibilityNodeInfoCompat likeNode =
        AccessibilityNodeInfoCompat.wrap(likeView.createAccessibilityNodeInfo());
    AccessibilityNodeInfoCompat commentNode =
        AccessibilityNodeInfoCompat.wrap(commentView.createAccessibilityNodeInfo());
    AccessibilityNodeInfoCompat overlayNode =
        AccessibilityNodeInfoCompat.wrap(overlayView.createAccessibilityNodeInfo());

    // Link the individual view nodes explicitly; Robolectric does not populate child links here.
    shadowOf(root.unwrap()).addChild(pagerNode.unwrap());
    shadowOf(pagerNode.unwrap()).addChild(likeNode.unwrap());
    shadowOf(pagerNode.unwrap()).addChild(commentNode.unwrap());
    shadowOf(pagerNode.unwrap()).addChild(overlayNode.unwrap());

    AccessibilityNodeInfoCompat pager = root.getChild(0);
    assertNotNull(pager);
    AccessibilityNodeInfoCompat likeBtn = pager.getChild(0);
    AccessibilityNodeInfoCompat commentBtn = pager.getChild(1);
    AccessibilityNodeInfoCompat overlay = pager.getChild(2);
    assertNotNull(likeBtn);
    assertNotNull(commentBtn);
    assertNotNull(overlay);

    OverlayTouchTargetResolver resolver = new OverlayTouchTargetResolver();

    // Direct touch on Comment button.
    AccessibilityNodeInfoCompat initial = resolver.startVirtualExploration(root, overlay, 990, 1320);
    assertNotNull(initial);
    assertEquals("Đọc hoặc viết bình luận. 2 bình luận", initial.getContentDescription().toString());
    assertTrue(resolver.isActive());

    // Stay on Comment button -> null (no duplicate announcement).
    assertNull(resolver.resolveOnTouchMove(995, 1330));

    // Glide up to Like button.
    AccessibilityNodeInfoCompat movedToLike = resolver.resolveOnTouchMove(990, 1170);
    assertNotNull(movedToLike);
    assertEquals("Thích video. 199 lượt thích", movedToLike.getContentDescription().toString());

    // Glide left onto empty video area -> falls back to Video overlay.
    AccessibilityNodeInfoCompat movedToVideo = resolver.resolveOnTouchMove(400, 1000);
    assertNotNull(movedToVideo);
    assertEquals("Video", movedToVideo.getContentDescription().toString());
  }

  private static AccessibilityNodeInfoCompat makeNode(
      String pkg,
      String className,
      String viewId,
      String description,
      Rect bounds,
      boolean clickable,
      boolean focusable,
      boolean visible) {
    AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
    info.setPackageName(pkg);
    info.setClassName(className);
    if (viewId != null) {
      info.setViewIdResourceName(viewId);
    }
    info.setContentDescription(description);
    info.setBoundsInScreen(new Rect(bounds));
    info.setClickable(clickable);
    info.setFocusable(focusable);
    info.setEnabled(true);
    info.setVisibleToUser(visible);
    return AccessibilityNodeInfoCompat.wrap(info);
  }

  @Test
  public void virtualExplorationReachesStatusBarSystemTargetsWhenGlidingUp() {
    String pkg = "com.ss.android.ugc.trill";
    AccessibilityNodeInfo rootInfo = AccessibilityNodeInfo.obtain();
    rootInfo.setPackageName(pkg);
    rootInfo.setClassName("android.widget.FrameLayout");
    rootInfo.setBoundsInScreen(new Rect(0, 0, 1080, 2400));
    rootInfo.setVisibleToUser(true);
    rootInfo.setEnabled(true);

    AccessibilityNodeInfoCompat overlay = makeNode(
        pkg, "android.view.View", pkg + ":id/long_press_layout", "Video",
        new Rect(0, 0, 1080, 2400), true, true, true);
    shadowOf(rootInfo).addChild(overlay.unwrap());

    AccessibilityNodeInfo sysRootInfo = AccessibilityNodeInfo.obtain();
    sysRootInfo.setPackageName("com.android.systemui");
    sysRootInfo.setClassName("android.widget.FrameLayout");
    sysRootInfo.setBoundsInScreen(new Rect(0, 0, 1080, 100));
    sysRootInfo.setVisibleToUser(true);
    sysRootInfo.setEnabled(true);

    AccessibilityNodeInfoCompat batteryNode = makeNode(
        "com.android.systemui", "android.widget.ImageView", "com.android.systemui:id/battery",
        "Pin 85 phần trăm", new Rect(900, 0, 1050, 90), false, true, true);
    shadowOf(sysRootInfo).addChild(batteryNode.unwrap());

    OverlayTouchTargetResolver resolver = new OverlayTouchTargetResolver();
    AccessibilityNodeInfoCompat initial =
        resolver.startVirtualExploration(
            AccessibilityNodeInfoCompat.wrap(rootInfo),
            overlay,
            Collections.singletonList(AccessibilityNodeInfoCompat.wrap(sysRootInfo)),
            500,
            1000);
    assertEquals("Video", initial.getContentDescription().toString());

    AccessibilityNodeInfoCompat movedToBattery = resolver.resolveOnTouchMove(950, 40);
    assertNotNull(movedToBattery);
    assertEquals("Pin 85 phần trăm", movedToBattery.getContentDescription().toString());
  }

  @Test
  public void findVisibleObscuringOverlayPrunesSmallSubtreesAndCachesNegativeMissPerWindow() {
    String pkg = "com.ss.android.ugc.trill";
    AccessibilityNodeInfo rootInfo = AccessibilityNodeInfo.obtain();
    rootInfo.setPackageName(pkg);
    rootInfo.setClassName("android.widget.FrameLayout");
    rootInfo.setBoundsInScreen(new Rect(0, 0, 1080, 2400));
    rootInfo.setVisibleToUser(true);
    rootInfo.setEnabled(true);
    org.robolectric.util.ReflectionHelpers.setField(rootInfo, "mWindowId", 2781);

    AccessibilityNodeInfoCompat commentList =
        makeNode(
            pkg,
            "androidx.recyclerview.widget.RecyclerView",
            pkg + ":id/live_comments",
            null,
            new Rect(0, 1500, 900, 2250),
            false,
            false,
            true);
    for (int i = 0; i < 200; i++) {
      AccessibilityNodeInfoCompat row =
          makeNode(
              pkg,
              "android.widget.TextView",
              null,
              "Comment " + i,
              new Rect(0, 1500 + (i % 10) * 60, 880, 1560 + (i % 10) * 60),
              false,
              true,
              true);
      shadowOf(commentList.unwrap()).addChild(row.unwrap());
    }
    shadowOf(rootInfo).addChild(commentList.unwrap());

    AccessibilityNodeInfoCompat root = AccessibilityNodeInfoCompat.wrap(rootInfo);
    assertNull(OverlayTouchTargetResolver.findVisibleObscuringOverlay(root));
    assertNull(OverlayTouchTargetResolver.findVisibleObscuringOverlay(root));
  }

  @Test
  public void findVisibleObscuringOverlaySkipsNonTikTokPackages() {
    AccessibilityNodeInfo rootInfo = AccessibilityNodeInfo.obtain();
    rootInfo.setPackageName("com.zing.zalo");
    rootInfo.setClassName("android.widget.FrameLayout");
    rootInfo.setBoundsInScreen(new Rect(0, 0, 1080, 2400));
    rootInfo.setVisibleToUser(true);
    rootInfo.setEnabled(true);
    assertNull(
        OverlayTouchTargetResolver.findVisibleObscuringOverlay(
            AccessibilityNodeInfoCompat.wrap(rootInfo)));
  }

  private static final class TreeNode extends AccessibilityNodeInfoCompat {
    private TreeNode parentNode;
    private final java.util.List<TreeNode> childNodes = new java.util.ArrayList<>();

    @SuppressWarnings("deprecation")
    TreeNode(
        String pkg,
        String className,
        String viewId,
        String text,
        Rect bounds,
        boolean visible,
        boolean clickable,
        boolean focusable,
        boolean webActions) {
      super(AccessibilityNodeInfo.obtain());
      unwrap().setPackageName(pkg);
      unwrap().setClassName(className);
      if (viewId != null) {
        unwrap().setViewIdResourceName(viewId);
      }
      if (text != null) {
        unwrap().setText(text);
      }
      unwrap().setBoundsInScreen(bounds);
      unwrap().setVisibleToUser(visible);
      unwrap().setClickable(clickable);
      unwrap().setFocusable(focusable);
      unwrap().setEnabled(true);
      if (webActions) {
        unwrap().addAction(AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT);
      }
    }

    TreeNode add(TreeNode child) {
      child.parentNode = this;
      childNodes.add(child);
      return child;
    }

    @Override
    public AccessibilityNodeInfoCompat getParent() {
      return parentNode;
    }

    @Override
    public AccessibilityNodeInfoCompat getParent(int prefetchingStrategy) {
      return parentNode;
    }

    @Override
    public int getChildCount() {
      return childNodes.size();
    }

    @Override
    public AccessibilityNodeInfoCompat getChild(int index) {
      return childNodes.get(index);
    }
  }

  @Test
  public void emptyWebViewAlertDialogAndBackdropAreHiddenAndPiercedThroughOffscreenComposeHost() {
    String pkg = "vn.com.vng.zalopay";
    TreeNode root =
        new TreeNode(
            pkg, "android.widget.FrameLayout", null, null, new Rect(0, 0, 1080, 2414),
            true, false, false, false);
    TreeNode composeHost =
        root.add(
            new TreeNode(
                pkg, "androidx.compose.ui.viewinterop.ViewFactoryHolder", null, null,
                new Rect(0, 0, 1080, 2366), false, false, false, false));
    TreeNode webView =
        composeHost.add(
            new TreeNode(
                pkg, "android.webkit.WebView", null, "",
                new Rect(0, 0, 1080, 2366), true, false, true, true));
    TreeNode backdrop =
        webView.add(
            new TreeNode(
                pkg, "android.view.View", null, "",
                new Rect(0, 0, 1080, 2366), true, true, false, true));
    TreeNode alertDialog =
        backdrop.add(
            new TreeNode(
                pkg, "android.app.AlertDialog", "radix-1", "",
                new Rect(0, 204, 1080, 2366), true, false, true, true));
    TreeNode dateCell =
        alertDialog.add(
            new TreeNode(
                pkg, "android.view.View", null, "14",
                new Rect(153, 1290, 309, 1509), true, false, false, true));

    assertFalse(UniversalAccessibilityHelper.shouldHideNode(webView));
    assertTrue(UniversalAccessibilityHelper.shouldHideNode(backdrop));
    assertTrue(UniversalAccessibilityHelper.shouldHideNode(alertDialog));
    assertFalse(UniversalAccessibilityHelper.shouldHideNode(dateCell));

    assertFalse(AccessibilityNodeInfoUtils.shouldFocusNode(backdrop));
    assertFalse(AccessibilityNodeInfoUtils.shouldFocusNode(alertDialog));
    assertTrue(AccessibilityNodeInfoUtils.shouldFocusNode(dateCell));
    assertEquals(dateCell, AccessibilityNodeInfoUtils.findFocusFromHover(dateCell));
    assertNull(AccessibilityNodeInfoUtils.findFocusFromHover(alertDialog));
    assertNull(AccessibilityNodeInfoUtils.findFocusFromHover(backdrop));
  }
}
