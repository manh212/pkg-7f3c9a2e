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

import android.graphics.Rect;
import android.text.TextUtils;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import java.util.ArrayList;
import java.util.List;

/**
 * YouTube: a video item is one large button (title, duration, channel, views) with small child
 * buttons nested inside it (go to channel, menu). The large button stays the single stop; the
 * child buttons become actions. The menu button is expanded into the items of the video's own
 * overflow menu, declared by {@link #menuCatalog()}.
 */
final class YouTubeCollapseScript extends CollapseScript {
  static final String PACKAGE_NAME = "com.google.android.youtube";

  /** View id of the TextView carrying one row's label inside the open overflow-menu sheet. */
  private static final String MENU_ITEM_LABEL_VIEW_ID =
      "com.google.android.youtube:id/list_item_text";

  /**
   * Wording of the overflow button's description as recorded from YouTube's own live
   * trees: "Action menu for &lt;title&gt;", in Vietnamese "Trình đơn thao tác cho
   * &lt;tiêu đề&gt;". These are YouTube's words, not Meridian strings; the match is by
   * prefix because the video title follows.
   */
  private static final String[] MENU_DESCRIPTION_PREFIXES = {
    "Action menu",
    "Trình đơn thao tác",
    "Menu tác vụ",
    "Tùy chọn khác",
    "Thêm tùy chọn",
    "More options",
  };

  /** Wording of the neighbouring go-to-channel button's description, from the same trees. */
  private static final String[] CHANNEL_DESCRIPTION_PREFIXES = {
    "Go to channel", "Chuyển đến kênh", "Truy cập kênh",
  };

  /** Known inline feed action buttons that may sit between the channel and overflow buttons. */
  private static final String[] FEED_ACTION_DESCRIPTION_PREFIXES = {
    "Like",
    "Dislike",
    "Comment",
    "Comments",
    "Save to",
    "Share",
    "Subscribe",
    "Thích",
    "Không thích",
    "Bình luận",
    "Lưu vào",
    "Chia sẻ",
    "Đăng ký",
  };

  /**
   * YouTube's own wording for the Watch later menu item in its two states, recorded from the
   * live sheet dump and the device: the item reads "Lưu vào danh sách Xem sau" (also seen
   * without "danh sách") before the video is saved and "Xóa khỏi Xem sau" once it is; in
   * English, "Save to Watch later" / "Remove from Watch later". Only the state prefix flips —
   * every variant ends in the stable core "Xem sau" / "Watch later", which is what the toggle
   * match keys on. The neutral title the action is offered under lives in {@code
   * R.string.title_collapse_menu_watch_later}.
   */
  private static final String[] WATCH_LATER_STATE_VARIANTS = {
    "Lưu vào Xem sau",
    "Lưu vào danh sách Xem sau",
    "Xóa khỏi Xem sau",
    "Xóa khỏi danh sách Xem sau",
    "Save to Watch later",
    "Remove from Watch later",
  };

  private static final String[] WATCH_LATER_STATE_CORES = {"Xem sau", "Watch later"};

  /**
   * The same for the downloads item: "Tải xuống" / "Download" before the video is downloaded
   * and "Xóa khỏi danh sách video tải xuống" / "Remove from downloaded videos" (also worded
   * "Remove from downloads") once it is. Both states carry the stable core "tải xuống" /
   * "download".
   */
  private static final String[] DOWNLOAD_STATE_VARIANTS = {
    "Tải xuống",
    "Xóa khỏi danh sách video tải xuống",
    "Download",
    "Remove from downloaded videos",
    "Remove from downloads",
  };

  private static final String[] DOWNLOAD_STATE_CORES = {"tải xuống", "download"};

  private static final MenuCatalog MENU_CATALOG =
      new MenuCatalog(
          new MenuCatalog.Item[] {
            new MenuCatalog.Item(R.string.title_collapse_menu_play_on_device),
            new MenuCatalog.Item(R.string.title_collapse_menu_play_next),
            new MenuCatalog.Item(R.string.title_collapse_menu_play_last),
            new MenuCatalog.Item(
                R.string.title_collapse_menu_watch_later,
                WATCH_LATER_STATE_VARIANTS,
                WATCH_LATER_STATE_CORES),
            new MenuCatalog.Item(R.string.title_collapse_menu_save_to_playlist),
            new MenuCatalog.Item(
                R.string.title_collapse_menu_remove_download,
                DOWNLOAD_STATE_VARIANTS,
                DOWNLOAD_STATE_CORES),
            new MenuCatalog.Item(R.string.title_collapse_menu_share),
            new MenuCatalog.Item(R.string.title_collapse_menu_not_interested),
            new MenuCatalog.Item(R.string.title_collapse_menu_dont_recommend),
            new MenuCatalog.Item(R.string.title_collapse_menu_report),
            new MenuCatalog.Item(R.string.title_collapse_menu_youtube_music),
          },
          MENU_ITEM_LABEL_VIEW_ID,
          R.string.title_collapse_menu_open);

  YouTubeCollapseScript() {
    super(PACKAGE_NAME, Pattern.PRIMARY_CHILD, /* maxActions= */ 8);
  }

  @Override
  protected boolean isCandidateRoot(AccessibilityNodeInfoCompat node) {
    if (super.isCandidateRoot(node)) {
      return true;
    }
    AccessibilityNodeInfoCompat parent = node.getParent();
    if (parent == null || !parent.isScrollable()) {
      return false;
    }
    CharSequence parentClass = parent.getClassName();
    if (parentClass != null && parentClass.toString().endsWith("RecyclerView")) {
      return true;
    }
    String parentId = parent.getViewIdResourceName();
    return parentId != null && parentId.endsWith(":id/results");
  }

  @Override
  public float primaryMinAreaFraction() {
    return 0.45f;
  }

  @Override
  public MenuCatalog menuCatalog() {
    return MENU_CATALOG;
  }

  /**
   * The overflow button is identified by what YouTube calls it and by the company it keeps,
   * never by where it sits: on a feed row the button lives in the metadata strip under the
   * thumbnail, in the item's bottom half, so a position rule misses it there — and recorded
   * trees carry no bounds to check a position rule against anyway. Two signals, in order:
   *
   * <ol>
   *   <li>The button's spoken label carries YouTube's menu wording ({@link
   *       #MENU_DESCRIPTION_PREFIXES}).
   *   <li>Structure, for a menu wording that is not recorded: the button is the last of the
   *       item's secondary buttons in reading order and every secondary before it is a
   *       channel button. Anything less settled than that stays unidentified, and the
   *       engine's exactly-one gate then leaves the item's actions untouched.
   * </ol>
   */
  @Override
  public boolean isMenuButton(
      AccessibilityNodeInfoCompat node, AccessibilityNodeInfoCompat itemRoot) {
    CharSequence label = ItemScan.spokenLabel(node);
    if (startsWithAny(label, MENU_DESCRIPTION_PREFIXES)) {
      return true;
    }
    if (startsWithAny(label, CHANNEL_DESCRIPTION_PREFIXES)
        || startsWithAny(label, FEED_ACTION_DESCRIPTION_PREFIXES)) {
      return false;
    }
    return isLastSecondaryAfterChannelButtons(node, itemRoot);
  }

  private boolean isLastSecondaryAfterChannelButtons(
      AccessibilityNodeInfoCompat node, AccessibilityNodeInfoCompat itemRoot) {
    ItemScan scan = ItemScan.of(itemRoot);
    if (scan == null) {
      return false;
    }
    long itemArea = area(itemRoot);
    if (itemArea <= 0) {
      return false;
    }
    // Rebuild the engine's action set for this item — its primary first, then the labelled
    // small clickables with nested duplicates removed — so "last" is judged on the same
    // list the engine is about to expand, not on the raw scan.
    AccessibilityNodeInfoCompat primary = null;
    for (AccessibilityNodeInfoCompat candidate : scan.clickables()) {
      if ((double) area(candidate) >= primaryMinAreaFraction() * itemArea
          && !TextUtils.isEmpty(ItemScan.spokenLabel(candidate))) {
        if (primary != null) {
          return false;
        }
        primary = candidate;
      }
    }
    if (primary == null) {
      return false;
    }
    List<AccessibilityNodeInfoCompat> secondaries = new ArrayList<>();
    for (AccessibilityNodeInfoCompat candidate : scan.clickables()) {
      if (candidate.equals(primary)) {
        continue;
      }
      if (AccessibilityNodeInfoUtils.hasAncestor(primary, candidate)
          || TextUtils.isEmpty(ItemScan.spokenLabel(candidate))
          || (double) area(candidate) > auxMaxAreaFraction() * itemArea) {
        // The engine rejects an item carrying such a candidate outright, so no expansion
        // is in play for it either way.
        return false;
      }
      boolean nestedDuplicate = false;
      for (AccessibilityNodeInfoCompat earlier : secondaries) {
        if (TextUtils.equals(ItemScan.spokenLabel(earlier), ItemScan.spokenLabel(candidate))
            && AccessibilityNodeInfoUtils.hasAncestor(candidate, earlier)) {
          nestedDuplicate = true;
          break;
        }
      }
      if (!nestedDuplicate) {
        secondaries.add(candidate);
      }
    }
    if (secondaries.size() < 2 || !secondaries.get(secondaries.size() - 1).equals(node)) {
      return false;
    }
    boolean sawChannel = false;
    for (int i = 0; i < secondaries.size() - 1; i++) {
      CharSequence prevLabel = ItemScan.spokenLabel(secondaries.get(i));
      if (startsWithAny(prevLabel, CHANNEL_DESCRIPTION_PREFIXES)) {
        sawChannel = true;
      } else if (!startsWithAny(prevLabel, FEED_ACTION_DESCRIPTION_PREFIXES)) {
        return false;
      }
    }
    return sawChannel;
  }

  private static boolean startsWithAny(CharSequence label, String[] prefixes) {
    if (TextUtils.isEmpty(label)) {
      return false;
    }
    String text = label.toString();
    for (String prefix : prefixes) {
      if (text.startsWith(prefix)) {
        return true;
      }
    }
    return false;
  }

  private static long area(AccessibilityNodeInfoCompat node) {
    Rect bounds = new Rect();
    node.getBoundsInScreen(bounds);
    return (long) bounds.width() * bounds.height();
  }
}
