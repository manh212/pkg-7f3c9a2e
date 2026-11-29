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
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.checkerframework.checker.nullness.qual.Nullable;

final class PlayStoreRows {
  private static final Pattern LIST_STARS =
      Pattern.compile("^(?:xếp hạng theo sao|star rating):?\\s+([0-5](?:[,.]\\d+)?)$");
  private static final Pattern REVIEW_STARS =
      Pattern.compile("^(?:xếp hạng sao|star rating):?\\s+([1-5])(?:[,.]0)?$");

  private PlayStoreRows() {}

  static @Nullable CollapsedItem app(ItemScan scan) {
    AccessibilityNodeInfoCompat row = scan.itemRoot();
    if (!row.isClickable() || !row.isFocusable() || !label(row).isEmpty()
        || !CollapseEngine.isCollectionItem(row)) {
      return null;
    }
    AccessibilityNodeInfoCompat metadata = unique(children(row), PlayStoreRows::isAppMetadata);
    if (metadata == null) {
      return null;
    }
    String[] lines = appLines(metadata);
    String title = lines[0];
    String state = "";
    String stars = "";
    String size = "";
    boolean recognizableApp = false;
    for (int i = 1; i < lines.length; i++) {
      String field = key(lines[i]);
      Matcher rating = LIST_STARS.matcher(field);
      if (field.equals("đã cài đặt") || field.equals("installed")) {
        state = "đã cài đặt";
      } else if (field.equals("không thể cập nhật") || field.equals("can't update")) {
        state = "không thể cập nhật";
      } else if (rating.matches()) {
        stars = rating.group(1).replace('.', ',') + " sao";
      } else if (PlayStoreNodes.SIZE.matcher(field).matches()) {
        size = lines[i];
      } else if (field.startsWith("cập nhật vào ") || field.startsWith("updated on ")) {
        recognizableApp = true;
      }
    }
    List<ChildAction> actions = new ArrayList<>();
    addAction(scan, actions, "Cập nhật", value -> value.equals("cập nhật") || value.equals("update"));
    addAction(scan, actions, "Thử lại", value -> value.equals("thử lại") || value.equals("retry"));
    addAction(scan, actions, "Cài đặt", PlayStoreRows::isInstall);
    addAction(scan, actions, "Cài đặt trên thiết bị khác", PlayStoreRows::isOtherDevice);
    addAction(
        scan, actions, "Mở rộng thông tin cập nhật",
        value -> value.equals("nút mở rộng") || value.equals("expand button"));
    addAction(
        scan, actions, "Mở rộng nội dung",
        value -> value.equals("mở rộng nội dung của " + key(title))
            || value.equals("expand content for " + key(title)));
    addAction(
        scan, actions, "Thu gọn nội dung",
        value -> value.equals("thu gọn nội dung của " + key(title))
            || value.equals("collapse content for " + key(title)));
    if (!recognizableApp && state.isEmpty() && stars.isEmpty() && size.isEmpty()
        && actions.isEmpty()) {
      return null;
    }
    List<String> announcement = new ArrayList<>();
    announcement.add(title);
    if (!state.isEmpty()) {
      announcement.add(state);
    } else {
      if (!stars.isEmpty()) {
        announcement.add(stars);
      }
      if (!size.isEmpty()) {
        announcement.add(size);
      }
    }
    return item(scan, row, String.join(", ", announcement), null, actions);
  }

  static boolean isAppMetadata(AccessibilityNodeInfoCompat node) {
    String[] lines = appLines(node);
    return !node.isClickable() && node.getChildCount() == 0 && node.getContentDescription() != null
        && lines.length >= 2 && !lines[0].isEmpty();
  }

  private static String[] appLines(AccessibilityNodeInfoCompat node) {
    return label(node).split("\\s*\\R\\s*");
  }

  static boolean isInstall(String value) {
    return value.equals("cài đặt") || value.equals("install");
  }

  static boolean isOtherDevice(String value) {
    return value.equals("cài đặt trên thiết bị khác")
        || value.equals("install on another device")
        || value.equals("install on more devices");
  }

  private static void addAction(
      ItemScan scan, List<ChildAction> actions, String title,
      Predicate<String> matches) {
    AccessibilityNodeInfoCompat target = unique(
        scan.clickables(), node -> node.isEnabled() && matches.test(key(controlLabel(node))));
    if (target != null) {
      actions.add(click(target, title));
    }
  }

  static @Nullable CollapsedItem review(ItemScan scan) {
    AccessibilityNodeInfoCompat row = scan.itemRoot();
    List<AccessibilityNodeInfoCompat> fields = children(row);
    AccessibilityNodeInfoCompat options = unique(
        fields, node -> node.isClickable() && key(label(node)).equals("tùy chọn"));
    AccessibilityNodeInfoCompat rating =
        unique(fields, node -> REVIEW_STARS.matcher(key(label(node))).matches());
    AccessibilityNodeInfoCompat date =
        unique(fields, node -> PlayStoreNodes.DATE.matcher(label(node)).matches());
    AccessibilityNodeInfoCompat yes = vote(fields, "có");
    AccessibilityNodeInfoCompat no = vote(fields, "không");
    if (options == null || rating == null || date == null || yes == null || no == null) {
      return null;
    }
    int optionIndex = fields.indexOf(options);
    int dateIndex = fields.indexOf(date);
    int voteIndex = Math.min(fields.indexOf(yes), fields.indexOf(no));
    if (optionIndex < 1 || optionIndex >= dateIndex || dateIndex >= voteIndex) {
      return null;
    }
    String author = label(fields.get(optionIndex - 1));
    AccessibilityNodeInfoCompat body = unique(
        fields.subList(dateIndex + 1, voteIndex),
        node -> node.isClickable() && !controlLabel(node).isEmpty());
    if (author.isEmpty() || body == null) {
      return null;
    }
    Matcher score = REVIEW_STARS.matcher(key(label(rating)));
    if (!score.matches()) {
      return null;
    }
    List<String> summary = new ArrayList<>(
        List.of(author, score.group(1) + " sao", label(date), controlLabel(body)));
    AccessibilityNodeInfoCompat count = unique(
        fields, node -> key(label(node)).contains("người thấy bài đánh giá này hữu ích"));
    if (count != null) {
      summary.add(label(count).replace("bài đánh giá này ", ""));
    }
    List<ChildAction> actions = new ArrayList<>();
    actions.add(voteAction(yes, "Đánh dấu hữu ích"));
    actions.add(voteAction(no, "Đánh dấu không hữu ích"));
    actions.add(click(options, "Tùy chọn bài đánh giá"));
    addDeveloperReply(fields, Math.max(fields.indexOf(yes), fields.indexOf(no)), body, actions);
    return item(scan, body, String.join(", ", summary), null, actions);
  }

  private static @Nullable AccessibilityNodeInfoCompat vote(
      List<AccessibilityNodeInfoCompat> fields, String name) {
    return unique(fields, node -> node.isEnabled() && node.isClickable() && node.isCheckable()
        && key(controlLabel(node)).equals(name));
  }

  private static ChildAction voteAction(AccessibilityNodeInfoCompat node, String name) {
    boolean selected = node.isChecked() || node.isSelected()
        || key(node.getStateDescription()).equals("đã chọn");
    return ChildAction.vote(node, selected ? name + ", đã chọn" : name);
  }

  private static void addDeveloperReply(
      List<AccessibilityNodeInfoCompat> fields, int lastVote,
      AccessibilityNodeInfoCompat body, List<ChildAction> actions) {
    if (lastVote + 2 != fields.size()) {
      return;
    }
    List<AccessibilityNodeInfoCompat> reply = children(fields.get(lastVote + 1));
    if (reply.size() != 3 || label(reply.get(0)).isEmpty()
        || !PlayStoreNodes.DATE.matcher(label(reply.get(1))).matches()) {
      return;
    }
    AccessibilityNodeInfoCompat text = reply.get(2);
    String message = controlLabel(text);
    if (message.isEmpty()) {
      return;
    }
    actions.add(ChildAction.speak(
        body, "Đọc phản hồi của nhà phát triển",
        String.join(", ", label(reply.get(0)), label(reply.get(1)), message)));
    if (text.isClickable()) {
      actions.add(click(text, "Mở phản hồi của nhà phát triển"));
    }
  }
}
