package com.google.android.accessibility.talkback.compositor;

import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DialPadLabelFilter {
  private static final Pattern LEADING_TOKEN_PATTERN =
      Pattern.compile("^([^\\s,.;:()\\-]+)[\\s,.;:()\\-]*(.+)$");

  private static final Pattern[] SECONDARY_KEY_LABELS = {
    Pattern.compile("^(?:1|một|one)[\\s,;:()\\-]+(?:thư thoại|voice\\s?mail)$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE),
    Pattern.compile("^(?:0|không|zero)[\\s,;:()\\-]*\\+$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE),
    Pattern.compile("^(?:\\*|dấu sao|sao|asterisk|star)[\\s,;:()\\-]+(?:dấu phẩy|comma)[\\s,]*$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE),
    Pattern.compile("^(?:#|dấu thăng|thăng|hash|pound)[\\s,;:()\\-]+(?:dấu chấm phẩy|semicolon)[\\s;]*$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
  };
  private static final String[] SECONDARY_KEYS = {"1", "0", "*", "#"};

  private DialPadLabelFilter() {}

  public static CharSequence filter(
      AccessibilityNodeInfoCompat node, CharSequence label) {
    if (node == null || !node.isClickable() || node.getPackageName() == null) {
      return label;
    }
    return filter(node.getPackageName().toString(), label);
  }

  static CharSequence filter(String packageName, CharSequence label) {
    if (label == null || !isDialerPackage(packageName)) {
      return label;
    }
    String trimmed = label.toString().trim().replaceAll("\\s+", " ");
    for (int i = 0; i < SECONDARY_KEY_LABELS.length; i++) {
      if (SECONDARY_KEY_LABELS[i].matcher(trimmed).matches()) return SECONDARY_KEYS[i];
    }
    if (trimmed.length() < 2) {
      return label;
    }

    // 1. Direct leading digit form: "2ABC", "2, A B C", "7 (PQRS)", "9 W X Y Z"
    char first = trimmed.charAt(0);
    if (first >= '2' && first <= '9') {
      String restCompact =
          trimmed.substring(1).replaceAll("[\\s,.;:()\\-]+", "").toUpperCase(Locale.ROOT);
      if (restCompact.equals(lettersForDigit(first))) {
        return String.valueOf(first);
      }
    }

    // 2. Spelled-out digit word form (e.g. Realme/OPPO Vietnamese "hai A B C", "chín W X Y Z",
    //    or English "two A B C", "nine W X Y Z")
    Matcher matcher = LEADING_TOKEN_PATTERN.matcher(trimmed);
    if (matcher.matches()) {
      char spokenDigit = parseSpokenDigit(matcher.group(1));
      if (spokenDigit != 0) {
        String restCompact =
            matcher.group(2).replaceAll("[\\s,.;:()\\-]+", "").toUpperCase(Locale.ROOT);
        if (restCompact.equals(lettersForDigit(spokenDigit))) {
          return String.valueOf(spokenDigit);
        }
      }
    }
    return label;
  }

  private static boolean isDialerPackage(String packageName) {
    return packageName.equals("com.google.android.dialer")
        || packageName.equals("com.android.dialer")
        || packageName.equals("com.samsung.android.dialer")
        || packageName.equals("com.android.contacts")
        || packageName.endsWith(".dialer")
        || packageName.endsWith(".incallui")
        || packageName.endsWith(".contacts");
  }

  private static char parseSpokenDigit(String token) {
    if (token == null || token.isEmpty()) {
      return 0;
    }
    return switch (token.toLowerCase(Locale.ROOT)) {
      case "2", "hai", "two" -> '2';
      case "3", "ba", "three" -> '3';
      case "4", "bốn", "tư", "four" -> '4';
      case "5", "năm", "five" -> '5';
      case "6", "sáu", "six" -> '6';
      case "7", "bảy", "seven" -> '7';
      case "8", "tám", "eight" -> '8';
      case "9", "chín", "nine" -> '9';
      default -> 0;
    };
  }

  private static String lettersForDigit(char digit) {
    return switch (digit) {
      case '2' -> "ABC";
      case '3' -> "DEF";
      case '4' -> "GHI";
      case '5' -> "JKL";
      case '6' -> "MNO";
      case '7' -> "PQRS";
      case '8' -> "TUV";
      case '9' -> "WXYZ";
      default -> "";
    };
  }
}
