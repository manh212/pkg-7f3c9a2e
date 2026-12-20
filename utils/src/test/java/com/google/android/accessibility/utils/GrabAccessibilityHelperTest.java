/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Unit tests for {@link GrabAccessibilityHelper}. */
@RunWith(JUnit4.class)
public final class GrabAccessibilityHelperTest {

  @Before
  public void setUp() {
    AppEnhancementPlugins.setPlugins(AppEnhancementPlugins.GRAB, 0, Collections.emptyList());
  }

  @After
  public void tearDown() {
    AppEnhancementPlugins.setPlugins(0, 0, Collections.emptyList());
  }

  @Test
  public void isGrabPackage_matchesOnlyGrab() {
    assertTrue(GrabAccessibilityHelper.isGrabPackage("com.grabtaxi.passenger"));
    assertFalse(GrabAccessibilityHelper.isGrabPackage("com.zing.zalo"));
    assertFalse(GrabAccessibilityHelper.isGrabPackage(null));
  }

  @Test
  public void cleanGrabText_normalizesRatingsTokensAndNoise() {
    assertEquals(
        "Quảng cáo · 2.6 km · 4.6 sao",
        GrabAccessibilityHelper.cleanGrabText("Quảng cáo · 2.6 km · i 4.6"));
    assertEquals(
        "4.7 sao, 3 đánh giá · Mì",
        GrabAccessibilityHelper.cleanGrabText("i 4.7 (3) · Mì"));
    assertEquals(
        "Gộp đơn hai quán, chỉ một phí giao",
        GrabAccessibilityHelper.cleanGrabText("Gộp đơn hai quán, chỉ một phí giao [icon]"));
    assertEquals(
        "Ưu tiên, 19 phút",
        GrabAccessibilityHelper.cleanGrabText("Ưu tiên \uFFFD • 19 phút"));
    assertEquals(
        "0km, 1 Thọ Lão, P.Hai Bà Trưng",
        GrabAccessibilityHelper.cleanGrabText("0km  •  1 Thọ Lão, n/a, P.Hai Bà Trưng"));
    assertEquals("Thanh toán", GrabAccessibilityHelper.cleanGrabText("Payment"));
    assertEquals("Thêm thẻ", GrabAccessibilityHelper.cleanGrabText("Add a card"));
  }

  @Test
  public void cleanGrabDescription_stripsTechnicalLabelsAndLocalizesPins() {
    assertEquals("", GrabAccessibilityHelper.cleanGrabDescription("DuxtonIconButton"));
    assertEquals("", GrabAccessibilityHelper.cleanGrabDescription("CategoryIcon"));
    assertEquals("", GrabAccessibilityHelper.cleanGrabDescription("checkbox_tick"));
    assertEquals("", GrabAccessibilityHelper.cleanGrabDescription("FEED_ADS_EXTERNAL"));
    assertEquals("Thẻ", GrabAccessibilityHelper.cleanGrabDescription("ThẻCODE_PAYMENT_LIST_ITEM_TITLE"));
    assertEquals("", GrabAccessibilityHelper.cleanGrabDescription("CODE_OFFER_MESSAGE"));
    assertEquals(
        "Bản đồ Grab",
        GrabAccessibilityHelper.cleanGrabDescription(
            "Showing a Map created with grabmap. Scroll by dragging two fingers."));
    assertEquals(
        "Điểm đến: Bến Xe Giáp Bát",
        GrabAccessibilityHelper.cleanGrabDescription("DropOff-: Bến Xe Giáp Bát"));
    assertEquals(
        "Điểm đón: 1 Ngõ 1 Thọ Lão",
        GrabAccessibilityHelper.cleanGrabDescription("PickUp: 1 Ngõ 1 Thọ Lão"));
  }

  @Test
  public void formatDishParts_ordersNameBeforePriceAndAppendsCurrency() {
    assertEquals(
        "Tô đầy đủ, 49.000đ, Bán chạy",
        GrabAccessibilityHelper.formatDishParts(Arrays.asList("Bán chạy", "Tô đầy đủ", "49.000")));
    assertEquals(
        "Bún đậu mắm tôm, 45.000₫",
        GrabAccessibilityHelper.formatDishParts(Arrays.asList("45.000₫", "Bún đậu mắm tôm")));
  }

  @Test
  public void formatVehicleOptionParts_formatsPriceSeatsAndPoints() {
    assertEquals(
        "Bike Phổ Thông, 26.000₫, Đón trong 2 phút, 1 chỗ, giá gốc 28.000₫, Xe máy",
        GrabAccessibilityHelper.formatVehicleOptionParts(
            Arrays.asList("Bike Phổ Thông", "26.000₫", "Đón trong 2 phút", "  •  ", "1", "28.000₫", "Xe máy")));
    assertEquals(
        "Car Xe Điện (EV), 45.000₫, Đón trong 4 phút, 4 chỗ",
        GrabAccessibilityHelper.formatVehicleOptionParts(
            Arrays.asList("Car Xe Điện (EV)", "45.000₫", "Đón trong 4 phút", "  •  ", "4", "4 chỗ")));
    assertEquals(
        "Car 6 chỗ ngồi, 73.000₫, Đón trong 4 phút, 6 chỗ, +100 điểm, Ô tô",
        GrabAccessibilityHelper.formatVehicleOptionParts(
            Arrays.asList("Car 6 chỗ ngồi", "73.000₫", "Đón trong 4 phút", "  •  ", "6", "+100", "Ô tô")));
  }
}
