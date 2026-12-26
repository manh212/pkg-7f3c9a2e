package com.google.android.accessibility.utils.output;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.text.Spanned;
import android.text.style.TtsSpan;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SpeechCleanupRepeatedRunTest {
  @Test
  public void emptyReturnsNull() {
    Context context = RuntimeEnvironment.getApplication();
    assertNull(SpeechCleanupUtils.collapseRepeatedCharacters(context, ""));
    assertNull(SpeechCleanupUtils.collapseRepeatedCharacters(context, null));
  }

  @Test
  public void plainVietnameseTextSkipsRegexAllocation() {
    Context context = RuntimeEnvironment.getApplication();
    String text = "OpenAI có thể sắp mở cửa hàng bán thiết bị phần cứng...";
    assertSame(text, SpeechCleanupUtils.collapseRepeatedCharacters(context, text));
  }

  @Test
  public void fourRepeatedPunctuationCharactersStillCollapse() {
    Context context = RuntimeEnvironment.getApplication();
    CharSequence result = SpeechCleanupUtils.collapseRepeatedCharacters(context, "a....b");
    assertTrue(result instanceof Spanned);
    TtsSpan[] spans = ((Spanned) result).getSpans(0, result.length(), TtsSpan.class);
    assertEquals(1, spans.length);
  }
}
