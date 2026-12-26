/*
 * Copyright 2026 Meridian contributors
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

package com.google.android.libraries.accessibility.utils.log;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DiagnosticCredentials {
  public static final String MASK = "[redacted]";

  private static final Pattern LABELED =
      Pattern.compile(
          "(?i)(\\b(?:[a-z0-9_-]*api[_-]?key|[a-z0-9_-]*api[_-]?token"
              + "|ocp-apim-subscription-key|[a-z0-9_-]*access[_-]?token)"
              + "[\"']?[\\t ]*[:=][\\t ]*[\"']?"
              + "|[?&]key="
              + "|\\b(?:authorization|proxy-authorization)[\"']?[\\t ]*[:=][\\t ]*[\"']?"
              + "(?:bearer|basic|deepl-auth-key)[\\t ]+)"
              + "([^\\s\"'&,;{}<>\\[\\])]+)");
  private static final Pattern LEGACY_PREF =
      Pattern.compile(
          "(?im)^([^\\r\\n]*?\\b[a-z0-9_-]*(?:api[_-]?keys?|api[_-]?token|access[_-]?token"
              + "|subscription[_-]?key|password|passwd|pwd)[\\t ]+=[\\t ]+)([^\\r\\n]+?)([\\t ]+\\(String\\)[\\t ]*)$");
  private static final Pattern CREDENTIAL_LABEL =
      Pattern.compile("(?i)key|token|authorization|password|passwd|pwd|mật khẩu");
  private static final Pattern PASSWORD =
      Pattern.compile(
          "(?i)(\\b(?:[a-z0-9_-]*password|[a-z0-9_-]*passwd|pwd|mật khẩu)"
              + "[\"']?[\\t ]*[:=][\\t ]*+)(?!(?:true|false);[\\t ]*(?:checked|scrollable):)"
              + "(?:\"(?:\\\\.|[^\"\\\\])*+\"|'(?:\\\\.|[^'\\\\])*+'|[^\\r\\n&,;}]++)");

  private static final Pattern PROVIDER_KEY =
      Pattern.compile(
          "(?<![A-Za-z0-9_-])(?:AIza[A-Za-z0-9_-]{35}|sk-[A-Za-z0-9_-]{20,}"
              + "|gsk_[A-Za-z0-9_-]{20,}|hf_[A-Za-z0-9_-]{20,})(?![A-Za-z0-9_-])");
  private static final int MAX_PENDING_KEYS = 32;
  private static final Set<String> pendingKeys = new LinkedHashSet<>();
  private static volatile String[] configuredKeys = new String[0];
  private static volatile String[] keyVariants = new String[0];

  private DiagnosticCredentials() {}

  public static boolean isCredentialPreference(String name) {
    String normalized = name.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
    return normalized.endsWith("password")
        || normalized.endsWith("passwd")
        || normalized.equals("pwd")
        || normalized.endsWith("apikey")
        || isCredentialPoolPreference(name)
        || normalized.endsWith("apitoken")
        || normalized.endsWith("accesstoken")
        || normalized.endsWith("subscriptionkey");
  }

  public static boolean isCredentialPoolPreference(String name) {
    String normalized = name.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
    return normalized.startsWith("prefai") && normalized.endsWith("apikeys");
  }

  public static synchronized void setConfiguredKeys(Collection<String> keys) {
    configuredKeys = keys.toArray(new String[0]);
    updateVariants();
  }

  public static synchronized void rememberInput(String input) {
    String value = input.trim();
    if (value.length() < 8 || !pendingKeys.add(value)) {
      return;
    }
    while (pendingKeys.size() > MAX_PENDING_KEYS) {
      pendingKeys.remove(pendingKeys.iterator().next());
    }
    updateVariants();
  }

  private static void updateVariants() {
    Set<String> variants = new LinkedHashSet<>();
    for (String key : configuredKeys) {
      addVariants(variants, key);
    }
    for (String key : pendingKeys) {
      addVariants(variants, key);
    }
    keyVariants =
        variants.stream()
            .sorted(Comparator.comparingInt(String::length).reversed())
            .toArray(String[]::new);
  }

  private static void addVariants(Set<String> variants, String key) {
    String value = key.trim();
    if (value.isEmpty() || MASK.equals(value)) {
      return;
    }
    variants.add(value);
    variants.add(
        value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "\\r")
            .replace("\n", "\\n"));
    try {
      String encoded = URLEncoder.encode(value, "UTF-8");
      variants.add(encoded);
      variants.add(encoded.replace("+", "%20"));
    } catch (UnsupportedEncodingException e) {
      throw new AssertionError(e);
    }
  }

  private static String redactExact(String value, String key) {
    if (value.indexOf(key) < 0) {
      return value;
    }
    if (key.length() >= 8) {
      return value.replace(key, MASK);
    }
    return Pattern.compile("(?<![\\p{L}\\p{N}_.-])" + Pattern.quote(key)
        + "(?![\\p{L}\\p{N}_.-])").matcher(value).replaceAll(MASK);
  }

  public static final class ExportMask {
    private final Set<String> legacyKeys = new LinkedHashSet<>();

    public void remember(String line) {
      if (!line.contains("(String)") || !line.contains(" = ")) return;
      Matcher matcher = LEGACY_PREF.matcher(line);
      if (matcher.find()) addVariants(legacyKeys, matcher.group(2));
    }

    public String line(String value) {
      for (String key : legacyKeys) value = redactExact(value, key);
      return redact(value);
    }
  }

  public static String redactExport(String report) {
    Matcher matcher = LEGACY_PREF.matcher(report);
    Set<String> legacyKeys = new LinkedHashSet<>();
    if (matcher.find()) {
      do {
        addVariants(legacyKeys, matcher.group(2));
      } while (matcher.find());
      report = matcher.replaceAll("$1" + MASK + "$3");
      for (String key : legacyKeys) {
        report = redactExact(report, key);
      }
    }
    return redact(report);
  }

  public static String redact(String value) {
    if (value == null || value.isEmpty()) {
      return value;
    }
    String[] variants = keyVariants;
    for (int i = 0; i < variants.length; i++) {
      value = redactExact(value, variants[i]);
    }
    if (value.indexOf('=') >= 0 || value.indexOf(':') >= 0) {
      if (mightContainPassword(value)) {
        Matcher password = PASSWORD.matcher(value);
        if (password.find()) value = password.replaceAll("$1" + MASK);
      }
      if (mightContainLabeledCredential(value)) {
        Matcher labeled = LABELED.matcher(value);
        if (labeled.find()) value = labeled.replaceAll("$1" + MASK);
      }
    }
    if (value.length() >= 23
        && (value.contains("AIza")
            || value.contains("sk-")
            || value.contains("gsk_")
            || value.contains("hf_"))) {
      Matcher provider = PROVIDER_KEY.matcher(value);
      if (provider.find()) value = provider.replaceAll(MASK);
    }
    return value;
  }

  private static boolean mightContainLabeledCredential(String value) {
    return containsIgnoreCaseAscii(value, "api")
        || containsIgnoreCaseAscii(value, "token")
        || containsIgnoreCaseAscii(value, "authorization")
        || containsIgnoreCaseAscii(value, "subscription")
        || containsIgnoreCaseAscii(value, "key=");
  }

  private static boolean mightContainPassword(String value) {
    if (containsIgnoreCaseAscii(value, "pwd") || containsVietnamesePassword(value)) {
      return true;
    }
    return containsActionablePass(value);
  }

  private static boolean containsVietnamesePassword(String value) {
    int len = value.length();
    if (len < 8) return false;
    int idx = 0;
    while (idx < len) {
      int pos = value.indexOf('ậ', idx);
      int posUpper = value.indexOf('Ậ', idx);
      if (pos < 0 || (posUpper >= 0 && posUpper < pos)) pos = posUpper;
      if (pos < 0) return false;
      // Check "mật khẩu" (case-insensitive) around 'ậ'/'Ậ' at index pos (offset 1 in "mật khẩu").
      if (pos >= 1 && pos + 6 < len) {
        char m = value.charAt(pos - 1);
        char t = value.charAt(pos + 1);
        char sp = value.charAt(pos + 2);
        char k = value.charAt(pos + 3);
        char h = value.charAt(pos + 4);
        char a = value.charAt(pos + 5);
        char u = value.charAt(pos + 6);
        if ((m == 'm' || m == 'M')
            && (t == 't' || t == 'T')
            && sp == ' '
            && (k == 'k' || k == 'K')
            && (h == 'h' || h == 'H')
            && (a == 'ẩ' || a == 'Ẩ')
            && (u == 'u' || u == 'U')) {
          return true;
        }
      }
      idx = pos + 1;
    }
    return false;
  }

  /**
   * Returns true if {@code value} contains "pass" (ASCII case-insensitive) that is NOT solely
   * Android's benign AccessibilityNodeInfo dump fragment {@code password: true/false; checked:/scrollable:}.
   */
  private static boolean containsActionablePass(String value) {
    int len = value.length();
    int limit = len - 4;
    if (limit < 0) return false;
    for (int i = 0; i <= limit; i++) {
      char c0 = value.charAt(i);
      if (c0 != 'p' && c0 != 'P') continue;
      char c1 = value.charAt(i + 1);
      if (c1 != 'a' && c1 != 'A') continue;
      char c2 = value.charAt(i + 2);
      if (c2 != 's' && c2 != 'S') continue;
      char c3 = value.charAt(i + 3);
      if (c3 != 's' && c3 != 'S') continue;
      if (!isBenignNodePasswordFlag(value, i, len)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isBenignNodePasswordFlag(String value, int passIdx, int len) {
    // Expect "password" followed by optional spaces, ':' or '=', optional spaces, "true;" or "false;"
    // followed by optional spaces and "checked:" or "scrollable:".
    if (passIdx + 16 > len) return false;
    if (!regionMatchesAsciiIgnoreCase(value, passIdx + 4, "word")) return false;
    int p = passIdx + 8;
    while (p < len && (value.charAt(p) == ' ' || value.charAt(p) == '	')) p++;
    if (p >= len || (value.charAt(p) != ':' && value.charAt(p) != '=')) return false;
    p++;
    while (p < len && (value.charAt(p) == ' ' || value.charAt(p) == '	')) p++;
    if (regionMatchesAsciiIgnoreCase(value, p, "false;")) {
      p += 6;
    } else if (regionMatchesAsciiIgnoreCase(value, p, "true;")) {
      p += 5;
    } else {
      return false;
    }
    while (p < len && (value.charAt(p) == ' ' || value.charAt(p) == '	')) p++;
    return regionMatchesAsciiIgnoreCase(value, p, "checked:")
        || regionMatchesAsciiIgnoreCase(value, p, "scrollable:");
  }

  private static boolean regionMatchesAsciiIgnoreCase(String s, int offset, String lower) {
    int n = lower.length();
    if (offset + n > s.length()) return false;
    for (int j = 0; j < n; j++) {
      char hc = s.charAt(offset + j);
      char nc = lower.charAt(j);
      if (hc != nc && (nc < 'a' || nc > 'z' || hc != (char) (nc - 32))) {
        return false;
      }
    }
    return true;
  }

  private static boolean containsIgnoreCaseAscii(String haystack, String needleLower) {
    int nLen = needleLower.length();
    int limit = haystack.length() - nLen;
    if (limit < 0) return false;
    char firstLower = needleLower.charAt(0);
    char firstUpper = (char) (firstLower - 32);
    for (int i = 0; i <= limit; i++) {
      char c = haystack.charAt(i);
      if (c != firstLower && c != firstUpper) continue;
      boolean match = true;
      for (int j = 1; j < nLen; j++) {
        char hc = haystack.charAt(i + j);
        char nc = needleLower.charAt(j);
        if (hc != nc && hc != (char) (nc - 32)) {
          match = false;
          break;
        }
      }
      if (match) return true;
    }
    return false;
  }
}
