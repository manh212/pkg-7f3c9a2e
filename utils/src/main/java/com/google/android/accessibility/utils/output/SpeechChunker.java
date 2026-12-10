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

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Splits long speech into pieces of about a sentence. Some engines only notice a stop request
 * between the blocks they synthesize, and treat a whole utterance as one block, so stopping a long
 * paragraph took up to 850 ms and held back the next item's speech. A short piece stops quickly,
 * and is queued right behind the one before it.
 *
 * <p>Each piece is a separate request, which many engines start and end with silence and
 * sentence-final intonation, so pieces only end at sentences, where the engine pauses anyway.
 */
public final class SpeechChunker {
  /** Longest piece, in characters. */
  static final int MAX_CHUNK = 150;

  /**
   * Shortest piece, in characters, so short labels stay whole, and engines still get enough of a
   * phrase to read abbreviations and intonation right. A shorter sentence joins the next piece.
   */
  static final int MIN_CHUNK = 25;

  private SpeechChunker() {}

  /**
   * Returns the start offset of each piece of {@code text}, beginning with 0. Text up to {@link
   * #MAX_CHUNK} long is one piece, so that ordinary item descriptions are not split into separate
   * requests. Longer text is cut at sentence boundaries, unless that leaves a piece shorter than
   * {@link #MIN_CHUNK}. A sentence still longer than {@link #MAX_CHUNK} is cut at a space, and only
   * cuts a word when there is none.
   */
  public static List<Integer> chunkStartsFromFirstCut(
      CharSequence text, Locale locale, int firstCut, boolean usePhrases) {
    if (firstCut <= 0 || firstCut >= text.length() || !hasLetterOrDigit(text, 0, firstCut)) {
      return usePhrases ? chunkStarts(text, locale) : List.of(0);
    }
    List<Integer> starts = new ArrayList<>();
    starts.add(0);
    starts.add(firstCut);
    if (usePhrases) {
      List<Integer> tailStarts =
          chunkStarts(text.subSequence(firstCut, text.length()), locale);
      for (int i = 1; i < tailStarts.size(); i++) {
        starts.add(firstCut + tailStarts.get(i));
      }
    }
    return starts;
  }

  private static boolean hasLetterOrDigit(CharSequence text, int start, int end) {
    for (int i = start; i < end; i++) {
      if (Character.isLetterOrDigit(text.charAt(i))) {
        return true;
      }
    }
    return false;
  }

  /**
   * Splits text longer than {@code threshold} characters into two pieces only at a natural
   * sentence boundary or newline within {@code threshold}. Never cuts mid-sentence at a bare space;
   * if no natural boundary exists within {@code threshold}, the whole text stays a single piece.
   */
  public static List<Integer> firstSplitForLongText(
      CharSequence text, Locale locale, int threshold) {
    int length = text.length();
    if (length <= threshold) {
      return List.of(0);
    }
    String string = text.toString();
    int limit = Math.min(threshold, length - MIN_CHUNK);
    if (limit <= 0) {
      return List.of(0);
    }

    int bestCut = -1;

    BreakIterator sentences = BreakIterator.getSentenceInstance(locale);
    sentences.setText(string);
    for (int end = sentences.next();
        end != BreakIterator.DONE && end <= limit;
        end = sentences.next()) {
      if (end >= MIN_CHUNK
          && hasLetterOrDigit(string, 0, end)
          && hasLetterOrDigit(string, end, length)) {
        bestCut = end;
        break;
      }
    }

    int newlineCut = findFirstNewlineCut(string, MIN_CHUNK, limit, length);
    if (newlineCut > 0 && (bestCut < 0 || newlineCut < bestCut)) {
      bestCut = newlineCut;
    }

    if (bestCut < 0) {
      int earlyNewline = findFirstNewlineCut(string, 1, limit, length);
      if (earlyNewline > 0) {
        bestCut = earlyNewline;
      }
    }

    if (bestCut <= 0) {
      return List.of(0);
    }
    return List.of(0, bestCut);
  }

  private static int findFirstNewlineCut(String text, int minStart, int limit, int length) {
    for (int i = 0; i < limit; i++) {
      if (text.charAt(i) == '\n') {
        int end = i + 1;
        while (end < limit && (text.charAt(end) == '\n' || text.charAt(end) == '\r')) {
          end++;
        }
        if (end >= minStart
            && end <= limit
            && length - end >= MIN_CHUNK
            && hasLetterOrDigit(text, 0, end)
            && hasLetterOrDigit(text, end, length)) {
          return end;
        }
      }
    }
    return -1;
  }

  public static List<Integer> chunkStarts(CharSequence text, Locale locale) {
    List<Integer> starts = new ArrayList<>();
    starts.add(0);
    int length = text.length();
    if (length <= MAX_CHUNK) {
      return starts;
    }
    String string = text.toString();
    BreakIterator sentences = BreakIterator.getSentenceInstance(locale);
    sentences.setText(string);

    int start = 0;
    for (int end = sentences.next(); end != BreakIterator.DONE; end = sentences.next()) {
      if (end - start >= MIN_CHUNK && length - end >= MIN_CHUNK) {
        start = addPieces(string, starts, start, end);
      }
    }
    addPieces(string, starts, start, length);
    starts.remove(starts.size() - 1);
    return starts;
  }

  /**
   * Adds the starts of the pieces after {@code start}, up to {@code end}, cutting any longer than
   * {@link #MAX_CHUNK}. The last piece is kept at least {@link #MIN_CHUNK} long. Returns {@code
   * end}.
   */
  private static int addPieces(String text, List<Integer> starts, int start, int end) {
    while (end - start > MAX_CHUNK) {
      start = softBreak(text, start, Math.min(start + MAX_CHUNK, end - MIN_CHUNK));
      starts.add(start);
    }
    starts.add(end);
    return end;
  }

  /** Returns where to cut text longer than a piece, just after a space. */
  private static int softBreak(String text, int start, int limit) {
    for (int i = limit - 1; i >= start + MIN_CHUNK; i--) {
      if (Character.isWhitespace(text.charAt(i))) {
        return i + 1;
      }
    }
    return limit;
  }
}
