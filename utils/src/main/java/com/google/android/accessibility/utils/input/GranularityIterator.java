/*
 * Copyright (C) 2018 The Android Open Source Project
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

package com.google.android.accessibility.utils.input;

import android.graphics.Rect;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.annotation.Nullable;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.output.EmojiSpeech;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Implements character, word, line and paragraph text segment iterators for accessibility support.
 *
 * <p>Note: Such iterators are needed in Talkback since we want to be able to iterator over content
 * description or hint text in case of edit texts and that is not supported by framework.
 */
public final class GranularityIterator {

  /** Interface defining functions to be supported by iterators */
  public interface TextSegmentIterator {

    /**
     * Returns the segment just after the cursor.
     *
     * <p>Incase the text on which it is called is an empty string or the current cursor position is
     * at the end of the text, it returns {@code null}.
     *
     * @param current the current cursor position.
     * @return the segment just after the cursor or {@code null}.
     */
    @Nullable
    int[] following(int current);

    /**
     * Returns the segment just preceding the cursor.
     *
     * <p>Incase the text on which it is called is an empty string or the current cursor position is
     * at the start of the text, it returns {@code null}.
     *
     * @param current the cursor position.
     * @return the segment just preceding the cursor or {@code null}.
     */
    @Nullable
    int[] preceding(int current);
  }

  /**
   * Gets the iterator for granularity traversal. Talkback can handle only character, word and
   * paragraph granularity movements. If the granularity is not supported by Talkback or the text is
   * null, it returns {@code null}.
   *
   * @param text on which granularity traversal has to be performed.
   * @param granularity that has been requested by the user.
   * @return the iterator for text traversal or {@code null}.
   */
  @Nullable
  public static TextSegmentIterator getIteratorForGranularity(CharSequence text, int granularity) {

    switch (granularity) {
      case AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER -> {
        CharacterTextSegmentIterator iterator =
            CharacterTextSegmentIterator.getInstance(Locale.getDefault());
        iterator.initialize(text.toString());
        return iterator;
      }
      case AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD -> {
        WordTextSegmentIterator iterator = WordTextSegmentIterator.getInstance(Locale.getDefault());
        iterator.initialize(text.toString());
        return iterator;
      }
      case AccessibilityNodeInfo.MOVEMENT_GRANULARITY_PARAGRAPH -> {
        ParagraphTextSegmentIterator iterator = ParagraphTextSegmentIterator.getInstance();
        iterator.initialize(text.toString());
        return iterator;
      }
    }
    return null;
  }

  /**
   * Iteration mode for the line iterator.
   *
   * <p>EXCLUDE_NEWLINE: The iterator will exclude any trailing newline character from the current
   * line.
   *
   * <p>INCLUDE_NEWLINE: The iterator will include any trailing newline character in the line.
   */
  public static enum LineIteratorMode {
    EXCLUDE_NEWLINE,
    INCLUDE_NEWLINE,
  }

  /**
   * Gets the iterator for line granularity traversal.
   *
   * @param node the node users wish to navigate within is used to get the location of text.
   * @param text the text users wish to navigate within.
   * @return the iterator for text traversal.
   */
  public static TextSegmentIterator getLineIterator(
      LineIteratorMode mode, AccessibilityNodeInfoCompat node, CharSequence text) {
    LineTextSegmentIterator iterator =
        mode.equals(LineIteratorMode.INCLUDE_NEWLINE)
            ? LineTextSegmentIterator.getInstance()
            : NativeLineTextSegmentIterator.getInstance();
    iterator.initialize(node, text);
    return iterator;
  }

  /**
   * Gets an iterator for logical line traversal that splits strictly on explicit newline
   * characters ({@code \n} / {@code \r\n}) without splitting by visual screen wrap.
   */
  public static TextSegmentIterator getLogicalLineIterator(
      LineIteratorMode mode, CharSequence text) {
    LogicalLineTextSegmentIterator iterator =
        mode.equals(LineIteratorMode.INCLUDE_NEWLINE)
            ? LogicalLineTextSegmentIterator.getIncludeNewlineInstance()
            : LogicalLineTextSegmentIterator.getExcludeNewlineInstance();
    iterator.initialize(text == null ? "" : text.toString());
    return iterator;
  }

  /** Top level class for Talkback iterators */
  private abstract static class AbstractTextSegmentIterator implements TextSegmentIterator {

    private String iteratorText;

    String getIteratorText() {
      return iteratorText;
    }

    void initialize(String text) {
      iteratorText = text;
    }

    /**
     * Returns the range of the indices in an array format or {@code null} in case the start and end
     * positions seem invalid.
     *
     * @param start the start index.
     * @param end the end index.
     * @return an array consisting of the start and end index or {@code null}.
     */
    @Nullable
    int[] getRange(int start, int end) {
      if (start < 0 || end < 0 || start == end) {
        return null;
      }
      return new int[] {start, end};
    }
  }

  private static class CharacterTextSegmentIterator extends AbstractTextSegmentIterator {
    // TODO: For BreakIterator, migrating to android.icu APIs from other Android SDK
    // APIs.
    final BreakIterator breakIterator;

    private static CharacterTextSegmentIterator instance;
    private Locale iteratorLocale;

    private CharacterTextSegmentIterator(Locale locale) {
      this(locale, BreakIterator.getCharacterInstance(locale));
    }

    CharacterTextSegmentIterator(Locale locale, BreakIterator breakIterator) {
      iteratorLocale = locale;
      this.breakIterator = breakIterator;
    }

    private static CharacterTextSegmentIterator getInstance(Locale locale) {
      // If the locale changes, the instance formed using the previous locale is not required.
      // We just need one instance but with the correct locale.
      if (instance == null || !instance.getLocale().equals(locale)) {
        instance = new CharacterTextSegmentIterator(locale);
      }
      return instance;
    }

    @Override
    void initialize(String text) {
      super.initialize(text);
      breakIterator.setText(text);
    }

    @Override
    @Nullable
    public int[] following(int offset) {
      final int textLegth = getIteratorText().length();
      if (textLegth <= 0) {
        return null;
      }
      if (offset >= textLegth) {
        return null;
      }
      int start = offset;
      if (start < 0) {
        start = 0;
      }
      while (!breakIterator.isBoundary(start)) {
        start = breakIterator.following(start);
        if (start == BreakIterator.DONE) {
          return null;
        }
      }
      final int end = breakIterator.following(start);
      if (end == BreakIterator.DONE) {
        return null;
      }
      return getRange(start, end);
    }

    @Override
    @Nullable
    public int[] preceding(int offset) {
      final int textLegth = getIteratorText().length();
      if (textLegth <= 0) {
        return null;
      }
      if (offset <= 0) {
        return null;
      }
      int end = offset;
      if (end > textLegth) {
        end = textLegth;
      }
      while (!breakIterator.isBoundary(end)) {
        end = breakIterator.preceding(end);
        if (end == BreakIterator.DONE) {
          return null;
        }
      }
      final int start = breakIterator.preceding(end);
      if (start == BreakIterator.DONE) {
        return null;
      }
      return getRange(start, end);
    }

    Locale getLocale() {
      return iteratorLocale;
    }
  }

  private static class WordTextSegmentIterator extends CharacterTextSegmentIterator {
    private static WordTextSegmentIterator instance;

    private WordTextSegmentIterator(Locale locale) {
      super(locale, BreakIterator.getWordInstance(locale));
    }

    private static WordTextSegmentIterator getInstance(Locale locale) {
      if (instance == null || !instance.getLocale().equals(locale)) {
        instance = new WordTextSegmentIterator(locale);
      }
      return instance;
    }

    @Override
    @Nullable
    public int[] following(int offset) {
      final int textLegth = getIteratorText().length();
      if (textLegth <= 0) {
        return null;
      }
      if (offset >= getIteratorText().length()) {
        return null;
      }
      int start = offset;
      if (start < 0) {
        start = 0;
      }
      while (!isLetterOrDigit(start) && emojiEnd(start) < 0) {
        start = breakIterator.following(start);
        if (start == BreakIterator.DONE) {
          return null;
        }
      }
      int end = breakIterator.following(start);
      // An emoji is one word, even where the break rules split it.
      end = Math.max(end, emojiEnd(start));
      if (end == BreakIterator.DONE) {
        return null;
      }
      return getRange(start, end);
    }

    @Override
    @Nullable
    public int[] preceding(int offset) {
      final int textLegth = getIteratorText().length();
      if (textLegth <= 0) {
        return null;
      }
      if (offset <= 0) {
        return null;
      }
      int end = offset;
      if (end > textLegth) {
        end = textLegth;
      }
      while (end > 0 && !isLetterOrDigit(end - 1) && !emojiEndsAt(end)) {
        end = breakIterator.preceding(end);
        if (end == BreakIterator.DONE) {
          return null;
        }
      }
      int start = breakIterator.preceding(end);
      if (start == BreakIterator.DONE) {
        return null;
      }
      // An emoji is one word, even where the break rules split it: start at its first part.
      int earlier = start;
      for (int i = 0; i < MAX_EMOJI_PARTS; i++) {
        earlier = breakIterator.preceding(earlier);
        if (earlier == BreakIterator.DONE) {
          break;
        }
        if (emojiEnd(earlier) == end) {
          start = earlier;
        }
      }
      return getRange(start, end);
    }

    /** Most parts the break rules may split one emoji into, such as a family of four. */
    private static final int MAX_EMOJI_PARTS = 10;

    /** Returns the end of an emoji that starts at {@code index} and counts as a word, or -1. */
    private int emojiEnd(int index) {
      return index >= 0 && index < getIteratorText().length()
          ? EmojiSpeech.emojiWordEnd(getIteratorText(), index)
          : -1;
    }

    /** Returns whether an emoji that counts as a word ends at {@code end}. */
    private boolean emojiEndsAt(int end) {
      int start = breakIterator.preceding(end);
      return start != BreakIterator.DONE && emojiEnd(start) == end;
    }

    private boolean isLetterOrDigit(int index) {
      if (index >= 0 && index < getIteratorText().length()) {
        final int codePoint = getIteratorText().codePointAt(index);
        return Character.isLetterOrDigit(codePoint);
      }
      return false;
    }
  }

  /**
   * An iterator for line granularity traversal.
   *
   * <p>The next segment is the following line if the cursor is at the end of the line. Otherwise,
   * the text after the cursor in the current line is the next segment.
   *
   * <p>The previous segment is the preceding line if the cursor is at the beginning of the line.
   * Otherwise, the text before the cursor in the current line is the previous segment.
   */
  // TODO: It's better to take these private static classes out as package-private
  // classes to maintain easily because they have large logic.
  private static class LineTextSegmentIterator extends AbstractTextSegmentIterator {

    private static class LazyHolder {
      static final LineTextSegmentIterator INSTANCE = new LineTextSegmentIterator();
    }

    private static final int INVALID_INDEX = -1;
    private static final int MAX_LOCATION_CHUNK_SIZE = 1024;

    private LineTextSegmentIterator() {}

    private static LineTextSegmentIterator getInstance() {
      return LineTextSegmentIterator.LazyHolder.INSTANCE;
    }

    private AccessibilityNodeInfoCompat node;

    void initialize(AccessibilityNodeInfoCompat node, CharSequence text) {
      super.initialize(text.toString());
      this.node = node;
    }

    protected boolean includeNewline() {
      return true;
    }

    @Nullable
    @Override
    public int[] following(int current) {
      CharSequence text = getIteratorText();
      if (TextUtils.isEmpty(text)) {
        return null;
      }

      int textLength = text.length();
      if (current >= textLength) {
        return null;
      }
      if (current < 0) {
        current = 0;
      }

      List<Rect> visibleTextLocations = new ArrayList<>();
      int visibleTextIndex =
          node == null
              ? INVALID_INDEX
              : getTextLocationsInNode(node, text, current, visibleTextLocations);
      if (!hasReliableTextLocations(visibleTextIndex, visibleTextLocations, textLength)) {
        return fallbackFollowing(text, current, includeNewline());
      }

      Rect nodeScreenBounds = new Rect();
      node.getBoundsInScreen(nodeScreenBounds);
      int start = current;
      int end = current;
      do {
        visibleTextIndex++;
        end++;
      } while (!isEndBoundary(end, text, visibleTextIndex, visibleTextLocations, nodeScreenBounds));

      return getRange(start, end);
    }

    @Nullable
    @Override
    public int[] preceding(int current) {
      CharSequence text = getIteratorText();
      if (TextUtils.isEmpty(text)) {
        return null;
      }

      int textLength = getIteratorText().length();
      if (current <= 0) {
        return null;
      }
      if (current > textLength) {
        current = textLength;
      }

      List<Rect> visibleTextLocations = new ArrayList<>();
      int visibleTextIndex =
          node == null
              ? INVALID_INDEX
              : getTextLocationsInNode(node, text, current, visibleTextLocations);
      if (!hasReliableTextLocations(visibleTextIndex, visibleTextLocations, textLength)) {
        return fallbackPreceding(text, current, includeNewline());
      }

      Rect nodeScreenBounds = new Rect();
      node.getBoundsInScreen(nodeScreenBounds);

      int start = current;
      int end = current;

      do {
        visibleTextIndex--;
        start--;
      } while (!isStartBoundary(
          start, text, visibleTextIndex, visibleTextLocations, nodeScreenBounds));

      return getRange(start, end);
    }

    private static boolean hasReliableTextLocations(
        int visibleTextIndex, List<Rect> locations, int textLength) {
      if (visibleTextIndex == INVALID_INDEX || locations.size() != textLength) {
        return false;
      }
      for (int i = 0; i < locations.size(); i++) {
        Rect rect = locations.get(i);
        if (rect != null && rect.bottom > rect.top) {
          return true;
        }
      }
      return false;
    }

    protected static boolean isNextVisualLine(@Nullable Rect previous, @Nullable Rect current) {
      if (previous == null || current == null) {
        return false;
      }
      int previousHeight = previous.bottom - previous.top;
      int currentHeight = current.bottom - current.top;
      if (previousHeight <= 0 || currentHeight <= 0) {
        return false;
      }
      int threshold = Math.max(1, Math.min(previousHeight, currentHeight) / 2);
      return current.top >= previous.top + threshold;
    }

    @Nullable
    private int[] fallbackFollowing(CharSequence text, int current, boolean includeNewline) {
      List<int[]> lines = computeFallbackLines(text, includeNewline);
      for (int i = 0; i < lines.size(); i++) {
        int[] span = lines.get(i);
        if (span[1] > current) {
          int start = Math.max(current, span[0]);
          if (start < span[1]) {
            return getRange(start, span[1]);
          }
        }
      }
      return null;
    }

    @Nullable
    private int[] fallbackPreceding(CharSequence text, int current, boolean includeNewline) {
      List<int[]> lines = computeFallbackLines(text, includeNewline);
      for (int i = lines.size() - 1; i >= 0; i--) {
        int[] span = lines.get(i);
        if (span[0] < current) {
          int end = Math.min(current, span[1]);
          if (span[0] < end) {
            return getRange(span[0], end);
          }
        }
      }
      return null;
    }

    private static List<int[]> computeFallbackLines(CharSequence text, boolean includeNewline) {
      List<int[]> lines = new ArrayList<>();
      int length = text.length();
      int pos = 0;
      while (pos < length) {
        int nl = pos;
        while (nl < length && text.charAt(nl) != '\n') {
          nl++;
        }
        int contentEnd = nl;
        if (contentEnd > pos && text.charAt(contentEnd - 1) == '\r') {
          contentEnd--;
        }
        int nextPos = nl < length ? nl + 1 : length;
        int spanEnd = includeNewline ? nextPos : contentEnd;
        if (spanEnd > pos) {
          lines.add(new int[] {pos, spanEnd});
        }
        pos = nextPos;
      }
      return lines;
    }

    private static int getTextLocationsInNode(
        AccessibilityNodeInfoCompat node,
        CharSequence text,
        int current,
        List<Rect> visibleTextLocations) {
      int textLength = text.length();
      if (current > 0) {
        appendTextLocations(
            visibleTextLocations, node, text, 0, current);
      }

      int visibleTextIndex = visibleTextLocations.size();

      if (current < textLength) {
        appendTextLocations(
            visibleTextLocations, node, text, current, textLength);
      }

      if (visibleTextLocations.isEmpty()) {
        return INVALID_INDEX;
      }

      return visibleTextIndex;
    }

    private static void appendTextLocations(
        List<Rect> textLocations,
        AccessibilityNodeInfoCompat node,
        CharSequence text,
        int fromIndex,
        int toIndex) {
      int offset = fromIndex;
      while (offset < toIndex) {
        int end = Math.min(offset + MAX_LOCATION_CHUNK_SIZE, toIndex);
        List<Rect> locations;
        try {
          locations = AccessibilityNodeInfoUtils.getTextLocations(node, text, offset, end);
        } catch (IllegalStateException e) {
          return;
        }
        if (locations == null || locations.isEmpty()) {
          return;
        }
        textLocations.addAll(locations);
        offset = end;
      }
    }

    protected boolean isStartBoundary(
        int textIndex,
        CharSequence text,
        int locationIndex,
        List<Rect> textLocations,
        Rect nodeScreenBounds) {
      return isBoundary(
          true, textIndex, text, locationIndex, textLocations, nodeScreenBounds);
    }

    protected boolean isEndBoundary(
        int textIndex,
        CharSequence text,
        int locationIndex,
        List<Rect> textLocations,
        Rect nodeScreenBounds) {
      return isBoundary(
          false, textIndex, text, locationIndex, textLocations, nodeScreenBounds);
    }

    private boolean isBoundary(
        boolean front,
        int textIndex,
        CharSequence text,
        int locationIndex,
        List<Rect> textLocations,
        Rect nodeScreenBounds) {
      if (locationIndex <= 0 || textIndex <= 0) {
        return front;
      } else if (locationIndex >= textLocations.size() || textIndex >= text.length()) {
        return !front;
      } else if (text.charAt(textIndex - 1) == '\n') {
        return true;
      } else if (textLocations.get(locationIndex - 1).equals(nodeScreenBounds)) {
        return false;
      }
      return isNextVisualLine(textLocations.get(locationIndex - 1), textLocations.get(locationIndex));
    }
  }

  private static class LogicalLineTextSegmentIterator extends AbstractTextSegmentIterator {
    private static class LazyHolder {
      static final LogicalLineTextSegmentIterator INCLUDE_NEWLINE =
          new LogicalLineTextSegmentIterator(/* includeNewline= */ true);
      static final LogicalLineTextSegmentIterator EXCLUDE_NEWLINE =
          new LogicalLineTextSegmentIterator(/* includeNewline= */ false);
    }

    private final boolean includeNewline;

    private LogicalLineTextSegmentIterator(boolean includeNewline) {
      this.includeNewline = includeNewline;
    }

    private static LogicalLineTextSegmentIterator getIncludeNewlineInstance() {
      return LazyHolder.INCLUDE_NEWLINE;
    }

    private static LogicalLineTextSegmentIterator getExcludeNewlineInstance() {
      return LazyHolder.EXCLUDE_NEWLINE;
    }

    @Nullable
    @Override
    public int[] following(int current) {
      CharSequence text = getIteratorText();
      if (TextUtils.isEmpty(text) || current >= text.length()) {
        return null;
      }
      if (current < 0) {
        current = 0;
      }
      List<int[]> lines = LineTextSegmentIterator.computeFallbackLines(text, includeNewline);
      for (int i = 0; i < lines.size(); i++) {
        int[] span = lines.get(i);
        if (span[1] > current) {
          int start = Math.max(current, span[0]);
          if (start < span[1]) {
            return getRange(start, span[1]);
          }
        }
      }
      return null;
    }

    @Nullable
    @Override
    public int[] preceding(int current) {
      CharSequence text = getIteratorText();
      if (TextUtils.isEmpty(text) || current <= 0) {
        return null;
      }
      if (current > text.length()) {
        current = text.length();
      }
      List<int[]> lines = LineTextSegmentIterator.computeFallbackLines(text, includeNewline);
      for (int i = lines.size() - 1; i >= 0; i--) {
        int[] span = lines.get(i);
        if (span[0] < current) {
          int end = Math.min(current, span[1]);
          if (span[0] < end) {
            return getRange(span[0], end);
          }
        }
      }
      return null;
    }
  }

  private static class NativeLineTextSegmentIterator extends LineTextSegmentIterator {
    private static class LazyHolder {
      static final NativeLineTextSegmentIterator INSTANCE = new NativeLineTextSegmentIterator();
    }

    private static NativeLineTextSegmentIterator getInstance() {
      return NativeLineTextSegmentIterator.LazyHolder.INSTANCE;
    }

    private NativeLineTextSegmentIterator() {}

    @Override
    protected boolean includeNewline() {
      return false;
    }

    @Override
    protected boolean isStartBoundary(
        int textIndex,
        CharSequence text,
        int locationIndex,
        List<Rect> textLocations,
        Rect nodeScreenBounds) {
      if (locationIndex <= 0 || textIndex <= 0) {
        return true;
      }
      if (text.charAt(textIndex - 1) == '\n') {
        return true;
      }
      return isNextVisualLine(textLocations.get(locationIndex - 1), textLocations.get(locationIndex));
    }

    @Override
    protected boolean isEndBoundary(
        int textIndex,
        CharSequence text,
        int locationIndex,
        List<Rect> textLocations,
        Rect nodeScreenBounds) {
      int size = textLocations.size();
      if (locationIndex < 0) {
        return false;
      } else if (textIndex < text.length() && text.charAt(textIndex) == '\n') {
        return true;
      } else if (locationIndex >= size) {
        return true;
      } else if (locationIndex == size - 1) {
        return false;
      }
      return isNextVisualLine(textLocations.get(locationIndex), textLocations.get(locationIndex + 1));
    }
  }

  private static class ParagraphTextSegmentIterator extends AbstractTextSegmentIterator {

    private static class LazyHolder {
      static final ParagraphTextSegmentIterator INSTANCE = new ParagraphTextSegmentIterator();
    }

    private static ParagraphTextSegmentIterator getInstance() {
      return ParagraphTextSegmentIterator.LazyHolder.INSTANCE;
    }

    @Override
    @Nullable
    public int[] following(int offset) {
      final int textLength = getIteratorText().length();
      if (textLength <= 0) {
        return null;
      }
      if (offset >= textLength) {
        return null;
      }
      int start = offset;
      if (start < 0) {
        start = 0;
      }
      while (start < textLength
          && getIteratorText().charAt(start) == '\n'
          && !isStartBoundary(start)) {
        start++;
      }
      if (start >= textLength) {
        return null;
      }
      int end = start + 1;
      while (end < textLength && !isEndBoundary(end)) {
        end++;
      }
      return getRange(start, end);
    }

    @Override
    @Nullable
    public int[] preceding(int offset) {
      final int textLength = getIteratorText().length();
      if (textLength <= 0) {
        return null;
      }
      if (offset <= 0) {
        return null;
      }
      int end = offset;
      if (end > textLength) {
        end = textLength;
      }
      while (end > 0 && getIteratorText().charAt(end - 1) == '\n' && !isEndBoundary(end)) {
        end--;
      }
      if (end <= 0) {
        return null;
      }
      int start = end - 1;
      while (start > 0 && !isStartBoundary(start)) {
        start--;
      }
      return getRange(start, end);
    }

    private boolean isStartBoundary(int index) {
      return (getIteratorText().charAt(index) != '\n'
          && (index == 0 || getIteratorText().charAt(index - 1) == '\n'));
    }

    private boolean isEndBoundary(int index) {
      return (index > 0
          && getIteratorText().charAt(index - 1) != '\n'
          && (index == getIteratorText().length() || getIteratorText().charAt(index) == '\n'));
    }
  }
}
