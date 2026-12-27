package com.google.android.accessibility.talkback.aitts;

import java.util.Locale;
import java.util.regex.Pattern;

final class DongLaoAhead {
  static final long TTL_MS = 8000;
  private static final Pattern SECRET = Pattern.compile(
      "(?:^|[^\\p{L}])(?:otp|pin|password|passcode|mật khẩu|mã xác (?:minh|nhận|thực)|mã bảo mật|mã đăng nhập|mã truy cập)(?:$|[^\\p{L}])");

  static boolean eligible(String text) {
    if (text == null || text.isEmpty() || text.length() > 64 || text.trim().isEmpty()) return false;
    if (SECRET.matcher(text.toLowerCase(Locale.ROOT)).find()) return false;
    boolean letters = false;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (Character.isLetter(c)) letters = true;
      else if (Character.getType(c) != Character.NON_SPACING_MARK && " ,.!?–-()".indexOf(c) < 0) return false;
    }
    return letters;
  }

  final String voice;
  final String text;
  final long generation;
  final long revision;
  final long created;
  private String model;
  private short[] samples;

  DongLaoAhead(String voice, String text, long generation, long revision, long now) {
    this.voice = voice;
    this.text = text;
    this.generation = generation;
    this.revision = revision;
    this.created = now;
  }

  boolean valid(long now, long currentRevision) {
    return revision == currentRevision && now >= created && now - created < TTL_MS;
  }

  void complete(String sha, short[] data) {
    model = sha;
    samples = data;
  }

  short[] match(String sha, String id, String spoken, long currentRevision, long now) {
    return valid(now, currentRevision) && voice.equals(id) && text.equals(spoken)
        && sha != null && sha.equals(model) ? samples : null;
  }
}
