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

import android.text.TextUtils;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Accessibility optimizations and universal text/focus cleanup for Be ({@code xyz.be.customer}):
 *
 * <ul>
 *   <li>Universal Flutter/Compose sanitizer: strips technical keys ({@code lbl_*}, {@code btn_*},
 *       {@code tab_*}, {@code view_*}, {@code list_tile_*}, {@code textfield_*}, {@code
 *       radio_button_*}, {@code item_*}, {@code food_coupon_item_*}, {@code vehicleType_*}, {@code
 *       tf_*}), image URLs, Android resource IDs ({@code 213xxxxxxx}), {@code <imagespan>}, and
 *       normalizes {@code :dd:} to {@code ₫}.
 *   <li>Translates {@code _selected} technical suffixes into {@code Đã chọn}, and maps unlabeled
 *       {@code btn_*} icons to Vietnamese labels across all Be screens.
 *   <li>Hides Google Map clutter, empty ad banners, decorative icons, and technical-key wrapper
 *       nodes so focus goes straight to real controls.
 *   <li>Groups Home restaurant cards, Pickup POI rows (with {@code ivMore} in Actions menu),
 *       Vehicle option cards (with {@code imgInfo} in Actions menu), BeFood filter tabs, BeFood
 *       restaurant cards, BeFood flash-sale dish cards (with quick-add / quantity actions), payment
 *       method button, and 2-layer coupon wrappers into single clean focus stops.
 * </ul>
 */
public final class BeAccessibilityHelper {

  public static final String BE_PACKAGE = "xyz.be.customer";
  private static final String ID_PREFIX = BE_PACKAGE + ":id/";

  // Home & Ads
  private static final String ID_BANNER_ADS_BG = ID_PREFIX + "banner_ads_bg";
  private static final String ID_BANNER_FOOD_IMAGE = ID_PREFIX + "banner_food_image";
  private static final String ID_SINGLE_IMG = ID_PREFIX + "single_img";
  private static final String ID_CV_FLOATING_BANNER = ID_PREFIX + "cvFloatingBanner";
  private static final String ID_TEXT_NAME_RESTAURANT = ID_PREFIX + "text_name_restaurant";
  private static final String ID_TEXT_DISTANCE_RESTAURANT = ID_PREFIX + "text_distance_restaurant";
  private static final String ID_TEXT_RATING_RESTAURANT = ID_PREFIX + "text_rating_restaurant";
  private static final String ID_PROMO_RESTAURANT_CONTAINER =
      ID_PREFIX + "promo_restaurant_container";

  // Map & Pickup POI
  private static final String ID_MAP_CONTAINER = ID_PREFIX + "mapContainer";
  private static final String ID_MARKER_PIN = ID_PREFIX + "markerPin";
  private static final String ID_BTN_BACK = ID_PREFIX + "btnBack";
  private static final String ID_BTN_LOCATION = ID_PREFIX + "btnLocation";
  private static final String ID_IV_EDIT = ID_PREFIX + "ivEdit";
  private static final String ID_IV_MORE = ID_PREFIX + "ivMore";
  private static final String ID_LLT_ADDRESS_INFO = ID_PREFIX + "lltAddressInfo";
  private static final String ID_RCV_POI = ID_PREFIX + "rcvPoi";
  private static final String ID_TV_ADDR_NAME_SELECTED = ID_PREFIX + "tvAddressNameSelected";
  private static final String ID_TV_ADDR_SELECTED = ID_PREFIX + "tvAddressSelected";
  private static final String ID_TV_ADDR_NAME_UNSELECTED = ID_PREFIX + "tvAddressNameUnSelected";

  // Ride Booking (Fare / Vehicle selection)
  private static final String ID_BACK_CONTAINER = ID_PREFIX + "back_container";
  private static final String ID_PICKUP_VALUE = ID_PREFIX + "pickup_value";
  private static final String ID_DROPOFF_VALUE = ID_PREFIX + "dropoff_value";
  private static final String ID_BTN_SWAP = ID_PREFIX + "btn_swap";
  private static final String ID_BTN_ADD_STOP_POINT = ID_PREFIX + "btn_add_stop_point";
  private static final String ID_CV_MIDDLE_ACTION = ID_PREFIX + "cvMiddleAction";
  private static final String ID_LL_ITEM_VEHICLE = ID_PREFIX + "llItemVehicle";
  private static final String ID_TV_VEHICLE_NAME = ID_PREFIX + "tvVehicleName";
  private static final String ID_TV_VEHICLE_SUBNAME = ID_PREFIX + "tvVehicleSubName";
  private static final String ID_TV_SEAT = ID_PREFIX + "tvSeat";
  private static final String ID_TV_VEHICLE_FARE = ID_PREFIX + "tvVehicleFare";
  private static final String ID_TV_VEHICLE_OLD_FARE = ID_PREFIX + "tvVehicleOldFare";
  private static final String ID_IMG_INFO = ID_PREFIX + "imgInfo";
  private static final String ID_IMV_RIDE_DETAILS = ID_PREFIX + "imvRideDetails";
  private static final String ID_LLT_NOTE = ID_PREFIX + "lltNote";
  private static final String ID_LLT_PROMO = ID_PREFIX + "lltPromo";
  private static final String ID_TV_PROMO_VALID_COUNT = ID_PREFIX + "tvPromoValidCount";
  private static final String ID_TV_PROMO_TITLE = ID_PREFIX + "tvPromoTitle";
  private static final String ID_CV_BOTTOM_ACTION = ID_PREFIX + "cvBottomAction";
  private static final String ID_FLT_OVERLAY = ID_PREFIX + "fltOverlay";
  private static final String ID_BOOK_FOR_OTHER = ID_PREFIX + "book_for_other_container";
  private static final String ID_FL_TYPE = ID_PREFIX + "flType";
  private static final String ID_TV_TYPE = ID_PREFIX + "tvType";
  private static final String ID_LLT_PAYMENT = ID_PREFIX + "lltPayment";
  private static final String ID_TV_PAYMENT_VALUE = ID_PREFIX + "tvPaymentValue";
  private static final String ID_LLT_SCHEDULE = ID_PREFIX + "lltSchedule";
  private static final String ID_LLT_BE_NOW = ID_PREFIX + "lltBeNow";
  private static final String ID_BTN_CONFIRM = ID_PREFIX + "btnConfirm";
  private static final String ID_TV_CONFIRM = ID_PREFIX + "tvConfirm";

  // Delivery (Compose unprefixed IDs)
  private static final String RAW_BTN_BACK = "btnBack";
  private static final String RAW_BTN_SWAP = "btnSwap";
  private static final String RAW_PROMOTION_ITEM = "promotion_item";
  private static final String RAW_BANNER_ITEM = "banner_item";
  private static final String RAW_BANNER_GIAM_50K = "banner_giam_den_50k";

  // Patterns for universal sanitizer
  private static final Pattern IMAGE_SPAN_PATTERN = Pattern.compile("<imagespan>\\s*");
  private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+");
  private static final Pattern RESOURCE_ID_PATTERN = Pattern.compile("^213\\d{6,8}$");
  private static final Pattern TECH_LINE_PREFIX_PATTERN =
      Pattern.compile(
          "^(?:lbl|btn|tab|view|list_tile|textfield|radio_button|item|food_coupon_item|vehicleType|bottom_bar|tf)_[A-Za-z0-9_().\\-]+");
  private static final Pattern TAB_FILTER_INLINE_PATTERN =
      Pattern.compile(
          "^item_tab_home_filter_(?:[A-Z0-9_]+_\\(\\d+\\)\\s*)?(.+?)(?:_\\d{4,}.*)?$");
  private static final Pattern HIGHLIGHT_CAT_PATTERN =
      Pattern.compile("^item_highlight_category_(.+)$");
  private static final Pattern SUGGEST_NAME_PATTERN =
      Pattern.compile("^lbl_suggest_item_name_\\d+_(.+)$");
  private static final Pattern CUSTOMIZE_NAME_PATTERN =
      Pattern.compile("^lbl_customize_item_name_(.+)$");
  private static final Pattern RADIO_OPTION_PATTERN =
      Pattern.compile("^radio_button_customize_item_option_(.+)$");
  private static final Pattern RATING_ONLY_PATTERN = Pattern.compile("^\\d+(?:[.,]\\d+)?$");
  private static final Pattern RATING_WITH_COUNT_PATTERN =
      Pattern.compile("^(\\d+(?:[.,]\\d+)?)\\s*\\((\\d+)\\)$");
  private static final Pattern PRICE_PATTERN = Pattern.compile("^\\d{1,3}(?:\\.\\d{3})+(?:đ|₫)$");
  private static final Pattern SEAT_TEXT_PATTERN =
      Pattern.compile("(\\d+\\s*(?:chỗ|khách))", Pattern.CASE_INSENSITIVE);
  private static final Pattern NUMBER_ONLY_PATTERN = Pattern.compile("^\\d+$");
  private static final Pattern PROMO_TAB_PATTERN =
      Pattern.compile("^Tab\\s+\\d+\\s+trong\\s+tổng\\s+số\\s+\\d+$");

  private static final int MAX_DEPTH = 10;

  private BeAccessibilityHelper() {}

  public static boolean isBePackage(@Nullable CharSequence packageName) {
    if (!AppEnhancementPlugins.isLegacyFallbackEnabled(AppEnhancementPlugins.BE)) return false;
    return packageName != null && BE_PACKAGE.contentEquals(packageName);
  }

  public static boolean isBeNode(@Nullable AccessibilityNodeInfoCompat node) {
    return node != null && isBePackage(node.getPackageName());
  }

  /**
   * Be's Ride Booking bottom bar ({@code cvBottomAction}) is often flagged {@code offscreen}
   * ({@code isVisibleToUser() == false}) by Compose/CoordinatorLayout while the vehicle sheet is
   * shown, hiding payment, promo, schedule, and the main booking button ({@code btnConfirm}).
   */
  public static boolean isForceVisibleBottomAction(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isBeNode(node)) {
      return false;
    }
    String id = node.getViewIdResourceName();
    return (ID_CV_BOTTOM_ACTION.equals(id) || isDescendantOfId(node, ID_CV_BOTTOM_ACTION))
        && !shouldHideNode(node);
  }

  // ===== 1. Text & ContentDescription Filtering =====

  public static @Nullable CharSequence filterText(
      @Nullable AccessibilityNodeInfoCompat node, @Nullable CharSequence text) {
    if (!isBeNode(node) || text == null || text.length() == 0) {
      return text;
    }
    String id = node.getViewIdResourceName();
    if (ID_PICKUP_VALUE.equals(id)) {
      return "Điểm đón: " + cleanBeText(text.toString());
    }
    if (ID_DROPOFF_VALUE.equals(id)) {
      return "Điểm đến: " + cleanBeText(text.toString());
    }
    String cleaned = cleanBeText(text.toString());
    return cleaned.isEmpty() ? "" : cleaned;
  }

  public static @Nullable CharSequence filterContentDescription(
      @Nullable AccessibilityNodeInfoCompat node, @Nullable CharSequence description) {
    if (!isBeNode(node)) {
      return description;
    }

    // Grouped cards build their own clean combined speech
    if (isHomeRestaurantCard(node)) {
      return buildHomeRestaurantCardText(node);
    }
    if (isPickupPoiRow(node)) {
      return buildPickupPoiRowText(node);
    }
    if (isVehicleOptionCard(node)) {
      return buildVehicleOptionCardText(node);
    }
    if (isDeliveryPromotionItem(node)) {
      return buildJoinedChildText(node);
    }
    if (isBeFoodTabWrapper(node)) {
      return buildBeFoodTabText(node);
    }
    if (isBeFoodRestaurantCard(node)) {
      return buildBeFoodRestaurantCardText(node);
    }
    if (isBeFoodFlashSaleDishCard(node)) {
      return buildBeFoodFlashSaleDishText(node);
    }
    if (isCheckoutPaymentMethodButton(node)) {
      String childText = buildJoinedChildText(node);
      return childText.isEmpty() ? "Phương thức thanh toán" : "Phương thức thanh toán: " + childText;
    }
    if (isCouponDoubleWrapper(node)) {
      return buildCouponWrapperText(node);
    }

    // Specific unlabeled buttons
    String id = node.getViewIdResourceName();
    if (ID_BTN_BACK.equals(id) || RAW_BTN_BACK.equals(id) || ID_BACK_CONTAINER.equals(id)) {
      return "Quay lại";
    }
    if (ID_BTN_LOCATION.equals(id)) {
      return "Vị trí hiện tại";
    }
    if (ID_IV_EDIT.equals(id)) {
      return "Chỉnh sửa điểm đón";
    }
    if (ID_IV_MORE.equals(id)) {
      return "Chi tiết địa điểm";
    }
    if (ID_BTN_SWAP.equals(id)) {
      return "Đảo chiều điểm đón và điểm đến";
    }
    if (RAW_BTN_SWAP.equals(id)) {
      return "Đảo chiều nơi lấy và nơi nhận";
    }
    if (ID_BTN_ADD_STOP_POINT.equals(id)) {
      return "Thêm điểm dừng";
    }
    if (ID_IMG_INFO.equals(id)) {
      return "Thông tin chi tiết";
    }
    if (ID_IMV_RIDE_DETAILS.equals(id)) {
      return "Chi tiết chuyến đi";
    }
    if (ID_LLT_NOTE.equals(id)) {
      return "Ghi chú cho tài xế";
    }
    if (ID_LLT_PROMO.equals(id)) {
      String count = findFirstTextById(node, ID_TV_PROMO_VALID_COUNT);
      if (!count.isEmpty()) {
        return "Ưu đãi, có " + count + " ưu đãi";
      }
      return "Ưu đãi";
    }
    if (ID_LLT_PAYMENT.equals(id)) {
      String payment = cleanBeText(findFirstTextById(node, ID_TV_PAYMENT_VALUE));
      return payment.isEmpty() ? "Phương thức thanh toán" : "Phương thức thanh toán: " + payment;
    }
    if (ID_BTN_CONFIRM.equals(id)) {
      String confirm = cleanBeText(findFirstTextById(node, ID_TV_CONFIRM));
      if (!confirm.isEmpty()) {
        return confirm;
      }
    }
    if (ID_FL_TYPE.equals(id)) {
      String tabLabel = cleanBeText(findFirstTextById(node, ID_TV_TYPE));
      if (!tabLabel.isEmpty()) {
        return isRideServiceTabSelected(node) ? tabLabel + ", Đã chọn" : tabLabel;
      }
    }
    if (isBottomActionCoinToggle(node)) {
      AccessibilityNodeInfoCompat parent = node.getParent();
      if (parent != null) {
        String joined = buildCoinRowLabel(parent);
        if (!joined.isEmpty()) {
          return joined;
        }
      }
      return "Dùng xu";
    }
    if (isMiddleActionLocationButton(node)) {
      return "Vị trí hiện tại";
    }

    // BeFood merchant header unlabeled buttons (Quay lại, Tìm kiếm, Yêu thích, Chia sẻ)
    String merchantHeaderLabel = getBeFoodMerchantHeaderButtonLabel(node);
    if (merchantHeaderLabel != null) {
      return merchantHeaderLabel;
    }
    if (isBeFoodDishDetailShareButton(node)) {
      return "Chia sẻ";
    }

    if (description == null || description.length() == 0) {
      return description;
    }

    String raw = description.toString();
    String cleaned = cleanBeDescription(raw, node);
    return cleaned;
  }

  public static @Nullable Integer getRoleOverride(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isBeNode(node)) {
      return null;
    }
    if (isGroupedCard(node)) {
      return Role.ROLE_NONE;
    }
    String id = node.getViewIdResourceName();
    if (ID_FL_TYPE.equals(id)) {
      return Role.ROLE_ACTION_BAR_TAB;
    }
    if (isBottomActionCoinToggle(node)) {
      return Role.ROLE_SWITCH;
    }
    if (ID_BTN_BACK.equals(id)
        || RAW_BTN_BACK.equals(id)
        || ID_BACK_CONTAINER.equals(id)
        || ID_BTN_LOCATION.equals(id)
        || ID_BTN_SWAP.equals(id)
        || RAW_BTN_SWAP.equals(id)
        || ID_BTN_ADD_STOP_POINT.equals(id)
        || ID_BOOK_FOR_OTHER.equals(id)
        || ID_IMV_RIDE_DETAILS.equals(id)
        || ID_LLT_PAYMENT.equals(id)
        || ID_LLT_PROMO.equals(id)
        || ID_LLT_NOTE.equals(id)
        || ID_LLT_SCHEDULE.equals(id)
        || ID_LLT_BE_NOW.equals(id)
        || ID_BTN_CONFIRM.equals(id)
        || isMiddleActionLocationButton(node)
        || isBeFoodDishDetailShareButton(node)
        || getBeFoodMerchantHeaderButtonLabel(node) != null) {
      return Role.ROLE_BUTTON;
    }
    return null;
  }

  public static boolean shouldAllowAutoOcr(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isBeNode(node)) {
      return false;
    }
    // Suppress auto-OCR on hidden/ad/grouped nodes; allow only if somehow focused on unlabeled image
    if (shouldHideNode(node) || isGroupedCard(node)) {
      return false;
    }
    return false;
  }

  // ===== 2. Node Hiding & Grouping =====

  public static boolean shouldHideNode(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isBeNode(node)) {
      return false;
    }
    String id = node.getViewIdResourceName();

    // Ads & empty home/delivery banners
    if (ID_BANNER_ADS_BG.equals(id)
        || ID_BANNER_FOOD_IMAGE.equals(id)
        || RAW_BANNER_ITEM.equals(id)
        || RAW_BANNER_GIAM_50K.equals(id)
        || ID_CV_FLOATING_BANNER.equals(id)
        || isDescendantOfId(node, ID_CV_FLOATING_BANNER)) {
      return true;
    }
    if (ID_SINGLE_IMG.equals(id)) {
      return true;
    }
    AccessibilityNodeInfoCompat firstChild = node.getChildCount() == 1 ? node.getChild(0) : null;
    if (firstChild != null && ID_SINGLE_IMG.equals(firstChild.getViewIdResourceName())) {
      return true;
    }

    // Map clutter & pin
    if (ID_MAP_CONTAINER.equals(id)
        || ID_MARKER_PIN.equals(id)
        || isDescendantOfId(node, ID_MAP_CONTAINER)
        || isDescendantOfId(node, ID_MARKER_PIN)) {
      return true;
    }

    // Giant wrapper container in Pickup POI screen
    if (ID_LLT_ADDRESS_INFO.equals(id)) {
      return true;
    }

    // Secondary buttons moved into Actions menu
    if (ID_IV_MORE.equals(id) && isDescendantOfId(node, ID_RCV_POI)) {
      return true;
    }
    if (ID_IMG_INFO.equals(id) && hasVehicleCardAncestor(node)) {
      return true;
    }

    // Empty full-screen overlay on Ride Booking screen
    if (ID_FLT_OVERLAY.equals(id)
        && node.getChildCount() == 0
        && TextUtils.isEmpty(node.getText())
        && TextUtils.isEmpty(node.getContentDescription())) {
      return true;
    }

    // Empty decorative ImageView before "Đặt trước" in Ride Booking bottom bar
    if (isEmptyRideScheduleIcon(node)) {
      return true;
    }

    // Redundant TextViews in coin toggle row (merged into the coin switch)
    if (isRedundantBottomActionCoinLabel(node)) {
      return true;
    }

    // Delivery promotion_item inner empty button
    if (isEmptyChildOfDeliveryPromo(node)) {
      return true;
    }

    // BeFood empty ad banners on Food Home
    if (isBeFoodEmptyBannerNode(node)) {
      return true;
    }

    // BeFood flash sale countdown colons ":"
    if (isStandaloneColonNode(node)) {
      return true;
    }

    // BeFood checkout address / dish detail stepper wrapper that only speaks a raw technical key
    if (isTechnicalKeyOnlyWrapper(node)) {
      return true;
    }

    // Unlabeled decorative/redundant image inside BeFood restaurant/dish/merchant header
    if (isBeFoodMerchantHeaderTitleWrapper(node)) {
      return true;
    }

    return false;
  }

  public static boolean isGroupedCard(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isBeNode(node)) {
      return false;
    }
    return isHomeRestaurantCard(node)
        || isPickupPoiRow(node)
        || isVehicleOptionCard(node)
        || isDeliveryPromotionItem(node)
        || isBeFoodTabWrapper(node)
        || isBeFoodRestaurantCard(node)
        || isBeFoodFlashSaleDishCard(node)
        || isCheckoutPaymentMethodButton(node)
        || isCouponDoubleWrapper(node);
  }

  // ===== 3. Universal Text & Description Sanitizer =====

  public static String cleanBeText(@Nullable String raw) {
    if (raw == null || raw.isEmpty()) {
      return "";
    }
    String s = raw.replace(":dd:", "₫");
    s = IMAGE_SPAN_PATTERN.matcher(s).replaceAll("");
    s = URL_PATTERN.matcher(s).replaceAll("");
    s = s.replace("👍", "");
    // Collapse multiple spaces
    s = s.replaceAll("[ \\t]+", " ").trim();
    if (RESOURCE_ID_PATTERN.matcher(s).matches()) {
      return "";
    }
    return s;
  }

  public static String cleanBeDescription(
      @Nullable String raw, @Nullable AccessibilityNodeInfoCompat node) {
    if (raw == null || raw.isEmpty()) {
      return "";
    }

    String normalized = raw.replace(":dd:", "₫");
    normalized = IMAGE_SPAN_PATTERN.matcher(normalized).replaceAll("");
    normalized = URL_PATTERN.matcher(normalized).replaceAll("");
    normalized = normalized.replace("👍", "");

    String[] rawLines = normalized.split("\\r?\\n");
    List<String> keptLines = new ArrayList<>();
    Set<String> seenLower = new LinkedHashSet<>();
    boolean hasSelectedMarker = false;
    String fallbackBtnLabel = null;
    boolean isDishDetailCard = false;
    boolean isCheckoutDishItem = false;
    boolean isSuggestItem = false;

    for (String line : rawLines) {
      String trimmed = line.replaceAll("[ \\t]+", " ").trim();
      if (trimmed.isEmpty() || "•".equals(trimmed) || "-".equals(trimmed)) {
        continue;
      }
      if (RESOURCE_ID_PATTERN.matcher(trimmed).matches()) {
        continue;
      }

      // Check inline patterns that carry real Vietnamese text after a technical prefix
      Matcher tabMatcher = TAB_FILTER_INLINE_PATTERN.matcher(trimmed);
      if (tabMatcher.matches()) {
        String extracted = tabMatcher.group(1).trim();
        addUniqueLine(keptLines, seenLower, extracted);
        continue;
      }

      Matcher catMatcher = HIGHLIGHT_CAT_PATTERN.matcher(trimmed);
      if (catMatcher.matches()) {
        addUniqueLine(keptLines, seenLower, catMatcher.group(1).trim());
        continue;
      }

      Matcher suggestMatcher = SUGGEST_NAME_PATTERN.matcher(trimmed);
      if (suggestMatcher.matches()) {
        isSuggestItem = true;
        addUniqueLine(keptLines, seenLower, suggestMatcher.group(1).trim());
        continue;
      }

      Matcher customNameMatcher = CUSTOMIZE_NAME_PATTERN.matcher(trimmed);
      if (customNameMatcher.matches()) {
        addUniqueLine(keptLines, seenLower, customNameMatcher.group(1).trim());
        continue;
      }

      Matcher radioMatcher = RADIO_OPTION_PATTERN.matcher(trimmed);
      if (radioMatcher.matches()) {
        addUniqueLine(keptLines, seenLower, radioMatcher.group(1).trim());
        continue;
      }

      // Check pure technical keys
      if (isTechnicalKey(trimmed)) {
        if (trimmed.endsWith("_selected")) {
          hasSelectedMarker = true;
        }
        if (trimmed.startsWith("lbl_dish_detail_name_")) {
          isDishDetailCard = true;
        } else if (trimmed.startsWith("view_checkout_dish_order_item_")) {
          isCheckoutDishItem = true;
        } else if (trimmed.startsWith("lbl_suggest_item_")) {
          isSuggestItem = true;
        }
        if (fallbackBtnLabel == null) {
          fallbackBtnLabel = translateTechnicalKey(trimmed, node);
        }
        continue;
      }

      // Special formatting for known BeFood composite strings
      if (isDishDetailCard || isCheckoutDishItem) {
        // Keep for post-processing below
        keptLines.add(trimmed);
      } else {
        addUniqueLine(keptLines, seenLower, trimmed);
      }
    }

    if (keptLines.isEmpty()) {
      return fallbackBtnLabel != null ? fallbackBtnLabel : "";
    }

    if (isDishDetailCard) {
      return formatDishDetailLines(keptLines);
    }
    if (isCheckoutDishItem) {
      return formatCheckoutDishLines(keptLines);
    }
    if (isSuggestItem && keptLines.size() == 1) {
      return keptLines.get(0);
    }

    // Specific formatting for address, search, cart, promo, checkout total
    String joined = TextUtils.join(", ", keptLines);
    if (raw.contains("view_homescreen_delivery_address")) {
      return "Địa chỉ giao hàng: " + joined;
    }
    if (raw.contains("tf_search_tab_home")) {
      return "Tìm kiếm: " + joined;
    }
    if (raw.contains("btn_resto_detail_view_cart") && NUMBER_ONLY_PATTERN.matcher(joined).matches()) {
      return "Giỏ hàng: " + joined + " món";
    }
    if (raw.contains("btn_resto_detail_confirm_order")) {
      return joined.replace(" • ", ", ");
    }
    if (raw.contains("btn_checkout_promotion") && keptLines.size() == 2
        && NUMBER_ONLY_PATTERN.matcher(keptLines.get(0)).matches()) {
      return keptLines.get(1) + ", có " + keptLines.get(0) + " ưu đãi";
    }

    if (hasSelectedMarker && !joined.toLowerCase(Locale.ROOT).contains("đã chọn")) {
      joined = joined + ", Đã chọn";
    }

    return joined;
  }

  private static void addUniqueLine(List<String> lines, Set<String> seenLower, String candidate) {
    String clean = candidate.replaceAll("[ \\t]+", " ").trim();
    if (clean.isEmpty()) {
      return;
    }
    String key = clean.toLowerCase(Locale.ROOT);
    if (seenLower.add(key)) {
      lines.add(clean);
    }
  }

  private static boolean isTechnicalKey(String s) {
    if (s.contains(" ")) {
      // Allow cases like "view_checkout_dish_order_item_80422(884010(17410457), 884011(3959195))1false"
      if (s.startsWith("view_checkout_dish_order_item_")
          || s.startsWith("lbl_suggest_item_price_")
          || s.startsWith("lbl_customize_item_required_")) {
        return true;
      }
      return false;
    }
    return TECH_LINE_PREFIX_PATTERN.matcher(s).matches();
  }

  private static @Nullable String translateTechnicalKey(
      String key, @Nullable AccessibilityNodeInfoCompat node) {
    if ("lbl_flash_sale_title".equals(key)) {
      return "Flash Sale";
    }
    if ("lbl_suggest_item_title".equals(key)) {
      return "Món gợi ý thêm";
    }
    if (key.startsWith("btn_add_suggest_item_")) {
      if (node != null && node.getParent() != null) {
        CharSequence parentDesc = node.getParent().getContentDescription();
        if (parentDesc != null) {
          String dishName = cleanBeDescription(parentDesc.toString(), null);
          if (!dishName.isEmpty()) {
            return "Thêm món " + dishName;
          }
        }
      }
      return "Thêm món";
    }
    if ("btn_checkout_invoice".equals(key)) {
      return "Xuất hóa đơn";
    }
    if (key.startsWith("btn_")) {
      String lower = key.toLowerCase(Locale.ROOT);
      if (lower.contains("close")) {
        return "Đóng";
      }
      if (lower.contains("back")) {
        return "Quay lại";
      }
      if (lower.contains("search")) {
        return "Tìm kiếm";
      }
      if (lower.contains("share")) {
        return "Chia sẻ";
      }
      if (lower.contains("favorite") || lower.contains("favourite") || lower.contains("like")) {
        return "Yêu thích";
      }
      if (lower.contains("swap")) {
        return "Đảo chiều";
      }
      if (lower.contains("edit")) {
        return "Chỉnh sửa";
      }
      if (lower.contains("add")) {
        return "Thêm";
      }
    }
    return null;
  }

  private static String formatDishDetailLines(List<String> lines) {
    // Combine "3", "/880", "phần" -> "3/880 phần" and distinguish current price vs old price
    List<String> merged = mergeFractionParts(lines);
    List<String> prices = new ArrayList<>();
    for (String line : merged) {
      if (PRICE_PATTERN.matcher(line).matches()) {
        prices.add(line);
      }
    }
    List<String> out = new ArrayList<>();
    String name = null;
    List<String> info = new ArrayList<>();
    for (String line : merged) {
      if (PRICE_PATTERN.matcher(line).matches()) {
        continue;
      }
      if (name == null && !line.contains("/")) {
        name = line;
      } else {
        info.add(line);
      }
    }
    if (name != null) {
      out.add(name);
    }
    if (prices.size() >= 2) {
      // In BeFood dish detail, original price appears before discounted price
      out.add(prices.get(1));
      out.add("giá gốc " + prices.get(0));
    } else if (prices.size() == 1) {
      out.add(prices.get(0));
    }
    out.addAll(info);
    return TextUtils.join(", ", out);
  }

  private static String formatCheckoutDishLines(List<String> lines) {
    // Input lines e.g.: x1, Ruby Vải Hoa Hồng, Đường: Giảm Ngọt, Đá: ..., Sửa, 46.400đ, 58.000đ
    String qty = null;
    String name = null;
    List<String> options = new ArrayList<>();
    List<String> prices = new ArrayList<>();
    for (String line : lines) {
      if ("Sửa".equalsIgnoreCase(line)) {
        continue;
      }
      if (line.matches("^x\\d+$")) {
        qty = line.substring(1) + " phần";
      } else if (PRICE_PATTERN.matcher(line).matches()) {
        prices.add(line);
      } else if (name == null && !line.contains(":")) {
        name = line;
      } else {
        options.add(line);
      }
    }
    List<String> out = new ArrayList<>();
    if (qty != null && name != null) {
      out.add(qty + " " + name);
    } else if (name != null) {
      out.add(name);
    } else if (qty != null) {
      out.add(qty);
    }
    out.addAll(options);
    if (!prices.isEmpty()) {
      out.add(prices.get(0));
      if (prices.size() >= 2) {
        out.add("giá gốc " + prices.get(1));
      }
    }
    return TextUtils.join(", ", out);
  }

  private static List<String> mergeFractionParts(List<String> lines) {
    List<String> result = new ArrayList<>();
    for (int i = 0; i < lines.size(); i++) {
      String curr = lines.get(i);
      if (i + 2 < lines.size()
          && NUMBER_ONLY_PATTERN.matcher(curr).matches()
          && lines.get(i + 1).startsWith("/")
          && "phần".equalsIgnoreCase(lines.get(i + 2))) {
        result.add(curr + lines.get(i + 1) + " phần");
        i += 2;
      } else {
        result.add(curr);
      }
    }
    return result;
  }

  // ===== 4. Home Restaurant Card =====

  private static boolean isHomeRestaurantCard(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable() || node.getChildCount() == 0) {
      return false;
    }
    return !findFirstTextById(node, ID_TEXT_NAME_RESTAURANT).isEmpty();
  }

  private static String buildHomeRestaurantCardText(AccessibilityNodeInfoCompat node) {
    String name = cleanBeText(findFirstTextById(node, ID_TEXT_NAME_RESTAURANT));
    String distance = cleanBeText(findFirstTextById(node, ID_TEXT_DISTANCE_RESTAURANT));
    String rating = cleanBeText(findFirstTextById(node, ID_TEXT_RATING_RESTAURANT));
    String promo = "";
    AccessibilityNodeInfoCompat promoNode = findFirstNodeById(node, ID_PROMO_RESTAURANT_CONTAINER);
    if (promoNode != null) {
      promo = buildJoinedChildText(promoNode);
    }

    List<String> parts = new ArrayList<>();
    if (!name.isEmpty()) {
      parts.add(name);
    }
    if (!distance.isEmpty()) {
      parts.add(distance);
    }
    if (!rating.isEmpty()) {
      parts.add(RATING_ONLY_PATTERN.matcher(rating).matches() ? rating + " sao" : rating);
    }
    if (!promo.isEmpty()) {
      parts.add(promo);
    }
    return TextUtils.join(", ", parts);
  }

  // ===== 5. Pickup POI Row & Action =====

  private static boolean isPickupPoiRow(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable()) {
      return false;
    }
    AccessibilityNodeInfoCompat parent = node.getParent();
    return parent != null && ID_RCV_POI.equals(parent.getViewIdResourceName());
  }

  private static String buildPickupPoiRowText(AccessibilityNodeInfoCompat node) {
    String selectedName = cleanBeText(findFirstTextById(node, ID_TV_ADDR_NAME_SELECTED));
    String selectedAddr = cleanBeText(findFirstTextById(node, ID_TV_ADDR_SELECTED));
    if (!selectedName.isEmpty()) {
      List<String> parts = new ArrayList<>();
      parts.add(selectedName);
      if (!selectedAddr.isEmpty()) {
        parts.add(selectedAddr);
      }
      parts.add("Đã chọn");
      return TextUtils.join(", ", parts);
    }
    String unselectedName = cleanBeText(findFirstTextById(node, ID_TV_ADDR_NAME_UNSELECTED));
    if (!unselectedName.isEmpty()) {
      return unselectedName;
    }
    return buildJoinedChildText(node);
  }

  public static boolean isPickupPoiRowNode(@Nullable AccessibilityNodeInfoCompat node) {
    return isBeNode(node) && isPickupPoiRow(node);
  }

  public static @Nullable AccessibilityNodeInfoCompat findPickupPoiMoreButton(
      @Nullable AccessibilityNodeInfoCompat row) {
    if (row == null) {
      return null;
    }
    return findFirstNodeById(row, ID_IV_MORE);
  }

  // ===== 6. Ride Booking Vehicle Card & Action =====

  private static boolean isVehicleOptionCard(AccessibilityNodeInfoCompat node) {
    return ID_LL_ITEM_VEHICLE.equals(node.getViewIdResourceName()) && node.isVisibleToUser();
  }

  private static boolean hasVehicleCardAncestor(AccessibilityNodeInfoCompat node) {
    AccessibilityNodeInfoCompat p = node.getParent();
    int depth = 0;
    while (p != null && depth < 4) {
      if (ID_LL_ITEM_VEHICLE.equals(p.getViewIdResourceName())) {
        return true;
      }
      p = p.getParent();
      depth++;
    }
    return false;
  }

  private static String buildVehicleOptionCardText(AccessibilityNodeInfoCompat node) {
    String name = cleanBeText(findFirstTextById(node, ID_TV_VEHICLE_NAME));
    String seat = cleanBeText(findFirstTextById(node, ID_TV_SEAT));
    String subName = cleanBeText(findFirstTextById(node, ID_TV_VEHICLE_SUBNAME));
    String fare = cleanBeText(findFirstTextById(node, ID_TV_VEHICLE_FARE));
    String oldFare = cleanBeText(findFirstTextById(node, ID_TV_VEHICLE_OLD_FARE));

    boolean isSelected = isVehicleCardSelected(node);

    List<String> parts = new ArrayList<>();
    if (!name.isEmpty()) {
      parts.add(name);
    }
    if (!seat.isEmpty()) {
      String combined = (name + " " + subName).toLowerCase(Locale.ROOT);
      if (!SEAT_TEXT_PATTERN.matcher(combined).find()) {
        parts.add(seat + " chỗ");
      }
    }
    if (!subName.isEmpty()) {
      parts.add(subName);
    }
    if (!fare.isEmpty()) {
      parts.add(fare);
    }
    if (!oldFare.isEmpty()) {
      parts.add("giá gốc " + oldFare);
    }
    if (isSelected) {
      parts.add("Đã chọn");
    }
    return TextUtils.join(", ", parts);
  }

  private static boolean isVehicleCardSelected(AccessibilityNodeInfoCompat node) {
    CharSequence desc = node.getContentDescription();
    if (desc != null && desc.toString().startsWith("vehicleType_")) {
      return true;
    }
    if (!node.isClickable() && findFirstNodeById(node, ID_IMG_INFO) != null) {
      return true;
    }
    return node.isSelected();
  }

  public static boolean isVehicleCardWithInfo(@Nullable AccessibilityNodeInfoCompat node) {
    return isBeNode(node)
        && isVehicleOptionCard(node)
        && findFirstNodeById(node, ID_IMG_INFO) != null;
  }

  public static @Nullable AccessibilityNodeInfoCompat findVehicleInfoButton(
      @Nullable AccessibilityNodeInfoCompat card) {
    if (card == null) {
      return null;
    }
    return findFirstNodeById(card, ID_IMG_INFO);
  }

  private static boolean isMiddleActionLocationButton(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable() || node.getViewIdResourceName() != null) {
      return false;
    }
    if (!TextUtils.isEmpty(node.getText()) || !TextUtils.isEmpty(node.getContentDescription())) {
      return false;
    }
    AccessibilityNodeInfoCompat parent = node.getParent();
    int depth = 0;
    while (parent != null && depth < 4) {
      if (ID_CV_MIDDLE_ACTION.equals(parent.getViewIdResourceName())) {
        return true;
      }
      parent = parent.getParent();
      depth++;
    }
    return false;
  }

  private static boolean isEmptyRideScheduleIcon(AccessibilityNodeInfoCompat node) {
    CharSequence cls = node.getClassName();
    if (cls == null || !cls.toString().endsWith("ImageView")) {
      return false;
    }
    if (!TextUtils.isEmpty(node.getText()) || !TextUtils.isEmpty(node.getContentDescription())) {
      return false;
    }
    return isDescendantOfId(node, ID_CV_BOTTOM_ACTION);
  }

  private static boolean isRideServiceTabSelected(AccessibilityNodeInfoCompat node) {
    return node.isSelected() || (!node.isClickable() && node.isFocused()) || !node.isClickable();
  }

  private static boolean isBottomActionCoinToggle(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable()
        || node.getViewIdResourceName() != null
        || !TextUtils.isEmpty(node.getText())
        || !TextUtils.isEmpty(node.getContentDescription())
        || !isDescendantOfId(node, ID_CV_BOTTOM_ACTION)) {
      return false;
    }
    return hasCoinRowTextSibling(node.getParent());
  }

  private static boolean isRedundantBottomActionCoinLabel(AccessibilityNodeInfoCompat node) {
    if (node.isClickable()
        || node.getViewIdResourceName() != null
        || TextUtils.isEmpty(node.getText())
        || !isDescendantOfId(node, ID_CV_BOTTOM_ACTION)) {
      return false;
    }
    AccessibilityNodeInfoCompat parent = node.getParent();
    if (parent == null || !hasCoinRowTextSibling(parent)) {
      return false;
    }
    for (int i = 0; i < parent.getChildCount(); i++) {
      AccessibilityNodeInfoCompat sibling = parent.getChild(i);
      if (sibling != null
          && sibling.isClickable()
          && sibling.getViewIdResourceName() == null
          && TextUtils.isEmpty(sibling.getText())
          && TextUtils.isEmpty(sibling.getContentDescription())) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasCoinRowTextSibling(@Nullable AccessibilityNodeInfoCompat parent) {
    if (parent == null) {
      return false;
    }
    for (int i = 0; i < parent.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = parent.getChild(i);
      if (child != null && child.getText() != null) {
        String lower = child.getText().toString().toLowerCase(Locale.ROOT);
        if (lower.contains("xu")) {
          return true;
        }
      }
    }
    return false;
  }

  private static String buildCoinRowLabel(AccessibilityNodeInfoCompat parent) {
    List<String> parts = new ArrayList<>();
    for (int i = 0; i < parent.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = parent.getChild(i);
      if (child != null && child.getText() != null) {
        String clean = cleanBeText(child.getText().toString());
        if (!clean.isEmpty() && !parts.contains(clean)) {
          parts.add(clean);
        }
      }
    }
    return TextUtils.join(", ", parts);
  }

  // ===== 7. Delivery Promotion Item =====

  private static boolean isDeliveryPromotionItem(AccessibilityNodeInfoCompat node) {
    return RAW_PROMOTION_ITEM.equals(node.getViewIdResourceName()) && node.isClickable();
  }

  private static boolean isEmptyChildOfDeliveryPromo(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable()
        || !TextUtils.isEmpty(node.getText())
        || !TextUtils.isEmpty(node.getContentDescription())) {
      return false;
    }
    AccessibilityNodeInfoCompat p = node.getParent();
    return p != null && RAW_PROMOTION_ITEM.equals(p.getViewIdResourceName());
  }

  // ===== 8. BeFood Tabs, Restaurant Cards, Flash Sale Dish Cards, Payment & Coupons =====

  private static boolean isBeFoodTabWrapper(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable()) {
      return false;
    }
    CharSequence desc = node.getContentDescription();
    return desc != null && PROMO_TAB_PATTERN.matcher(desc.toString().trim()).matches();
  }

  private static String buildBeFoodTabText(AccessibilityNodeInfoCompat node) {
    String pos = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
    String label = findFirstCleanDescriptionInSubtree(node, 4);
    List<String> parts = new ArrayList<>();
    if (!label.isEmpty()) {
      parts.add(label);
    }
    if (!pos.isEmpty()) {
      parts.add(pos);
    }
    if (node.isSelected()) {
      parts.add("Đã chọn");
    }
    return TextUtils.join(", ", parts);
  }

  private static boolean isBeFoodRestaurantCard(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable() || node.getChildCount() != 1) {
      return false;
    }
    AccessibilityNodeInfoCompat child = node.getChild(0);
    if (child == null || !child.isClickable()) {
      return false;
    }
    return subtreeHasDescriptionPrefix(child, "lbl_resto_", 2);
  }

  private static String buildBeFoodRestaurantCardText(AccessibilityNodeInfoCompat node) {
    List<String> allLines = new ArrayList<>();
    collectCleanDescriptions(node, allLines, 0);

    String name = "";
    String category = "";
    String priceApprox = "";
    String rating = "";
    String eta = "";
    List<String> promos = new ArrayList<>();

    for (String line : allLines) {
      if (line.isEmpty()) {
        continue;
      }
      if (line.startsWith("≈") || line.startsWith("khoảng ")) {
        priceApprox = line.startsWith("≈") ? "khoảng " + line.substring(1).trim() : line;
      } else if (RATING_WITH_COUNT_PATTERN.matcher(line).matches()) {
        Matcher m = RATING_WITH_COUNT_PATTERN.matcher(line);
        if (m.matches()) {
          rating = m.group(1) + " sao (" + m.group(2) + " đánh giá)";
        }
      } else if (line.contains("km") && line.contains("phút")) {
        eta = line.replace(" • ", ", ");
      } else if (line.startsWith("Giảm ") || line.startsWith("Freeship") || line.startsWith("Ưu đãi")) {
        promos.add(line);
      } else if (name.isEmpty() && line.length() > 15) {
        name = line;
      } else if (category.isEmpty() && !line.equals(name)) {
        category = line;
      } else if (name.isEmpty()) {
        name = line;
      }
    }

    // Check raw description for lbl_resto_name_ specifically so short names aren't missed
    String exactName = findDescriptionAfterPrefix(node, "lbl_resto_name_", 3);
    if (!exactName.isEmpty()) {
      name = exactName;
    }

    List<String> out = new ArrayList<>();
    if (!name.isEmpty()) {
      out.add(name);
    }
    if (!category.isEmpty() && !category.equals(name)) {
      out.add(category);
    }
    if (!priceApprox.isEmpty()) {
      out.add(priceApprox);
    }
    if (!rating.isEmpty()) {
      out.add(rating);
    }
    if (!eta.isEmpty()) {
      out.add(eta);
    }
    out.addAll(promos);
    return TextUtils.join(", ", out);
  }

  private static boolean isBeFoodFlashSaleDishCard(AccessibilityNodeInfoCompat node) {
    CharSequence desc = node.getContentDescription();
    return desc != null && desc.toString().startsWith("view_flash_sale_item_");
  }

  private static String buildBeFoodFlashSaleDishText(AccessibilityNodeInfoCompat node) {
    CharSequence desc = node.getContentDescription();
    if (desc == null) {
      return "";
    }
    String clean = cleanBeDescription(desc.toString(), node);
    String[] parts = clean.split(",\\s*");
    List<String> out = new ArrayList<>();
    List<String> prices = new ArrayList<>();
    for (String p : parts) {
      if (PRICE_PATTERN.matcher(p).matches()) {
        prices.add(p);
      }
    }
    // Reorder: name, topping, current price, giá gốc old price, remaining info
    List<String> merged = mergeFractionParts(java.util.Arrays.asList(parts));
    for (String p : merged) {
      if (!PRICE_PATTERN.matcher(p).matches()) {
        out.add(p);
      }
    }
    if (!prices.isEmpty()) {
      int insertIdx = Math.min(2, out.size());
      if (prices.size() >= 2) {
        out.add(insertIdx, "giá gốc " + prices.get(1));
      }
      out.add(insertIdx, prices.get(0));
    }
    String qty = findFlashSaleCartQuantity(node);
    if (!qty.isEmpty()) {
      out.add("đang chọn " + qty);
    }
    return TextUtils.join(", ", out);
  }

  public static boolean isBeFoodFlashSaleDishNode(@Nullable AccessibilityNodeInfoCompat node) {
    return isBeNode(node) && isBeFoodFlashSaleDishCard(node);
  }

  public static String findFlashSaleCartQuantity(@Nullable AccessibilityNodeInfoCompat dishCard) {
    if (dishCard == null) {
      return "";
    }
    for (int i = 0; i < dishCard.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = dishCard.getChild(i);
      if (child != null && child.getContentDescription() != null) {
        String d = child.getContentDescription().toString().trim();
        if (NUMBER_ONLY_PATTERN.matcher(d).matches()) {
          return d;
        }
      }
    }
    return "";
  }

  /** Finds quick-add (+) or minus/plus buttons inside a BeFood flash-sale dish card. */
  public static @Nullable AccessibilityNodeInfoCompat findFlashSaleDishButton(
      @Nullable AccessibilityNodeInfoCompat dishCard, boolean increment) {
    if (dishCard == null) {
      return null;
    }
    List<AccessibilityNodeInfoCompat> clickableButtons = new ArrayList<>();
    for (int i = 0; i < dishCard.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = dishCard.getChild(i);
      if (child != null
          && child.isClickable()
          && child.getClassName() != null
          && child.getClassName().toString().endsWith("ImageView")) {
        clickableButtons.add(child);
      }
    }
    if (clickableButtons.isEmpty()) {
      return null;
    }
    // When item is in cart: [image/info, minus, (qty View), plus] -> last is plus, second-to-last is minus
    // When item is NOT in cart: [image/info, plus] -> last is plus
    if (increment) {
      return clickableButtons.get(clickableButtons.size() - 1);
    }
    return clickableButtons.size() >= 3 ? clickableButtons.get(clickableButtons.size() - 2) : null;
  }

  private static boolean isCheckoutPaymentMethodButton(AccessibilityNodeInfoCompat node) {
    CharSequence desc = node.getContentDescription();
    return desc != null && desc.toString().startsWith("btn_checkout_payment_method");
  }

  private static boolean isCouponDoubleWrapper(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable() || node.getChildCount() != 1) {
      return false;
    }
    AccessibilityNodeInfoCompat child = node.getChild(0);
    if (child == null || !child.isClickable()) {
      return false;
    }
    CharSequence parentDesc = node.getContentDescription();
    if (parentDesc != null && !parentDesc.toString().trim().isEmpty()) {
      return false;
    }
    CharSequence childDesc = child.getContentDescription();
    return childDesc != null && !cleanBeDescription(childDesc.toString(), child).isEmpty();
  }

  private static String buildCouponWrapperText(AccessibilityNodeInfoCompat node) {
    AccessibilityNodeInfoCompat child = node.getChild(0);
    if (child == null || child.getContentDescription() == null) {
      return "";
    }
    return cleanBeDescription(child.getContentDescription().toString(), child);
  }

  private static @Nullable String getBeFoodMerchantHeaderButtonLabel(
      AccessibilityNodeInfoCompat node) {
    if (!node.isClickable()
        || !TextUtils.isEmpty(node.getText())
        || !TextUtils.isEmpty(node.getContentDescription())) {
      return null;
    }
    AccessibilityNodeInfoCompat parent = node.getParent();
    if (parent == null
        || parent.getContentDescription() == null
        || !"lbl_screen_title".equals(parent.getContentDescription().toString().trim())) {
      return null;
    }
    int clickableIndex = 0;
    for (int i = 0; i < parent.getChildCount(); i++) {
      AccessibilityNodeInfoCompat sibling = parent.getChild(i);
      if (sibling == null) {
        continue;
      }
      if (sibling.equals(node)) {
        switch (clickableIndex) {
          case 0:
            return "Quay lại";
          case 1:
            return "Tìm kiếm";
          case 2:
            return "Yêu thích";
          case 3:
            return "Chia sẻ";
          default:
            return null;
        }
      }
      if (sibling.isClickable()) {
        clickableIndex++;
      }
    }
    return null;
  }

  private static boolean isBeFoodDishDetailShareButton(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable()
        || !TextUtils.isEmpty(node.getText())
        || !TextUtils.isEmpty(node.getContentDescription())) {
      return false;
    }
    AccessibilityNodeInfoCompat parent = node.getParent();
    if (parent == null) {
      return false;
    }
    for (int i = 0; i < parent.getChildCount(); i++) {
      AccessibilityNodeInfoCompat sibling = parent.getChild(i);
      if (sibling != null
          && sibling.getContentDescription() != null
          && "btn_dish_detail_close".equals(sibling.getContentDescription().toString().trim())) {
        return true;
      }
    }
    return false;
  }

  private static boolean isBeFoodMerchantHeaderTitleWrapper(AccessibilityNodeInfoCompat node) {
    CharSequence desc = node.getContentDescription();
    return desc != null && "lbl_screen_title".equals(desc.toString().trim());
  }

  private static boolean isBeFoodEmptyBannerNode(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable() || node.getChildCount() > 1) {
      return false;
    }
    if (!TextUtils.isEmpty(node.getText()) || !TextUtils.isEmpty(node.getContentDescription())) {
      return false;
    }
    if (node.getViewIdResourceName() != null) {
      return false;
    }
    if (node.getChildCount() == 1) {
      AccessibilityNodeInfoCompat child = node.getChild(0);
      return child != null
          && child.getClassName() != null
          && child.getClassName().toString().endsWith("ImageView")
          && TextUtils.isEmpty(child.getText())
          && TextUtils.isEmpty(child.getContentDescription());
    }
    return false;
  }

  private static boolean isStandaloneColonNode(AccessibilityNodeInfoCompat node) {
    CharSequence desc = node.getContentDescription();
    return desc != null && ":".equals(desc.toString().trim()) && node.getChildCount() == 0;
  }

  private static boolean isTechnicalKeyOnlyWrapper(AccessibilityNodeInfoCompat node) {
    if (node.getChildCount() == 0) {
      return false;
    }
    CharSequence cls = node.getClassName();
    if (cls != null && cls.toString().endsWith("EditText")) {
      return false;
    }
    if (!TextUtils.isEmpty(node.getText())) {
      return false;
    }
    CharSequence desc = node.getContentDescription();
    if (desc == null || desc.length() == 0) {
      return false;
    }
    String raw = desc.toString().trim();
    if (!isTechnicalKey(raw)) {
      return false;
    }
    // Only hide if it wasn't translated to a real label (e.g. btn_checkout_invoice)
    return translateTechnicalKey(raw, node) == null;
  }

  // ===== 9. Tree Helpers =====

  private static boolean isDescendantOfId(AccessibilityNodeInfoCompat node, String targetId) {
    AccessibilityNodeInfoCompat p = node.getParent();
    int depth = 0;
    while (p != null && depth < MAX_DEPTH) {
      if (targetId.equals(p.getViewIdResourceName())) {
        return true;
      }
      p = p.getParent();
      depth++;
    }
    return false;
  }

  private static @Nullable AccessibilityNodeInfoCompat findFirstNodeById(
      AccessibilityNodeInfoCompat root, String targetId) {
    return findFirstNodeById(root, targetId, 0);
  }

  private static @Nullable AccessibilityNodeInfoCompat findFirstNodeById(
      AccessibilityNodeInfoCompat node, String targetId, int depth) {
    if (node == null || depth > MAX_DEPTH) {
      return null;
    }
    if (targetId.equals(node.getViewIdResourceName())) {
      return node;
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat found = findFirstNodeById(node.getChild(i), targetId, depth + 1);
      if (found != null) {
        return found;
      }
    }
    return null;
  }

  private static String findFirstTextById(AccessibilityNodeInfoCompat root, String targetId) {
    AccessibilityNodeInfoCompat found = findFirstNodeById(root, targetId);
    if (found == null) {
      return "";
    }
    if (found.getText() != null) {
      return found.getText().toString().trim();
    }
    if (found.getContentDescription() != null) {
      return found.getContentDescription().toString().trim();
    }
    return "";
  }

  private static String buildJoinedChildText(AccessibilityNodeInfoCompat root) {
    List<String> parts = new ArrayList<>();
    collectVisibleTexts(root, parts, 0);
    return TextUtils.join(", ", parts);
  }

  private static void collectVisibleTexts(
      AccessibilityNodeInfoCompat node, List<String> out, int depth) {
    if (node == null
        || depth > MAX_DEPTH
        || (!node.isVisibleToUser() && !isForceVisibleBottomAction(node))) {
      return;
    }
    if (node.getText() != null) {
      String clean = cleanBeText(node.getText().toString());
      if (!clean.isEmpty() && !out.contains(clean)) {
        out.add(clean);
      }
    } else if (node.getContentDescription() != null && node.getChildCount() == 0) {
      String clean = cleanBeDescription(node.getContentDescription().toString(), node);
      if (!clean.isEmpty() && !out.contains(clean)) {
        out.add(clean);
      }
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      collectVisibleTexts(node.getChild(i), out, depth + 1);
    }
  }

  private static void collectCleanDescriptions(
      AccessibilityNodeInfoCompat node, List<String> out, int depth) {
    if (node == null
        || depth > MAX_DEPTH
        || (!node.isVisibleToUser() && !isForceVisibleBottomAction(node))) {
      return;
    }
    if (node.getContentDescription() != null) {
      String raw = node.getContentDescription().toString();
      if (!raw.contains("_image")) {
        String clean = cleanBeDescription(raw, node);
        if (!clean.isEmpty() && !out.contains(clean)) {
          out.add(clean);
        }
      }
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      collectCleanDescriptions(node.getChild(i), out, depth + 1);
    }
  }

  private static String findFirstCleanDescriptionInSubtree(
      AccessibilityNodeInfoCompat node, int maxDepth) {
    return findFirstCleanDescriptionInSubtree(node, 1, maxDepth);
  }

  private static String findFirstCleanDescriptionInSubtree(
      AccessibilityNodeInfoCompat node, int depth, int maxDepth) {
    if (node == null || depth > maxDepth) {
      return "";
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = node.getChild(i);
      if (child == null) {
        continue;
      }
      if (child.getContentDescription() != null) {
        String clean = cleanBeDescription(child.getContentDescription().toString(), child);
        if (!clean.isEmpty()) {
          return clean;
        }
      }
      String nested = findFirstCleanDescriptionInSubtree(child, depth + 1, maxDepth);
      if (!nested.isEmpty()) {
        return nested;
      }
    }
    return "";
  }

  private static boolean subtreeHasDescriptionPrefix(
      AccessibilityNodeInfoCompat node, String prefix, int maxDepth) {
    if (node == null || maxDepth < 0) {
      return false;
    }
    CharSequence desc = node.getContentDescription();
    if (desc != null && desc.toString().contains(prefix)) {
      return true;
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      if (subtreeHasDescriptionPrefix(node.getChild(i), prefix, maxDepth - 1)) {
        return true;
      }
    }
    return false;
  }

  private static String findDescriptionAfterPrefix(
      AccessibilityNodeInfoCompat node, String prefix, int maxDepth) {
    if (node == null || maxDepth < 0) {
      return "";
    }
    CharSequence desc = node.getContentDescription();
    if (desc != null && desc.toString().contains(prefix)) {
      String[] lines = desc.toString().split("\\r?\\n");
      for (int i = 0; i < lines.length - 1; i++) {
        if (lines[i].startsWith(prefix)) {
          return cleanBeText(lines[i + 1]);
        }
      }
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      String found = findDescriptionAfterPrefix(node.getChild(i), prefix, maxDepth - 1);
      if (!found.isEmpty()) {
        return found;
      }
    }
    return "";
  }
}
