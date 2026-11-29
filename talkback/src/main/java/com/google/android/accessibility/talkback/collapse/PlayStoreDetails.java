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
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.checkerframework.checker.nullness.qual.Nullable;

final class PlayStoreDetails {
  private static final Pattern RATING =
      Pattern.compile("^xếp hạng trung bình ([0-5](?:[,.]\\d+)? sao) trong (.+ bài đánh giá)$");
  private static final Pattern AGE = Pattern.compile("^mức phân loại nội dung (\\d+) tuổi trở lên$");
  private static final Pattern DOWNLOADS = Pattern.compile("^đã tải xuống (.+) lượt$");
  private static final Pattern SCORE = Pattern.compile("^xếp hạng trung bình:\\s*([0-5](?:[,.]\\d+)?)$");
  private static final Pattern DISTRIBUTION = Pattern.compile("^[1-5] sao:\\s*\\d+%$");

  private PlayStoreDetails() {}

  static @Nullable CollapsedItem resolve(ItemScan scan) {
    CollapsedItem result = installButton(scan);
    if (result == null) {
      result = appTitle(scan);
    }
    if (result == null) {
      result = ratingSummary(scan);
    }
    if (result == null) {
      result = offer(scan);
    }
    return result == null ? privacyOrPolicy(scan) : result;
  }

  private static @Nullable CollapsedItem installButton(ItemScan scan) {
    AccessibilityNodeInfoCompat root = scan.itemRoot();
    AccessibilityNodeInfoCompat parent = root.getParent();
    if (!root.isClickable() || !root.isFocusable() || parent == null || !parent.isScrollable()
        || !PlayStoreRows.isInstall(key(controlLabel(root)))) {
      return null;
    }
    AccessibilityNodeInfoCompat other = unique(scan.clickables(),
        node -> node.isEnabled() && PlayStoreRows.isOtherDevice(key(controlLabel(node))));
    List<ChildAction> actions =
        other == null ? List.of() : List.of(click(other, "Chọn một thiết bị"));
    return item(scan, root, "Cài đặt", null, actions);
  }

  private static @Nullable CollapsedItem appTitle(ItemScan scan) {
    AccessibilityNodeInfoCompat root = scan.itemRoot();
    if (root.isClickable() || !CollapseEngine.isCollectionItem(root)) {
      return null;
    }
    List<AccessibilityNodeInfoCompat> fields = children(root);
    AccessibilityNodeInfoCompat developer = unique(
        fields, node -> node.isClickable() && !label(node).isEmpty());
    if (developer == null || fields.indexOf(developer) < 1) {
      return null;
    }
    AccessibilityNodeInfoCompat title = fields.get(fields.indexOf(developer) - 1);
    List<String> summary = new ArrayList<>();
    if (title.getText() == null || title.isClickable() || label(title).isEmpty()) {
      return null;
    }
    summary.add(label(title));
    for (AccessibilityNodeInfoCompat field : fields.subList(fields.indexOf(developer) + 1, fields.size())) {
      String text = key(label(field));
      if (text.equals("chứa quảng cáo")) {
        summary.add("có quảng cáo");
      } else if (text.equals("mua hàng trong ứng dụng")) {
        summary.add(text);
      } else if (!text.isEmpty()) {
        return null;
      }
    }
    if (summary.size() == 1 && !hasDetailInfoSibling(root)) {
      return null;
    }
    return item(scan, title, String.join(", ", summary), null,
        List.of(click(developer, "Xem nhà phát triển " + label(developer))));
  }

  private static boolean hasDetailInfoSibling(AccessibilityNodeInfoCompat root) {
    AccessibilityNodeInfoCompat parent = root.getParent();
    if (parent == null) {
      return false;
    }
    for (AccessibilityNodeInfoCompat sibling : children(parent)) {
      if (sibling.isScrollable() && children(sibling).stream().anyMatch(
          node -> RATING.matcher(key(label(node))).matches())) {
        return true;
      }
    }
    return false;
  }

  static @Nullable CollapsedItem quickInfo(ItemScan scan) {
    AccessibilityNodeInfoCompat root = scan.itemRoot();
    if (!"android.widget.HorizontalScrollView".contentEquals(String.valueOf(root.getClassName()))) {
      return null;
    }
    List<AccessibilityNodeInfoCompat> fields = children(root);
    if (fields.size() != 4) {
      return null;
    }
    AccessibilityNodeInfoCompat rating = fields.get(0);
    AccessibilityNodeInfoCompat age = fields.get(2);
    Matcher stars = RATING.matcher(key(label(rating)));
    Matcher years = AGE.matcher(key(label(age)));
    Matcher downloads = DOWNLOADS.matcher(key(label(fields.get(3))));
    String size = label(fields.get(1));
    if (!stars.matches() || !years.matches() || !downloads.matches()
        || !PlayStoreNodes.SIZE.matcher(size).matches() || !rating.isClickable()
        || !age.isClickable()) {
      return null;
    }
    return item(scan, rating,
        String.join(", ", stars.group(1), stars.group(2), size, "từ " + years.group(1) + " tuổi",
            downloads.group(1) + " lượt tải"),
        null, List.of(click(rating, "Xem đánh giá"), click(age, "Xem phân loại độ tuổi")));
  }

  private static @Nullable CollapsedItem ratingSummary(ItemScan scan) {
    AccessibilityNodeInfoCompat root = scan.itemRoot();
    List<AccessibilityNodeInfoCompat> parts = children(root);
    if (!root.isClickable() || parts.size() < 7) {
      return null;
    }
    Matcher score = SCORE.matcher(key(label(parts.get(0))));
    AccessibilityNodeInfoCompat count = unique(
        parts, node -> key(label(node)).matches("^[\\d.,\\s]+ bài đánh giá$"));
    if (!score.matches() || count == null) {
      return null;
    }
    List<String> distribution = new ArrayList<>();
    for (AccessibilityNodeInfoCompat part : parts) {
      String value = key(label(part));
      if (DISTRIBUTION.matcher(value).matches()) {
        distribution.add(value.replace(":", ","));
      } else if (part.getContentDescription() != null
          && !part.equals(parts.get(0)) && !part.equals(count) && !value.isEmpty()) {
        return null;
      }
    }
    if (distribution.size() != 5) {
      return null;
    }
    return item(scan, root, score.group(1) + " sao, " + label(count), null,
        List.of(ChildAction.speak(root, "Đọc phân bố số sao", String.join(", ", distribution))));
  }

  private static @Nullable CollapsedItem offer(ItemScan scan) {
    AccessibilityNodeInfoCompat root = scan.itemRoot();
    if (!root.isClickable() || !root.isLongClickable() || root.getChildCount() != 1) {
      return null;
    }
    AccessibilityNodeInfoCompat expiry = unique(scan.descendants(),
        node -> node.isVisibleToUser() && key(label(node)).startsWith("hết hạn sau "));
    if (expiry == null) {
      return null;
    }
    AccessibilityNodeInfoCompat title = unique(scan.descendants(),
        node -> node.isVisibleToUser() && node.getText() != null && !node.equals(expiry)
            && !label(node).isEmpty() && !key(label(node)).equals("xem"));
    AccessibilityNodeInfoCompat open = unique(
        scan.clickables(), node -> key(controlLabel(node)).equals("xem"));
    if (title == null || open == null) {
      return null;
    }
    return item(scan, root, label(title) + ", " + key(label(expiry)), open, List.of());
  }

  private static @Nullable CollapsedItem privacyOrPolicy(ItemScan scan) {
    AccessibilityNodeInfoCompat root = scan.itemRoot();
    if (root.isClickable()) {
      String name = key(controlLabel(root));
      if (name.startsWith("điểm xếp hạng và bài đánh giá đã được xác minh")) {
        return item(scan, root, "Đánh giá đã xác minh từ người dùng cùng loại thiết bị",
            null, List.of());
      }
      if (name.equals("xem chi tiết") && isDataSafetyFooter(root)) {
        return item(scan, root, "Xem chi tiết an toàn dữ liệu", null, List.of());
      }
      return null;
    }
    AccessibilityNodeInfoCompat introduction =
        unique(children(root), PlayStoreDetails::isPrivacyIntroduction);
    AccessibilityNodeInfoCompat summary = unique(scan.descendants(), node -> node.isVisibleToUser()
        && key(label(node)).equals("không chia sẻ dữ liệu với bên thứ ba"));
    if (introduction == null || summary == null) {
      return null;
    }
    StringBuilder explanation = new StringBuilder(label(introduction));
    for (AccessibilityNodeInfoCompat node : scan.descendants()) {
      if (node.isVisibleToUser() && !node.equals(introduction) && !node.equals(summary)) {
        String text = label(node);
        if (!text.isEmpty()) {
          explanation.append(". ").append(text);
        }
      }
    }
    return item(scan, summary, label(summary), null,
        List.of(ChildAction.speak(summary, "Đọc thông tin an toàn dữ liệu", explanation.toString())));
  }

  static boolean isPrivacyIntroduction(AccessibilityNodeInfoCompat node) {
    return key(label(node)).startsWith("sự an toàn bắt đầu từ việc nắm được cách");
  }

  private static boolean isDataSafetyFooter(AccessibilityNodeInfoCompat node) {
    AccessibilityNodeInfoCompat parent = node.getParent();
    if (parent == null) {
      return false;
    }
    for (int i = 0; i < parent.getChildCount(); i++) {
      AccessibilityNodeInfoCompat sibling = parent.getChild(i);
      if (sibling != null) {
        String name = key(label(sibling));
        if (name.equals("có thể xoá tài khoản") || name.equals("có thể xóa tài khoản")) {
          return true;
        }
      }
    }
    return false;
  }
}
