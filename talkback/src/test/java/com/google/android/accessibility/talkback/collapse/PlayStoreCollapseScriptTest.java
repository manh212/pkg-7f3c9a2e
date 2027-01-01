package com.google.android.accessibility.talkback.collapse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.Filter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import com.google.android.accessibility.test.FlaggedNodeShadow;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = FlaggedNodeShadow.class)
public class PlayStoreCollapseScriptTest {
  private static final String PACKAGE = PlayStoreCollapseScript.PACKAGE_NAME;
  private static final Map<String, CollapseScript> SCRIPTS =
      Map.of(PACKAGE, new PlayStoreCollapseScript());

  @Test
  public void browseAndSearchRowsHaveOneStopWithOnlyTheirOwnActions() {
    AccessibilityNodeInfoCompat list = list();
    AccessibilityNodeInfoCompat shopee =
        row(list, "Shopee 12.12\nMua sắm\nChợ trực tuyến\nĐã cài đặt\n");
    AccessibilityNodeInfoCompat tiktok = row(list,
        "TikTok Lite\nTikTok Pte. Ltd.\nXã hội\nXếp hạng theo sao: 4,1\n7,3 MB\n");
    AccessibilityNodeInfoCompat expand = button(tiktok, "Mở rộng nội dung của TikTok Lite");
    AccessibilityNodeInfoCompat another = row(list, "Ví dụ\nXếp hạng theo sao: 4,0\n18 MB\n");
    button(another, "Mở rộng nội dung của Ví dụ");

    CollapsedItem installed = match(shopee);
    CollapsedItem result = match(tiktok);
    assertNotNull(installed);
    assertNotNull(result);
    assertEquals("Shopee 12.12, đã cài đặt", installed.composedLabel());
    assertEquals("TikTok Lite, 4,1 sao, 7,3 MB", result.composedLabel());
    assertEquals(tiktok, result.representative());
    assertEquals(List.of("Mở rộng nội dung"), labels(result));
    assertEquals(expand, result.actions().get(0).node);
    assertEquals(tiktok, CollapseEngine.matchContaining(expand, SCRIPTS).representative());
    var filter = CollapseEngine.composeNodeFilter(Filter.node(node -> true), SCRIPTS);
    assertTrue(filter.accept(tiktok));
    assertFalse(filter.accept(expand));
  }

  @Test
  public void installIsAnActionInAListAndThePrimaryButtonOnTheDetailsPage() {
    AccessibilityNodeInfoCompat list = list();
    AccessibilityNodeInfoCompat app = row(list, "My Drama\nHoly Water\nXếp hạng theo sao: 4,0\n");
    AccessibilityNodeInfoCompat installOnCard = button(app, "Cài đặt");
    AccessibilityNodeInfoCompat otherDevice = button(installOnCard, "Cài đặt trên thiết bị khác");
    CollapsedItem cardItem = match(app);
    assertNotNull(cardItem);
    assertEquals(List.of("Cài đặt", "Cài đặt trên thiết bị khác"), labels(cardItem));
    assertEquals(installOnCard, cardItem.actions().get(0).node);
    assertEquals(otherDevice, cardItem.actions().get(1).node);

    AccessibilityNodeInfoCompat details = list();
    AccessibilityNodeInfoCompat install = button(details, "Cài đặt");
    AccessibilityNodeInfoCompat choose = button(install, "Cài đặt trên thiết bị khác");
    CollapsedItem installItem = match(install);
    assertNotNull(installItem);
    assertEquals(install, installItem.representative());
    assertNull(installItem.activationTarget());
    assertEquals("Cài đặt", installItem.composedLabel());
    assertEquals(List.of("Chọn một thiết bị"), labels(installItem));
    assertEquals(choose, installItem.actions().get(0).node);
    assertEquals(app, CollapseEngine.matchContaining(installOnCard, SCRIPTS).representative());
  }

  @Test
  public void updateAndRetryAreDistinctFromUpdateAll() {
    AccessibilityNodeInfoCompat screen = node(null, "android.view.View", false, null);
    screen.setPackageName(PACKAGE);
    AccessibilityNodeInfoCompat list = node(screen, "android.widget.ListView", false, null);
    list.setScrollable(true);
    AccessibilityNodeInfoCompat updateAll = button(screen, "Cập nhật tất cả");
    AccessibilityNodeInfoCompat tiktok = row(list, "TikTok\nKhông thể cập nhật\n");
    AccessibilityNodeInfoCompat retry = node(tiktok, "android.widget.ImageView", true, "Thử lại");
    AccessibilityNodeInfoCompat files = row(list, "Files by Google\n1,9 MB\nCập nhật vào 15 thg 11\n");
    AccessibilityNodeInfoCompat expand = node(files, "android.view.View", true, "Nút mở rộng");
    AccessibilityNodeInfoCompat update = button(files, "Cập nhật");

    CollapsedItem fileItem = match(files);
    CollapsedItem failedItem = match(tiktok);
    CollapsedItem allItem = match(updateAll);
    assertNotNull(fileItem);
    assertNotNull(failedItem);
    assertNotNull(allItem);
    assertEquals("Files by Google, 1,9 MB", fileItem.composedLabel());
    assertEquals(List.of("Cập nhật", "Mở rộng thông tin cập nhật"), labels(fileItem));
    assertEquals(update, fileItem.actions().get(0).node);
    assertEquals(expand, fileItem.actions().get(1).node);
    assertEquals("TikTok, không thể cập nhật", failedItem.composedLabel());
    assertEquals(List.of("Thử lại"), labels(failedItem));
    assertEquals(retry, failedItem.actions().get(0).node);
    assertEquals("Cập nhật tất cả", allItem.composedLabel());
    assertTrue(allItem.actions().isEmpty());
  }

  @Test
  public void reviewCombinesTextAndKeepsVoteStateAndNativeTargets() {
    AccessibilityNodeInfoCompat review = node(list(), "android.view.View", false, null);
    text(review, "Người đánh giá");
    AccessibilityNodeInfoCompat options = node(review, "android.widget.Button", true, "Tùy chọn");
    node(review, "android.view.View", false, "Xếp hạng sao: 5.0");
    text(review, "17/9/26");
    AccessibilityNodeInfoCompat body = button(review, "Rất tuyệt vời");
    text(review, "4 người thấy bài đánh giá này hữu ích");
    text(review, "Bài đánh giá này có hữu ích không?");
    AccessibilityNodeInfoCompat yes = button(review, "Có");
    yes.setCheckable(true);
    yes.setChecked(true);
    AccessibilityNodeInfoCompat no = button(review, "Không");
    no.setCheckable(true);
    AccessibilityNodeInfoCompat reply = node(review, "android.view.View", false, null);
    text(reply, "Nhà phát triển");
    text(reply, "18/9/26");
    text(reply, "Cảm ơn bạn");

    CollapsedItem item = match(review);
    assertNotNull(item);
    assertEquals(body, item.representative());
    assertEquals("Người đánh giá, 5 sao, 17/9/26, Rất tuyệt vời, 4 người thấy hữu ích",
        item.composedLabel());
    assertEquals(List.of("Đánh dấu hữu ích, đã chọn", "Đánh dấu không hữu ích",
        "Tùy chọn bài đánh giá", "Đọc phản hồi của nhà phát triển"), labels(item));
    assertEquals(yes, item.actions().get(0).node);
    assertTrue(item.actions().get(0).checkable);
    assertEquals(no, item.actions().get(1).node);
    assertEquals(options, item.actions().get(2).node);
    assertEquals("Nhà phát triển, 18/9/26, Cảm ơn bạn", item.actions().get(3).speech);
  }

  @Test
  public void detailMediaAndHeadingsRetainTheCorrectClickTargets() {
    AccessibilityNodeInfoCompat list = list();
    AccessibilityNodeInfoCompat media = node(list, "android.view.View", false, null);
    node(media, "android.view.View", false, "Xem đoạn giới thiệu \"Ví dụ\"");
    node(media, "android.view.View", false, "Xem đoạn giới thiệu \"Ví dụ\"");
    AccessibilityNodeInfoCompat play = node(media, "android.widget.ImageView", true,
        "Phát đoạn giới thiệu");
    AccessibilityNodeInfoCompat photo =
        node(list, "android.view.View", true, "Ảnh chụp màn hình \"1\" trên \"6\"");
    AccessibilityNodeInfoCompat heading = node(list, "android.view.View", true, null);
    heading.setHeading(true);
    AccessibilityNodeInfoCompat title = text(heading, "An toàn dữ liệu");
    title.setHeading(true);
    AccessibilityNodeInfoCompat open = node(heading, "android.widget.Button", true,
        "Tìm hiểu thêm về mục an toàn dữ liệu");

    assertEquals(play, match(media).representative());
    assertEquals("Ảnh chụp màn hình 1 trên 6", match(photo).composedLabel());
    assertEquals(open, match(heading).activationTarget());
    assertEquals("An toàn dữ liệu", match(heading).composedLabel());
  }

  @Test
  public void quickInfoGroupsVisibleFactsWithoutLosingRatingsOrAgeControls() {
    AccessibilityNodeInfoCompat stats =
        node(list(), "android.widget.HorizontalScrollView", false, null);
    stats.setScrollable(true);
    AccessibilityNodeInfoCompat rating =
        node(stats, "android.view.View", true, "Xếp hạng trung bình 4,2 sao trong 1 triệu bài đánh giá");
    node(stats, "android.view.View", false, "158 MB");
    AccessibilityNodeInfoCompat age =
        node(stats, "android.view.View", true, "Mức phân loại nội dung 3 tuổi trở lên");
    node(stats, "android.view.View", false, "Đã tải xuống hơn 100 triệu lượt");

    CollapsedItem item = match(stats);
    assertNotNull(item);
    assertEquals(rating, item.representative());
    assertEquals("4,2 sao, 1 triệu bài đánh giá, 158 MB, từ 3 tuổi, hơn 100 triệu lượt tải",
        item.composedLabel());
    assertEquals(List.of("Xem đánh giá", "Xem phân loại độ tuổi"), labels(item));
    assertEquals(age, item.actions().get(1).node);
  }

  @Test
  public void unknownControlsAndOtherPackagesKeepTheirNativeTraversal() {
    AccessibilityNodeInfoCompat list = list();
    AccessibilityNodeInfoCompat unknown = row(list, "Ví dụ\n4X\n18 MB\n");
    AccessibilityNodeInfoCompat unnamed = button(unknown, "");
    assertNull(match(unknown));
    assertTrue(CollapseEngine.composeNodeFilter(Filter.node(node -> true), SCRIPTS).accept(unnamed));
    AccessibilityNodeInfoCompat foreignList = list();
    foreignList.setPackageName("com.example.other");
    assertNull(match(row(foreignList, "Ví dụ\nĐã cài đặt\n")));
  }

  private static AccessibilityNodeInfoCompat list() {
    AccessibilityNodeInfoCompat list = node(null, "android.widget.ListView", false, null);
    list.setPackageName(PACKAGE);
    list.setScrollable(true);
    return list;
  }

  private static AccessibilityNodeInfoCompat row(AccessibilityNodeInfoCompat list, String label) {
    AccessibilityNodeInfoCompat row = node(list, "android.view.View", true, null);
    node(row, "android.view.View", false, label);
    return row;
  }

  private static AccessibilityNodeInfoCompat button(AccessibilityNodeInfoCompat parent, String label) {
    AccessibilityNodeInfoCompat button = node(parent, "android.view.View", true, null);
    node(button, "android.view.View", false, label);
    return button;
  }

  private static AccessibilityNodeInfoCompat text(AccessibilityNodeInfoCompat parent, String value) {
    AccessibilityNodeInfoCompat text = node(parent, "android.widget.TextView", false, null);
    text.setText(value);
    return text;
  }

  private static AccessibilityNodeInfoCompat node(AccessibilityNodeInfoCompat parent,
      String className, boolean clickable, String description) {
    AccessibilityNodeInfoCompat node = CollapseTestTrees.node(parent, className);
    node.setEnabled(true);
    node.setClickable(clickable);
    node.setFocusable(clickable);
    node.setContentDescription(description);
    return node;
  }

  private static CollapsedItem match(AccessibilityNodeInfoCompat row) {
    return CollapseEngine.matchItemRoot(row, SCRIPTS);
  }

  private static List<String> labels(CollapsedItem item) {
    List<String> labels = new ArrayList<>();
    for (CollapsedItem.ChildAction action : item.actions()) {
      labels.add(action.label.toString());
    }
    return labels;
  }
}
