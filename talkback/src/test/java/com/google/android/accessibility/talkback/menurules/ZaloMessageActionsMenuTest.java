package com.google.android.accessibility.talkback.menurules;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertArrayEquals;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import com.google.android.accessibility.talkback.actor.FocusActor;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ZaloMessageActionsMenuTest {
  @Test public void sixReactionsAndNoGenericEmojiButton() {
    String[] choices = {"❤️", "Thích", "Haha", "Ngạc nhiên", "Buồn", "Tức giận"};
    for (int i = 0; i < choices.length; i++) {
      assertEquals(i, ZaloMessageActionsMenu.reactionSlot(choices[i]));
    }
    assertEquals(-1, ZaloMessageActionsMenu.reactionSlot("Mở bàn phím biểu tượng cảm xúc"));
    assertEquals(-1, ZaloMessageActionsMenu.reactionSlot(null));
  }

  @Test public void wideRowFallbackStaysOnTheMessageSide() {
    Rect row = new Rect(0, 1806, 1080, 2069);
    assertArrayEquals(new int[] {302, 1937}, FocusActor.zaloMessagePoint(null, row, 1080, false));
    assertArrayEquals(new int[] {864, 1937}, FocusActor.zaloMessagePoint(null, row, 1080, true));
  }

  @Test public void visibleBubbleOverridesDirectionHint() {
    Bitmap image = Bitmap.createBitmap(500, 100, Bitmap.Config.ARGB_8888);
    image.eraseColor(Color.WHITE);
    for (int y = 0; y < 100; y++) {
      for (int x = 350; x < 460; x++) image.setPixel(x, y, Color.BLUE);
    }
    assertEquals(405, FocusActor.zaloMessagePoint(image, new Rect(0, 0, 500, 100), 500, false)[0]);
    image.recycle();
  }
}
