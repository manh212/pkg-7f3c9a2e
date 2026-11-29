package com.google.android.accessibility.talkback.collapse;

import static com.google.android.accessibility.talkback.collapse.PlayStoreNodes.children;
import static com.google.android.accessibility.talkback.collapse.PlayStoreNodes.click;
import static com.google.android.accessibility.talkback.collapse.PlayStoreNodes.controlLabel;
import static com.google.android.accessibility.talkback.collapse.PlayStoreNodes.item;
import static com.google.android.accessibility.talkback.collapse.PlayStoreNodes.key;
import static com.google.android.accessibility.talkback.collapse.PlayStoreNodes.label;
import static com.google.android.accessibility.talkback.collapse.PlayStoreNodes.unique;

import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.collapse.CollapsedItem.ChildAction;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import org.checkerframework.checker.nullness.qual.Nullable;

final class PlayStoreCollapseScript extends CollapseScript {
  static final String PACKAGE_NAME = "com.android.vending";
  private static final String HORIZONTAL_SCROLL = "android.widget.HorizontalScrollView";
  private static final java.util.regex.Pattern SCREENSHOT =
      java.util.regex.Pattern.compile("^ảnh chụp màn hình [”\"“]?(\\d+)[”\"“]? trên [”\"“]?(\\d+)[”\"“]?$");
  private static final Set<String> SECTION_TITLES = Set.of(
      "về ứng dụng này", "an toàn dữ liệu", "điểm xếp hạng và bài đánh giá", "đề xuất cho bạn");

  PlayStoreCollapseScript() {
    super(PACKAGE_NAME, Pattern.APP_TREE, 8);
  }

  @Override
  protected boolean isCandidateRoot(AccessibilityNodeInfoCompat node) {
    boolean horizontal = HORIZONTAL_SCROLL.contentEquals(String.valueOf(node.getClassName()));
    if (!node.isVisibleToUser() || !node.isEnabled() || AccessibilityNodeInfoUtils.isTextSelectable(node)
        || node.getChildCount() > 12 || (node.isScrollable() && !horizontal)) {
      return false;
    }
    if (node.getChildCount() == 0) {
      return node.isClickable() && SCREENSHOT.matcher(key(label(node))).matches();
    }
    return node.isClickable() || CollapseEngine.isCollectionItem(node) || horizontal
        || children(node).stream().anyMatch(child ->
            isTrailerLabel(key(label(child))) || PlayStoreDetails.isPrivacyIntroduction(child));
  }

  @Override
  protected @Nullable CollapsedItem resolveAppTree(ItemScan scan) {
    if (scan.hasScrollableDescendant() || scan.hasSeekControlDescendant()) {
      return null;
    }
    if (scan.itemRoot().isScrollable()) {
      return PlayStoreDetails.quickInfo(scan);
    }
    CollapsedItem result = PlayStoreRows.app(scan);
    if (result == null) {
      result = PlayStoreRows.review(scan);
    }
    if (result == null) {
      result = sectionHeading(scan);
    }
    if (result == null) {
      result = PlayStoreDetails.resolve(scan);
    }
    if (result == null) {
      result = media(scan);
    }
    return result == null ? standaloneControl(scan) : result;
  }

  private static @Nullable CollapsedItem sectionHeading(ItemScan scan) {
    AccessibilityNodeInfoCompat root = scan.itemRoot();
    if (!root.isClickable() || !AccessibilityNodeInfoUtils.isHeading(root)) {
      return null;
    }
    List<AccessibilityNodeInfoCompat> parts = children(root);
    AccessibilityNodeInfoCompat title = unique(
        parts, node -> AccessibilityNodeInfoUtils.isHeading(node) && SECTION_TITLES.contains(key(label(node))));
    if (title == null) {
      return null;
    }
    String titleKey = key(label(title));
    AccessibilityNodeInfoCompat open = unique(
        parts, node -> node.isClickable() && isSectionButton(titleKey, key(label(node))));
    return open == null ? null : item(scan, root, label(title), open, List.of());
  }

  private static boolean isSectionButton(String section, String button) {
    return switch (section) {
      case "về ứng dụng này" -> button.equals("tìm hiểu thêm về ứng dụng này");
      case "an toàn dữ liệu" -> button.equals("tìm hiểu thêm về mục an toàn dữ liệu");
      case "điểm xếp hạng và bài đánh giá" -> button.equals("xem tất cả điểm xếp hạng và bài đánh giá");
      case "đề xuất cho bạn" -> button.equals("kết quả khác cho đề xuất cho bạn");
      default -> false;
    };
  }

  private static @Nullable CollapsedItem media(ItemScan scan) {
    AccessibilityNodeInfoCompat root = scan.itemRoot();
    Matcher photo = SCREENSHOT.matcher(key(label(root)));
    if (root.isClickable() && photo.matches()) {
      return item(scan, root, "Ảnh chụp màn hình " + photo.group(1) + " trên " + photo.group(2),
          null, List.of());
    }
    List<AccessibilityNodeInfoCompat> parts = children(root);
    AccessibilityNodeInfoCompat play = unique(
        parts, node -> node.isClickable() && key(label(node)).equals("phát đoạn giới thiệu"));
    if (play == null || parts.stream().noneMatch(node -> isTrailerLabel(key(label(node))))) {
      return null;
    }
    return item(scan, play, "Phát đoạn giới thiệu", null, List.of());
  }

  private static boolean isTrailerLabel(String label) {
    return label.startsWith("xem đoạn giới thiệu ");
  }

  private static @Nullable CollapsedItem standaloneControl(ItemScan scan) {
    AccessibilityNodeInfoCompat root = scan.itemRoot();
    if (!root.isClickable() || !root.isFocusable()) {
      return null;
    }
    String control = controlLabel(root);
    String name = key(control);
    String spoken = switch (name) {
      case "điều hướng lên" -> "Quay lại";
      case "cập nhật tất cả" -> "Cập nhật tất cả";
      case "tùy chọn khác" -> "Tùy chọn khác";
      case "tìm trên google play", "tìm kiếm bằng giọng nói" -> control;
      default -> "";
    };
    if (!spoken.isEmpty()) {
      return item(scan, root, spoken, null, List.of());
    }
    if (root.isCheckable() && (hasFilterAction(root) || name.startsWith("thẻ "))) {
      String filterName = name.startsWith("thẻ ") ? control.substring(4) : control;
      if (key(filterName).equals("ai")) {
        filterName = "AI";
      }
      String state = root.isChecked() || root.isSelected()
          || key(root.getStateDescription()).equals("đã chọn") ? "đã chọn" : "chưa chọn";
      return item(scan, root, filterName + ", " + state, null, List.of());
    }
    if (!control.isEmpty() && isQuery(root)) {
      return item(scan, root, "Tìm kiếm, " + control, null, List.of());
    }
    return null;
  }

  private static boolean hasFilterAction(AccessibilityNodeInfoCompat node) {
    return node.getActionList().stream().anyMatch(action -> {
      String name = key(action.getLabel());
      return name.equals("thay đổi bộ lọc") || name.equals("bật/tắt bộ lọc");
    });
  }

  private static boolean isQuery(AccessibilityNodeInfoCompat node) {
    List<AccessibilityNodeInfoCompat> parts = children(node);
    if (parts.size() != 1 || parts.get(0).getText() == null || parts.get(0).isClickable()) {
      return false;
    }
    AccessibilityNodeInfoCompat wrapper = node.getParent();
    if (wrapper == null || wrapper.getChildCount() != 1) {
      return false;
    }
    AccessibilityNodeInfoCompat toolbar = wrapper.getParent();
    if (toolbar == null || toolbar.getChildCount() != 4) {
      return false;
    }
    List<String> controls = new ArrayList<>();
    for (AccessibilityNodeInfoCompat section : children(toolbar)) {
      if (section.getChildCount() == 1) {
        AccessibilityNodeInfoCompat button = section.getChild(0);
        if (button != null && button.isClickable()) {
          controls.add(key(controlLabel(button)));
        }
      }
    }
    return controls.containsAll(List.of("điều hướng lên", "tìm trên google play",
        "tìm kiếm bằng giọng nói"));
  }
}
