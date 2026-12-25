package com.google.android.accessibility.utils.input;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.input.GranularityIterator.LineIteratorMode;
import com.google.android.accessibility.utils.input.GranularityIterator.TextSegmentIterator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class GranularityIteratorLineTest {

  private static AccessibilityNodeInfoCompat contentDescriptionNode(String text) {
    AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
    info.setClassName("android.view.View");
    info.setContentDescription(text);
    return AccessibilityNodeInfoCompat.wrap(info);
  }

  private static List<String> collectForward(TextSegmentIterator iterator, String text) {
    List<String> result = new ArrayList<>();
    int cursor = 0;
    while (true) {
      int[] range = iterator.following(cursor);
      if (range == null) {
        break;
      }
      result.add(text.substring(range[0], range[1]));
      cursor = range[1];
    }
    return result;
  }

  private static List<String> collectBackward(TextSegmentIterator iterator, String text) {
    List<String> result = new ArrayList<>();
    int cursor = text.length();
    while (true) {
      int[] range = iterator.preceding(cursor);
      if (range == null) {
        break;
      }
      result.add(text.substring(range[0], range[1]));
      cursor = range[0];
    }
    Collections.reverse(result);
    return result;
  }

  @Test
  public void splitsExplicitNewlinesWhenTextLocationsUnavailable() {
    String text = "Dòng đầu tiên\nDòng thứ hai\r\nDòng thứ ba";
    AccessibilityNodeInfoCompat node = contentDescriptionNode(text);
    TextSegmentIterator iterator =
        GranularityIterator.getLineIterator(LineIteratorMode.EXCLUDE_NEWLINE, node, text);

    List<String> forward = collectForward(iterator, text);
    List<String> backward = collectBackward(iterator, text);

    assertEquals(List.of("Dòng đầu tiên", "Dòng thứ hai", "Dòng thứ ba"), forward);
    assertEquals(forward, backward);
  }

  @Test
  public void includesNewlinesWhenRequested() {
    String text = "Dòng 1\nDòng 2\n";
    AccessibilityNodeInfoCompat node = contentDescriptionNode(text);
    TextSegmentIterator iterator =
        GranularityIterator.getLineIterator(LineIteratorMode.INCLUDE_NEWLINE, node, text);

    List<String> forward = collectForward(iterator, text);
    List<String> backward = collectBackward(iterator, text);

    assertEquals(List.of("Dòng 1\n", "Dòng 2\n"), forward);
    assertEquals(forward, backward);
  }

  @Test
  public void keepsLongUnbrokenTextIntactWhenNoNewlineExists() {
    String text =
        "Em vừa thấy trên mạng một bài kêu thử nghiệm trò chuyện tự động, nên em cũng thử với hai"
            + " phiên bản khác nhau để kiểm tra xem phản hồi có tự nhiên hay không. Kết quả bất"
            + " ngờ là cả hai đều trả lời rất mạch lạc.";
    AccessibilityNodeInfoCompat node = contentDescriptionNode(text);
    TextSegmentIterator iterator =
        GranularityIterator.getLineIterator(LineIteratorMode.EXCLUDE_NEWLINE, node, text);

    List<String> forward = collectForward(iterator, text);
    List<String> backward = collectBackward(iterator, text);

    assertEquals(List.of(text), forward);
    assertEquals(forward, backward);
  }

  @Test
  public void handlesMidLineCursorForwardAndBackward() {
    String text = "Dòng một khá rõ\nDòng hai tiếp theo";
    AccessibilityNodeInfoCompat node = contentDescriptionNode(text);
    TextSegmentIterator iterator =
        GranularityIterator.getLineIterator(LineIteratorMode.EXCLUDE_NEWLINE, node, text);

    int[] after = iterator.following(5);
    assertNotNull(after);
    assertEquals("một khá rõ", text.substring(after[0], after[1]));

    int[] before = iterator.preceding(5);
    assertNotNull(before);
    assertEquals("Dòng ", text.substring(before[0], before[1]));
    assertNull(iterator.preceding(0));
    assertNull(iterator.following(text.length()));
  }

  @Test
  public void logicalLineIteratorSplitsStrictlyOnExplicitNewlines() {
    String text =
        "1. Rất nên khôi phục ngay (4 lệnh đang là cử chỉ mặc định nhưng bị ẩn)\n"
            + "Đọc giờ hiện tại (READ_CURRENT_TIME)\n"
            + "Tắt Meridian: Tắt nhanh trình đọc màn hình bằng cử chỉ.";
    TextSegmentIterator iterator =
        GranularityIterator.getLogicalLineIterator(LineIteratorMode.EXCLUDE_NEWLINE, text);

    List<String> forward = collectForward(iterator, text);
    List<String> backward = collectBackward(iterator, text);

    assertEquals(
        List.of(
            "1. Rất nên khôi phục ngay (4 lệnh đang là cử chỉ mặc định nhưng bị ẩn)",
            "Đọc giờ hiện tại (READ_CURRENT_TIME)",
            "Tắt Meridian: Tắt nhanh trình đọc màn hình bằng cử chỉ."),
        forward);
    assertEquals(forward, backward);
  }
}
