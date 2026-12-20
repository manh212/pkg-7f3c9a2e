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

import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import java.util.Collections;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Unit tests for {@link BeAccessibilityHelper}. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class BeAccessibilityHelperTest {

  @Before
  public void setUp() {
    AppEnhancementPlugins.setPlugins(AppEnhancementPlugins.BE, 0, Collections.emptyList());
  }

  @After
  public void tearDown() {
    AppEnhancementPlugins.setPlugins(0, 0, Collections.emptyList());
  }

  @Test
  public void isBePackage_matchesOnlyBeCustomer() {
    assertTrue(BeAccessibilityHelper.isBePackage("xyz.be.customer"));
    assertFalse(BeAccessibilityHelper.isBePackage("com.grabtaxi.passenger"));
    assertFalse(BeAccessibilityHelper.isBePackage(null));
  }

  @Test
  public void cleanBeText_stripsImageSpanUrlsResourceIdsAndDdCurrency() {
    assertEquals(
        "Lotteria - Xô Viết Nghệ Tĩnh",
        BeAccessibilityHelper.cleanBeText("<imagespan> Lotteria - Xô Viết Nghệ Tĩnh"));
    assertEquals(
        "Hội Chủ Shop",
        BeAccessibilityHelper.cleanBeText(
            "Hội Chủ Shop https://imgcdn.be.com.vn/delivery/17122025_pad_home_util_seller_club.png"));
    assertEquals("", BeAccessibilityHelper.cleanBeText("2131231370"));
    assertEquals("46.400₫", BeAccessibilityHelper.cleanBeText("46.400:dd:"));
    assertEquals(
        "Đã tiết kiệm 31.000đ.",
        BeAccessibilityHelper.cleanBeText("👍 Đã tiết kiệm 31.000đ."));
  }

  @Test
  public void cleanBeDescription_stripsUniversalFlutterKeysAndTranslatesButtons() {
    assertEquals(
        "Quay lại",
        BeAccessibilityHelper.cleanBeDescription("btn_back_home_food", null));
    assertEquals(
        "Đóng",
        BeAccessibilityHelper.cleanBeDescription("btn_close_promotion_screen", null));
    assertEquals(
        "Xuất hóa đơn",
        BeAccessibilityHelper.cleanBeDescription("btn_checkout_invoice", null));
    assertEquals(
        "Flash Sale",
        BeAccessibilityHelper.cleanBeDescription("lbl_flash_sale_title", null));
    assertEquals(
        "Món gợi ý thêm",
        BeAccessibilityHelper.cleanBeDescription("lbl_suggest_item_title", null));
  }

  @Test
  public void cleanBeDescription_formatsFoodHomeAndTabsCleanly() {
    assertEquals(
        "Địa chỉ giao hàng: Tiệm Quần Áo De Plage",
        BeAccessibilityHelper.cleanBeDescription(
            "view_homescreen_delivery_address\nTiệm Quần Áo De Plage", null));
    assertEquals(
        "Tìm kiếm: Mì Cay Sasin - Mua 1 Tặng 1",
        BeAccessibilityHelper.cleanBeDescription(
            "tf_search_tab_home\nMì Cay Sasin - Mua 1 Tặng 1", null));
    assertEquals(
        "Highlands Coffee - M2T1 Freeze tặng Trà",
        BeAccessibilityHelper.cleanBeDescription(
            "item_tab_home_filter_FD_BRA_B1_(1) Highlands Coffee - M2T1 Freeze tặng  Trà_19165_301126_301126_HCM_NA",
            null));
    assertEquals(
        "Trà sữa",
        BeAccessibilityHelper.cleanBeDescription(
            "item_highlight_category_Trà sữa\nTrà sữa", null));
  }

  @Test
  public void cleanBeDescription_formatsDishDetailCheckoutCartAndCoupons() {
    assertEquals(
        "Ruby Vải Hoa Hồng, 46.400đ, giá gốc 58.000đ, 3/880 phần, 3 đã bán",
        BeAccessibilityHelper.cleanBeDescription(
            "3\n/880 \nphần\nlbl_dish_detail_name_14115198\nRuby Vải Hoa Hồng\n58.000đ\nlbl_dish_detail_price_14115198\n46.400đ\n3 đã bán",
            null));

    assertEquals(
        "Nguyên vị, 0đ",
        BeAccessibilityHelper.cleanBeDescription(
            "radio_button_customize_item_option_Nguyên vị \nNguyên vị \n0đ", null));

    assertEquals(
        "1 phần Ruby Vải Hoa Hồng, Đường: Giảm Ngọt, 46.400đ, giá gốc 58.000đ",
        BeAccessibilityHelper.cleanBeDescription(
            "view_checkout_dish_order_item_8042214115198(884010(17410457), 884011(3959195))1false\nx1\nRuby Vải Hoa Hồng\nĐường: Giảm Ngọt \nSửa\n46.400đ\n58.000đ",
            null));

    assertEquals(
        "Giỏ hàng: 1 món",
        BeAccessibilityHelper.cleanBeDescription("btn_resto_detail_view_cart\n1", null));

    assertEquals(
        "Xem đơn hàng, 46.400đ",
        BeAccessibilityHelper.cleanBeDescription(
            "btn_resto_detail_confirm_order\nXem đơn hàng • 46.400đ", null));

    assertEquals(
        "Giảm 16K, thêm nhiều ưu đãi - BE165, Đơn hàng từ 40K, Đã chọn",
        BeAccessibilityHelper.cleanBeDescription(
            "food_coupon_item_7955136094_selected\nGiảm 16K, thêm nhiều ưu đãi - BE165\nĐơn hàng từ 40K",
            null));
  }

  @Test
  public void rideBooking_offscreenBottomBarIsVisibleAndLabeled() {
    AccessibilityNodeInfoCompat bottomBar = makeBeNode("xyz.be.customer:id/cvBottomAction", "android.view.ViewGroup", false);
    AccessibilityNodeInfoCompat btnConfirm = makeBeNode("xyz.be.customer:id/btnConfirm", "android.view.View", false);
    btnConfirm.setClickable(true);
    AccessibilityNodeInfoCompat tvConfirm = makeBeNode("xyz.be.customer:id/tvConfirm", "android.widget.TextView", false);
    tvConfirm.setText("Đặt beBike");
    addChild(btnConfirm, tvConfirm);
    addChild(bottomBar, btnConfirm);

    AccessibilityNodeInfoCompat lltPayment = makeBeNode("xyz.be.customer:id/lltPayment", "android.view.View", false);
    lltPayment.setClickable(true);
    AccessibilityNodeInfoCompat tvPayment = makeBeNode("xyz.be.customer:id/tvPaymentValue", "android.widget.TextView", false);
    tvPayment.setText("Cake by VPBank*0580");
    addChild(lltPayment, tvPayment);
    addChild(bottomBar, lltPayment);

    assertTrue(BeAccessibilityHelper.isForceVisibleBottomAction(btnConfirm));
    assertTrue(AccessibilityNodeInfoUtils.isVisible(btnConfirm));
    assertEquals("Đặt beBike", BeAccessibilityHelper.filterContentDescription(btnConfirm, null));
    assertEquals(Integer.valueOf(Role.ROLE_BUTTON), BeAccessibilityHelper.getRoleOverride(btnConfirm));
    assertEquals(
        "Phương thức thanh toán: Cake by VPBank*0580",
        BeAccessibilityHelper.filterContentDescription(lltPayment, null));
    assertEquals(Integer.valueOf(Role.ROLE_BUTTON), BeAccessibilityHelper.getRoleOverride(lltPayment));
  }

  @Test
  public void rideBooking_hidesOverlayLabelsCoinSwitchAndSelectedServiceTab() {
    AccessibilityNodeInfoCompat overlay = makeBeNode("xyz.be.customer:id/fltOverlay", "android.widget.FrameLayout", true);
    overlay.setClickable(true);
    assertTrue(BeAccessibilityHelper.shouldHideNode(overlay));

    AccessibilityNodeInfoCompat bottomBar = makeBeNode("xyz.be.customer:id/cvBottomAction", "android.view.ViewGroup", false);
    AccessibilityNodeInfoCompat coinRow = makeBeNode(null, "android.view.View", false);
    AccessibilityNodeInfoCompat coinText = makeBeNode(null, "android.widget.TextView", false);
    coinText.setText("Dùng 1.000 xu");
    AccessibilityNodeInfoCompat coinToggle = makeBeNode(null, "android.view.View", false);
    coinToggle.setClickable(true);
    AccessibilityNodeInfoCompat cashbackText = makeBeNode(null, "android.widget.TextView", false);
    cashbackText.setText("Hoàn đến 5%");
    addChild(coinRow, coinText);
    addChild(coinRow, coinToggle);
    addChild(coinRow, cashbackText);
    addChild(bottomBar, coinRow);

    assertEquals(
        "Dùng 1.000 xu, Hoàn đến 5%",
        BeAccessibilityHelper.filterContentDescription(coinToggle, null));
    assertEquals(Integer.valueOf(Role.ROLE_SWITCH), BeAccessibilityHelper.getRoleOverride(coinToggle));
    assertTrue(BeAccessibilityHelper.shouldHideNode(coinText));
    assertTrue(BeAccessibilityHelper.shouldHideNode(cashbackText));

    AccessibilityNodeInfoCompat selectedTab = makeBeNode("xyz.be.customer:id/flType", "android.view.View", true);
    selectedTab.setClickable(false);
    selectedTab.setFocused(true);
    AccessibilityNodeInfoCompat tabText = makeBeNode("xyz.be.customer:id/tvType", "android.widget.TextView", true);
    tabText.setText("beTaxi");
    addChild(selectedTab, tabText);

    assertEquals("beTaxi, Đã chọn", BeAccessibilityHelper.filterContentDescription(selectedTab, null));
    assertEquals(Integer.valueOf(Role.ROLE_ACTION_BAR_TAB), BeAccessibilityHelper.getRoleOverride(selectedTab));
  }

  private static AccessibilityNodeInfoCompat makeBeNode(String viewId, String className, boolean visible) {
    AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
    info.setPackageName("xyz.be.customer");
    info.setClassName(className);
    if (viewId != null) {
      info.setViewIdResourceName(viewId);
    }
    info.setVisibleToUser(visible);
    return AccessibilityNodeInfoCompat.wrap(info);
  }

  private static void addChild(AccessibilityNodeInfoCompat parent, AccessibilityNodeInfoCompat child) {
    org.robolectric.Shadows.shadowOf(parent.unwrap()).addChild(child.unwrap());
  }
}
