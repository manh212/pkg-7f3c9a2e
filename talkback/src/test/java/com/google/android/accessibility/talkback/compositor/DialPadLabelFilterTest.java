package com.google.android.accessibility.talkback.compositor;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class DialPadLabelFilterTest {
  @Test
  public void stripsTelephoneLettersOnlyInDialers() {
    assertEquals("2", DialPadLabelFilter.filter("com.google.android.dialer", "2, A B C"));
    assertEquals("7", DialPadLabelFilter.filter("com.android.dialer", "7 (PQRS)"));
    assertEquals("9", DialPadLabelFilter.filter("com.samsung.android.dialer", "9 W X Y Z"));
  }

  @Test
  public void stripsSpokenVietnameseAndEnglishDigitPrefixes() {
    assertEquals("2", DialPadLabelFilter.filter("com.android.contacts", "hai A B C"));
    assertEquals("3", DialPadLabelFilter.filter("com.android.contacts", "ba D E F"));
    assertEquals("4", DialPadLabelFilter.filter("com.android.contacts", "bốn G H I"));
    assertEquals("5", DialPadLabelFilter.filter("com.android.contacts", "năm J K L"));
    assertEquals("6", DialPadLabelFilter.filter("com.android.contacts", "sáu M N O"));
    assertEquals("7", DialPadLabelFilter.filter("com.android.contacts", "bảy P Q R S"));
    assertEquals("8", DialPadLabelFilter.filter("com.android.contacts", "tám T U V"));
    assertEquals("9", DialPadLabelFilter.filter("com.android.contacts", "chín W X Y Z"));
    assertEquals("2", DialPadLabelFilter.filter("com.android.incallui", "two A B C"));
    assertEquals("9", DialPadLabelFilter.filter("com.samsung.android.incallui", "nine W X Y Z"));
  }

  @Test
  public void stripsSecondaryFunctionsFromSpecialDialPadKeys() {
    assertEquals("1", DialPadLabelFilter.filter("com.android.contacts", "một Thư thoại "));
    assertEquals("0", DialPadLabelFilter.filter("com.android.contacts", "không +"));
    assertEquals("*", DialPadLabelFilter.filter("com.android.contacts", "Dấu sao Dấu phẩy ,"));
    assertEquals("#", DialPadLabelFilter.filter("com.android.contacts", "Dấu thăng Dấu chấm phẩy ;"));
    assertEquals("1", DialPadLabelFilter.filter("com.google.android.dialer", "1, Voicemail"));
    assertEquals("0", DialPadLabelFilter.filter("com.google.android.dialer", "0 +"));
    assertEquals("*", DialPadLabelFilter.filter("com.google.android.dialer", "Star, comma ,"));
    assertEquals("#", DialPadLabelFilter.filter("com.google.android.dialer", "Pound, semicolon ;"));
  }

  @Test
  public void preservesNumbersAndUnrelatedDescriptions() {
    assertEquals("01 +", DialPadLabelFilter.filter("com.android.contacts", "01 +"));
    assertEquals("1 Thư thoại công ty", DialPadLabelFilter.filter("com.android.contacts", "1 Thư thoại công ty"));
    assertEquals("Dấu sao yêu thích", DialPadLabelFilter.filter("com.android.contacts", "Dấu sao yêu thích"));
    assertEquals("không +", DialPadLabelFilter.filter("com.example.keyboard", "không +"));
  }

  @Test
  public void preservesOrdinaryDigitsAndOtherApplications() {
    assertEquals("2 ABC", DialPadLabelFilter.filter("com.example.messages", "2 ABC"));
    assertEquals("hai A B C", DialPadLabelFilter.filter("com.example.messages", "hai A B C"));
    assertEquals("234", DialPadLabelFilter.filter("com.google.android.dialer", "234"));
    assertEquals("2 ABC notes", DialPadLabelFilter.filter("com.google.android.dialer", "2 ABC notes"));
    assertEquals("hai A B C ghi chú", DialPadLabelFilter.filter("com.android.contacts", "hai A B C ghi chú"));
    assertEquals("*", DialPadLabelFilter.filter("com.google.android.dialer", "*"));
    assertEquals("#", DialPadLabelFilter.filter("com.google.android.dialer", "#"));
  }
}
