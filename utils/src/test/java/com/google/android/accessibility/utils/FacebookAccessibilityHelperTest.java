package com.google.android.accessibility.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import java.util.Collections;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class FacebookAccessibilityHelperTest {

  @Before
  public void setUp() {
    AppEnhancementPlugins.setPlugins(AppEnhancementPlugins.FACEBOOK, 0, Collections.emptyList());
  }

  @After
  public void tearDown() {
    AppEnhancementPlugins.setPlugins(0, 0, Collections.emptyList());
  }

  private static AccessibilityNodeInfoCompat fbNode(String className, String desc, String text) {
    AccessibilityNodeInfo raw = AccessibilityNodeInfo.obtain();
    raw.setPackageName(FacebookAccessibilityHelper.FACEBOOK_PACKAGE);
    raw.setClassName(className);
    if (desc != null) raw.setContentDescription(desc);
    if (text != null) raw.setText(text);
    return AccessibilityNodeInfoCompat.wrap(raw);
  }

  @Test
  public void leafFeedPost_isDetectedAndLabelCleaned() {
    AccessibilityNodeInfoCompat post =
        fbNode(
            "android.view.ViewGroup",
            "Tuấn Anh Bii đang cảm thấy đầy hy vọng., Ảnh đại diện của Tuấn Anh Bii, Gợi ý cho bạn•Thứ 2 lúc 20:52•Chia sẻ với: Công khai, Xin chào",
            null);
    post.setClickable(true);
    post.setLongClickable(true);
    post.setFocusable(true);
    post.addAction(new AccessibilityActionCompat(1001, "Mở toàn bộ bài viết"));
    post.addAction(new AccessibilityActionCompat(1002, "Mở menu hành động"));

    assertTrue(FacebookAccessibilityHelper.isLeafFeedPost(post));
    CharSequence cleaned =
        FacebookAccessibilityHelper.filterContentDescription(post, post.getContentDescription());
    assertEquals(
        "Tuấn Anh Bii đang cảm thấy đầy hy vọng., Gợi ý cho bạn, Thứ 2 lúc 20:52, Công khai, Xin chào",
        cleaned.toString());
  }

  @Test
  public void labelsAcrossScreens_areCleanedAndLocalized() {
    AccessibilityNodeInfoCompat search = fbNode("android.widget.ImageView", "Search", null);
    assertEquals(
        "Tìm kiếm trên trang cá nhân",
        FacebookAccessibilityHelper.filterContentDescription(search, "Search").toString());

    AccessibilityNodeInfoCompat chip =
        fbNode("android.widget.Button", "Action chip profile picture", null);
    assertEquals(
        "Trang cá nhân của bạn",
        FacebookAccessibilityHelper.filterContentDescription(chip, "Action chip profile picture")
            .toString());

    AccessibilityNodeInfoCompat menuHeader =
        fbNode(
            "android.widget.Button",
            "Tiêu đề: Lối tắt hàng đầu. Phần: đã thu gọn. Nhấn đúp để mở rộng phần này.",
            null);
    assertEquals(
        "Lối tắt hàng đầu, đã thu gọn",
        FacebookAccessibilityHelper.filterContentDescription(
                menuHeader, menuHeader.getContentDescription())
            .toString());

    AccessibilityNodeInfoCompat profilePrompt =
        fbNode("android.widget.Button", "Mạnh Mạnh ơi, hãy xem trang cá nhân của bạn nhé", null);
    assertEquals(
        "Trang cá nhân: Mạnh Mạnh",
        FacebookAccessibilityHelper.filterContentDescription(
                profilePrompt, profilePrompt.getContentDescription())
            .toString());
  }

  @Test
  public void emptyWhitespaceButtonAndCoverPhoto_areHidden() {
    AccessibilityNodeInfoCompat blankBtn = fbNode("android.widget.Button", null, " ");
    blankBtn.setClickable(true);
    blankBtn.setFocusable(true);
    assertTrue(FacebookAccessibilityHelper.shouldHideNode(blankBtn));

    AccessibilityNodeInfoCompat cover = fbNode("android.widget.ImageView", "Group Cover Photo", null);
    assertTrue(FacebookAccessibilityHelper.shouldHideNode(cover));

    AccessibilityNodeInfoCompat normalBtn = fbNode("android.widget.Button", "Tìm kiếm", null);
    normalBtn.setClickable(true);
    normalBtn.setFocusable(true);
    assertFalse(FacebookAccessibilityHelper.shouldHideNode(normalBtn));
  }

  @Test
  public void commentComposerQuickEmoji_isHiddenAndCommentActionLabelsAreCleaned() {
    AccessibilityNodeInfo rawComposer = AccessibilityNodeInfo.obtain();
    rawComposer.setPackageName(FacebookAccessibilityHelper.FACEBOOK_PACKAGE);
    rawComposer.setClassName("android.view.ViewGroup");
    rawComposer.setPaneTitle("Công cụ soạn bình luận");

    AccessibilityNodeInfo rawEmoji = AccessibilityNodeInfo.obtain();
    rawEmoji.setPackageName(FacebookAccessibilityHelper.FACEBOOK_PACKAGE);
    rawEmoji.setClassName("android.widget.Button");
    rawEmoji.setContentDescription("❤️");
    rawEmoji.setClickable(true);
    rawEmoji.setFocusable(true);
    org.robolectric.Shadows.shadowOf(rawComposer).addChild(rawEmoji);

    assertTrue(
        FacebookAccessibilityHelper.shouldHideNode(AccessibilityNodeInfoCompat.wrap(rawEmoji)));

    AccessibilityNodeInfoCompat likeBtn =
        fbNode(
            "android.widget.Button",
            "Nút Thích bình luận của Hoàng. Nhấn đúp và giữ để hiển thị khay cảm xúc",
            null);
    assertEquals(
        "Thích bình luận của Hoàng",
        FacebookAccessibilityHelper.filterContentDescription(
                likeBtn, likeBtn.getContentDescription())
            .toString());

    AccessibilityNodeInfoCompat reactionsBtn =
        fbNode(
            "android.widget.Button",
            "4 cảm xúc, Thích, về bình luận của Hoàng. Xem ai đã bày tỏ cảm xúc",
            null);
    assertEquals(
        "4 cảm xúc, Thích",
        FacebookAccessibilityHelper.filterContentDescription(
                reactionsBtn, reactionsBtn.getContentDescription())
            .toString());
  }

  @Test
  public void emptyLeafFeedPost_isNotHiddenAndSuggestedGroupCard_isGrouped() {
    AccessibilityNodeInfoCompat unhydratedPost =
        fbNode("android.view.ViewGroup", null, null);
    unhydratedPost.setClickable(true);
    unhydratedPost.setLongClickable(true);
    unhydratedPost.setFocusable(true);
    unhydratedPost.addAction(new AccessibilityActionCompat(1001, "Mở toàn bộ bài viết"));
    assertFalse(FacebookAccessibilityHelper.shouldHideNode(unhydratedPost));

    AccessibilityNodeInfo rawCard = AccessibilityNodeInfo.obtain();
    rawCard.setPackageName(FacebookAccessibilityHelper.FACEBOOK_PACKAGE);
    rawCard.setClassName("android.view.ViewGroup");
    rawCard.setClickable(true);
    rawCard.setFocusable(true);

    AccessibilityNodeInfo rawTitle = AccessibilityNodeInfo.obtain();
    rawTitle.setPackageName(FacebookAccessibilityHelper.FACEBOOK_PACKAGE);
    rawTitle.setClassName("android.view.ViewGroup");
    rawTitle.setText("Nhóm Công Nghệ");
    rawTitle.setHeading(true);

    AccessibilityNodeInfo rawMeta = AccessibilityNodeInfo.obtain();
    rawMeta.setPackageName(FacebookAccessibilityHelper.FACEBOOK_PACKAGE);
    rawMeta.setClassName("android.view.ViewGroup");
    rawMeta.setText("97K thành viên • 2 bài viết/ngày");

    AccessibilityNodeInfo rawJoin = AccessibilityNodeInfo.obtain();
    rawJoin.setPackageName(FacebookAccessibilityHelper.FACEBOOK_PACKAGE);
    rawJoin.setClassName("android.widget.Button");
    rawJoin.setContentDescription("Tham gia");
    rawJoin.setClickable(true);

    AccessibilityNodeInfo rawRemove = AccessibilityNodeInfo.obtain();
    rawRemove.setPackageName(FacebookAccessibilityHelper.FACEBOOK_PACKAGE);
    rawRemove.setClassName("android.widget.Button");
    rawRemove.setContentDescription("Gỡ");
    rawRemove.setClickable(true);

    org.robolectric.Shadows.shadowOf(rawCard).addChild(rawTitle);
    org.robolectric.Shadows.shadowOf(rawCard).addChild(rawMeta);
    org.robolectric.Shadows.shadowOf(rawCard).addChild(rawJoin);
    org.robolectric.Shadows.shadowOf(rawCard).addChild(rawRemove);

    AccessibilityNodeInfoCompat card = AccessibilityNodeInfoCompat.wrap(rawCard);
    assertTrue(FacebookAccessibilityHelper.isSuggestedGroupCard(card));
    assertTrue(FacebookAccessibilityHelper.isGroupedCard(card));
    assertTrue(FacebookAccessibilityHelper.shouldHideNode(AccessibilityNodeInfoCompat.wrap(rawJoin)));
    assertEquals(
        "Nhóm Công Nghệ, 97K thành viên, 2 bài viết/ngày",
        FacebookAccessibilityHelper.filterContentDescription(card, null).toString());
  }
}
