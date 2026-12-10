/*
 * Copyright 2026 Backtalk contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.utils.output;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.junit.Test;

public class SpeechChunkerTest {
  private static final String SENTENCE =
      "Same price, current silicon, current design, and full support ahead of it. ";

  @Test
  public void textUpToTheLimitIsOnePiece() {
    String text = "x".repeat(SpeechChunker.MAX_CHUNK);
    assertEquals(Collections.singletonList(0), SpeechChunker.chunkStarts(text, Locale.US));
  }

  @Test
  public void itemDescriptionWithClausesStaysWhole() {
    String text = "Wi-Fi, On, Connected to Home network, Button, Double-tap to toggle";
    assertEquals(Collections.singletonList(0), SpeechChunker.chunkStarts(text, Locale.US));
  }

  @Test
  public void shortClausesStayWhole() {
    String text = "Wi-Fi, On, Connected to Home network, Button";
    assertEquals(Collections.singletonList(0), SpeechChunker.chunkStarts(text, Locale.US));
  }

  @Test
  public void splitsAtEverySentence() {
    String first = "The first sentence is long enough to be a piece on its own. ";
    String second = "The second sentence is long enough to be a piece on its own. ";
    String third = "The third sentence is long enough to be a piece on its own.";
    List<Integer> starts = SpeechChunker.chunkStarts(first + second + third, Locale.US);
    assertEquals(
        Arrays.asList(0, first.length(), first.length() + second.length()), starts);
  }

  @Test
  public void splitsOnlyAtSentencesNotClauses() {
    List<Integer> starts = SpeechChunker.chunkStarts(SENTENCE.repeat(3), Locale.US);
    assertEquals(Arrays.asList(0, SENTENCE.length(), 2 * SENTENCE.length()), starts);
  }

  @Test
  public void doesNotSplitNumbers() {
    String text = "The population grew from 1,000,000 to 2,500,000 over the following decade.";
    assertEquals(Collections.singletonList(0), SpeechChunker.chunkStarts(text, Locale.US));
  }

  @Test
  public void shortSentenceJoinsNextPiece() {
    String text = "Dr. William Moon invented an embossed alphabet in 1845.";
    assertEquals(Collections.singletonList(0), SpeechChunker.chunkStarts(text, Locale.US));
  }

  @Test
  public void splitsLongClauseAtSpace() {
    String text = "word ".repeat(40);
    List<Integer> starts = SpeechChunker.chunkStarts(text, Locale.US);
    assertEquals(2, starts.size());
    assertEquals(' ', text.charAt(starts.get(1) - 1));
  }

  @Test
  public void splitsUnbrokenTextAtLimit() {
    String text = "x".repeat(SpeechChunker.MAX_CHUNK * 2 + 1);
    // The second cut comes early, so that the last piece is not tiny.
    assertEquals(
        Arrays.asList(0, SpeechChunker.MAX_CHUNK, text.length() - SpeechChunker.MIN_CHUNK),
        SpeechChunker.chunkStarts(text, Locale.US));
  }

  @Test
  public void lastPieceIsNeverTiny() {
    for (String text :
        Arrays.asList(
            "word ".repeat(31) + "tail end.", "x".repeat(SpeechChunker.MAX_CHUNK + 10))) {
      List<Integer> starts = SpeechChunker.chunkStarts(text, Locale.US);
      int last = starts.get(starts.size() - 1);
      assertTrue(text.length() - last >= SpeechChunker.MIN_CHUNK);
    }
  }

  @Test
  public void firstCutSplitsShortTextAtTheCut() {
    String text = "Wi-Fi, On, Connected to Home network, Button";
    int cut = "Wi-Fi, ".length();
    assertEquals(
        Arrays.asList(0, cut),
        SpeechChunker.chunkStartsFromFirstCut(text, Locale.US, cut, /* usePhrases= */ false));
  }

  @Test
  public void firstCutAtOrPastTheEndIsIgnored() {
    String text = "Wi-Fi, On";
    assertEquals(
        Collections.singletonList(0),
        SpeechChunker.chunkStartsFromFirstCut(
            text, Locale.US, text.length(), /* usePhrases= */ false));
    assertEquals(
        Collections.singletonList(0),
        SpeechChunker.chunkStartsFromFirstCut(text, Locale.US, 0, /* usePhrases= */ false));
  }

  @Test
  public void firstCutWithNothingWorthHearingAloneIsIgnored() {
    String text = ", On, Connected to Home network, Button";
    assertEquals(
        Collections.singletonList(0),
        SpeechChunker.chunkStartsFromFirstCut(text, Locale.US, 1, /* usePhrases= */ false));
  }

  @Test
  public void firstCutKeepsPhrasePiecesOfTheTail() {
    String head = "Label, ";
    String text = head + SENTENCE.repeat(3);
    List<Integer> starts =
        SpeechChunker.chunkStartsFromFirstCut(
            text, Locale.US, head.length(), /* usePhrases= */ true);
    assertEquals(
        Arrays.asList(
            0, head.length(), head.length() + SENTENCE.length(), head.length() + 2 * SENTENCE.length()),
        starts);
  }

  @Test
  public void piecesCoverTextInOrderWithinLimit() {
    String text = SENTENCE.repeat(3) + "word ".repeat(70) + SENTENCE;
    List<Integer> starts = SpeechChunker.chunkStarts(text, Locale.US);
    assertEquals(0, (int) starts.get(0));
    for (int i = 0; i < starts.size(); i++) {
      int end = i + 1 < starts.size() ? starts.get(i + 1) : text.length();
      assertTrue(end > starts.get(i));
      assertTrue(end - starts.get(i) <= SpeechChunker.MAX_CHUNK);
    }
  }

  @Test
  public void firstSplitForLongTextSplitsIntoTwoPiecesAboveThresholdOnly() {
    String shortText = SENTENCE.repeat(3);
    assertEquals(
        Collections.singletonList(0),
        SpeechChunker.firstSplitForLongText(shortText, Locale.US, 320));

    String longText = SENTENCE.repeat(6);
    List<Integer> starts = SpeechChunker.firstSplitForLongText(longText, Locale.US, 320);
    assertEquals(Arrays.asList(0, SENTENCE.length()), starts);
  }

  @Test
  public void firstSplitForLongTextNeverBreaksMidSentenceWithoutPunctuationOrNewline() {
    String unbroken = "Xin chào bắt đầu " + "nội dung dài liên tục ".repeat(20);
    assertTrue(unbroken.length() > 320);
    assertEquals(
        Collections.singletonList(0),
        SpeechChunker.firstSplitForLongText(unbroken, new Locale("vi", "VN"), 320));
  }

  @Test
  public void firstSplitForLongTextPrefersSentenceBoundaryBeyondMaxChunkWithinThreshold() {
    String longFirstSentence =
        "Đây là một câu tiếng Việt rất dài vượt quá một trăm năm mươi ký tự để kiểm tra rằng bộ tách câu không bao giờ cắt ngang giữa chừng mà vẫn nằm trong ngưỡng ba trăm hai mươi ký tự và kết thúc đúng dấu chấm. ";
    assertTrue(longFirstSentence.length() > SpeechChunker.MAX_CHUNK);
    assertTrue(longFirstSentence.length() <= 320);
    String fullText = longFirstSentence + "Đây là câu tiếp theo để tổng độ dài vượt quá ba trăm hai mươi ký tự rất nhiều lần. ".repeat(3);
    assertEquals(
        Arrays.asList(0, longFirstSentence.length()),
        SpeechChunker.firstSplitForLongText(fullText, new Locale("vi", "VN"), 320));
  }

  @Test
  public void firstSplitForLongTextSplitsAtNewlineWhenPresentWithinThreshold() {
    String firstLine = "Tiêu đề thông báo\n";
    String body = "Nội dung chi tiết không có dấu chấm nhưng kéo dài rất nhiều từ để vượt ngưỡng ".repeat(6);
    assertEquals(
        Arrays.asList(0, firstLine.length()),
        SpeechChunker.firstSplitForLongText(firstLine + body, new Locale("vi", "VN"), 320));
  }
}
