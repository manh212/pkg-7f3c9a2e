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
import androidx.annotation.Nullable;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.Role.RoleName;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Accessibility helper for Grab ({@code com.grabtaxi.passenger}).
 *
 * <p>Covers Home, GrabFood (merchant menu, dish detail, basket/checkout, promos), and Grab
 * Transport (ride home, pickup confirmation, ride booking confirmation):
 *
 * <ul>
 *   <li>Strips internal/technical labels ({@code CODE_*}, {@code DuxtonIconButton}, {@code
 *       CategoryIcon}, {@code checkbox_tick}, {@code FEED_ADS_EXTERNAL}, {@code [icon]}, {@code
 *       \uFFFD}) and localizes English strings to Vietnamese.
 *   <li>Normalizes star ratings ({@code i 4.9} → {@code 4.9 sao}, {@code i 4.7 (3)} → {@code 4.7
 *       sao, 3 đánh giá}) and appends {@code đ} to bare VND prices.
 *   <li>Reads dish names and metadata across Grab's offscreen {@code dlv1} Compose wrappers so dish
 *       cards speak both name and price in a single focus stop.
 *   <li>Groups composite cards, buttons, bottom tabs, vehicle options, and address rows into single
 *       focus stops, and hides background subtrees behind the open dish-detail modal.
 * </ul>
 */
public final class GrabAccessibilityHelper {

  public static final String GRAB_PACKAGE = "com.grabtaxi.passenger";
  private static final String ID_PREFIX = GRAB_PACKAGE + ":id/";

  // Home & Bottom bar
  private static final String ID_US_ENTRYPOINT_ROOT = ID_PREFIX + "us_entrypoint_root";
  private static final String ID_SEARCH_ENTRY_DUXTON_BG =
      ID_PREFIX + "search_entry_duxton_background";
  private static final String ID_SEARCH_ENTRY_CONTENT = ID_PREFIX + "search_entry_content";
  private static final String ID_SEARCH_BAR_CLICKABLE_AREA =
      ID_PREFIX + "search_bar_clickable_area";
  private static final String ID_ACCOUNT_ENTRY_POINT =
      ID_PREFIX + "account_entry_point_container";
  private static final String ID_HOMECOMING_COMPOSE_VIEW = ID_PREFIX + "homecoming_compose_view";
  private static final String ID_SHORTCUT_RECYCLER_VIEW = ID_PREFIX + "shortcut_recycler_view";
  private static final String ID_ROOT_PAYMENT_STATUS = ID_PREFIX + "root_payment_status";
  private static final String ID_NEWFACE_SHORTCUT_CARDVIEW =
      ID_PREFIX + "newface_shortcut_cardview";
  private static final String ID_DUXTON_SHORTCUT = ID_PREFIX + "duxton_shortcut";
  private static final String ID_CAROUSEL_AD_VIEWPAGER = ID_PREFIX + "carousel_ad_viewpager";
  private static final String ID_AD_COMPOSE_VIEW = ID_PREFIX + "ad_compose_view";
  private static final String ID_ITEM_SECTION_HEADER_FEED = ID_PREFIX + "item_section_header_feed";
  private static final String ID_DUXTON_CARD = ID_PREFIX + "duxton_card";
  private static final String ID_BAR_ITEM_DISCOVER = ID_PREFIX + "bar_item_discover";
  private static final String ID_BAR_ITEM_PAYMENT = ID_PREFIX + "bar_item_payment";
  private static final String ID_BAR_ITEM_HISTORY = ID_PREFIX + "bar_item_history";
  private static final String ID_BAR_ITEM_INBOX = ID_PREFIX + "bar_item_inbox";
  private static final String ID_IC_BOTTOM = ID_PREFIX + "ic_bottom";
  private static final String ID_IC_HIGHLIGHT = ID_PREFIX + "ic_highlight";

  // GrabFood Merchant Menu & Dish Detail
  private static final String ID_GF_MENU_ROOT = ID_PREFIX + "gf_menu_root";
  private static final String ID_EDIT_MENU_ROOT = ID_PREFIX + "edit_menu_root";
  private static final String ID_MODIFIER_APPBAR = ID_PREFIX + "modifier_appbar";
  private static final String ID_GDS_APPBAR_NAV_BTN = ID_PREFIX + "gds_appbar_navigation_button";
  private static final String ID_GDS_APPBAR_ACTION_BTN_ONE =
      ID_PREFIX + "gds_appbar_action_button_one";
  private static final String ID_GDS_APPBAR_CUSTOM_ACTIONS = ID_PREFIX + "gds_appbar_custom_actions";
  private static final String ID_GDS_APPBAR_CUSTOM_TITLE = ID_PREFIX + "gds_appbar_custom_title";
  private static final String ID_GDS_APPBAR_HEADING_REGULAR =
      ID_PREFIX + "gds_appbar_heading_regular";
  private static final String ID_GDS_APPBAR_TITLE_SUB =
      ID_PREFIX + "gds_appbar_title_with_subheading";
  private static final String ID_GDS_APPBAR_LABEL_ACTION = ID_PREFIX + "gds_appbar_label_action";
  private static final String ID_GDS_SECTION_HEADER_ICON_BTN =
      ID_PREFIX + "gds_section_header_icon_button";
  private static final String ID_GDS_SECTION_HEADER_LINK_ACTION =
      ID_PREFIX + "gds_section_header_link_action";
  private static final String ID_GDS_BUTTON_ROOT = ID_PREFIX + "gds_button_root_layout";
  private static final String ID_GF_MENU_TOPFOLD_MEX_INFO =
      ID_PREFIX + "gf_menu_topfold_mex_info_card";
  private static final String ID_GF_MENU_TOPFOLD_ACTION_TOOLS =
      ID_PREFIX + "gf_menu_topfold_action_tools";
  private static final String ID_GF_MENU_TOPFOLD_PROMOS = ID_PREFIX + "gf_menu_topfold_promos";
  private static final String ID_GF_MENUS = ID_PREFIX + "gf_menus";
  private static final String ID_HORIZONTAL_RECYCLER_VIEW = ID_PREFIX + "horizontal_recycler_view";
  private static final String ID_GF_BASKET_BTN_DOCK = ID_PREFIX + "gf_basket_btn_dock";
  private static final String ID_GRAB_MORE_FLOATING_BTN = ID_PREFIX + "grabMoreFloatingButton";
  private static final String ID_REVIEW_TITLE_CONTAINER = ID_PREFIX + "review_title_container";
  private static final String ID_REVIEW_CAROUSEL = ID_PREFIX + "review_carousel_compose_view";
  private static final String ID_SHORTCUT_COMPOSE_CONTAINER =
      ID_PREFIX + "shortcutComposeContainer";
  private static final String ID_MENU_EDIT_GALLERY = ID_PREFIX + "menu_edit_duxton_looping_gallery";
  private static final String ID_DUXTON_DISH_HEADER = ID_PREFIX + "duxton_dish_header";
  private static final String ID_MENU_EDIT_COMMENT_HEADER =
      ID_PREFIX + "menu_edit_comment_section_header";
  private static final String ID_MENU_EDIT_STEPPER = ID_PREFIX + "menu_edit_duxton_quantity_stepper";
  private static final String ID_MENU_EDIT_BASKET_BTN = ID_PREFIX + "menu_edit_dxuton_basket_button";

  // GrabFood Basket & Promos
  private static final String ID_BASKET_ROOT = ID_PREFIX + "basketRoot";
  private static final String ID_LAYOUT_ITEM_DUXTON = ID_PREFIX + "layout_item_duxton";
  private static final String ID_RV_RECOMMEND_ITEMS = ID_PREFIX + "rv_recommend_items";
  private static final String ID_FOOD_PRICING_RECYCLER = ID_PREFIX + "food_pricing_recycler";
  private static final String ID_SERVICE_SELECTOR_TABS = ID_PREFIX + "service_selector_tab_layout";
  private static final String ID_GF_BASKET_ADDRESS = ID_PREFIX + "gf_basket_address";
  private static final String ID_GF_DELV_BASKET_PAYMENT = ID_PREFIX + "gf_delv_basket_payment";
  private static final String ID_PROMOS_COMPOSE_VIEW = ID_PREFIX + "promos_compose_view";
  private static final String ID_DELV_BASKET_BOTTOM = ID_PREFIX + "delvBasketBottomLayoutContainer";
  private static final String ID_PROMO_CODE_EDITTEXT = ID_PREFIX + "promo_code_edittext";

  // Transport (Home, Pickup Confirmation, Ride Confirmation)
  private static final String ID_TRANSPORT_BOOKSMART_HOME =
      ID_PREFIX + "transport_booksmart_home_container";
  private static final String ID_NODE_MESSAGES_CONTAINER = ID_PREFIX + "node_messages_container";
  private static final String ID_MAP_BASE_BACK_BTN = ID_PREFIX + "map_base_discovery_back_btn";
  private static final String ID_MAP_BASE_POI_ICON = ID_PREFIX + "map_base_discovery_poi_icon";
  private static final String ID_MAP_BASE_POI_SEARCH =
      ID_PREFIX + "map_base_discovery_poi_search_redesign";
  private static final String ID_MAP_BASE_POI_CAMERA =
      ID_PREFIX + "map_base_discovery_poi_search_camera";
  private static final String ID_MAP_BASE_BOTTOM_BTN_CONTAINER =
      ID_PREFIX + "map_base_discovery_duxton_bottom_button_container";
  private static final String ID_MAP_BASE_MAP_LAYERS = ID_PREFIX + "map_base_discovery_map_layers";
  private static final String ID_MAP_BASE_DRAGGABLE_CARD =
      ID_PREFIX + "map_base_discovery_bottom_draggable_card_container";
  private static final String ID_MAP_BASE_DEFAULT_LIST =
      ID_PREFIX + "map_base_discovery_bottom_default_list_container";
  private static final String ID_BOTTOM_CARD_NOTE =
      ID_PREFIX + "bottom_control_card_note_to_driver_container";
  private static final String ID_BOTTOM_CARD_CLICK_BTN =
      ID_PREFIX + "bottom_control_card_click_button";
  private static final String ID_ATTRIBUTION_VIEW = ID_PREFIX + "attributionView";
  private static final String ID_BACK_BUTTON_CARD = ID_PREFIX + "back_button_card";
  private static final String ID_GROUP_RIDE_BUTTON_CARD = ID_PREFIX + "group_ride_button_card";
  private static final String ID_SHIMMER_LAYOUT = ID_PREFIX + "shimmer_layout";
  private static final String ID_RIDER_USERNAME = ID_PREFIX + "rider_username";
  private static final String ID_NODE_CONFIRMATION = ID_PREFIX + "node_confirmation";
  private static final String ID_REDBULL_CONFIRMATION_COMPOSE =
      ID_PREFIX + "node_redbull_confirmation_compose_view";
  private static final String ID_PROMINENCE_BANNER_CONTAINER =
      ID_PREFIX + "prominenceBannerContainer";
  private static final String ID_BOOKING_OPTION_CONTAINER = ID_PREFIX + "bookingOptionContainer";
  private static final String ID_BOOK_BUTTON_CONTAINER = ID_PREFIX + "bookButtonContainer";
  private static final String ID_NODE_PAYMENT_TAG_COMPOSE =
      ID_PREFIX + "node_payment_tag_compose_view";
  private static final String ID_NBF_VIEW_PROMO = ID_PREFIX + "nbf_view_promo";
  private static final String ID_OPTION_CONTAINER = ID_PREFIX + "optionContainer";
  private static final String ID_TRANSPORT_GRAB_NOW_BTN =
      ID_PREFIX + "transportGrabNowVariantBButton";
  private static final String ID_TRANSPORT_BOOK_BTN_CONTAINER =
      ID_PREFIX + "transportBookButtonContainer";
  private static final String ID_TRANSPORT_BOOK_BTN = ID_PREFIX + "transportBookButton";
  private static final String ID_TRANSPORT_BOOK_BTN_LABEL = ID_PREFIX + "transportBookButtonLabel";
  private static final String ID_PIN_INFO_TITLE_CONTAINER =
      ID_PREFIX + "pin_info_redesign_title_container";
  private static final String ID_PIN_INFO_MARKER = ID_PREFIX + "pin_info_redesign_pin_marker";
  private static final String ID_PIN_INFO_ARROW = ID_PREFIX + "pin_info_redesign_iv_arrow";
  private static final String ID_PIN_INFO_EXTRA = ID_PREFIX + "pin_info_redesign_iv_extra";
  private static final String ID_VG_MAP_ROUTE = ID_PREFIX + "vg_map_route";

  private static final Set<String> BOTTOM_TAB_IDS =
      new HashSet<>(
          Arrays.asList(
              ID_BAR_ITEM_DISCOVER,
              ID_BAR_ITEM_PAYMENT,
              ID_BAR_ITEM_HISTORY,
              ID_BAR_ITEM_INBOX));

  private static final Set<String> ALWAYS_HIDDEN_IDS =
      new HashSet<>(
          Arrays.asList(
              ID_IC_BOTTOM,
              ID_IC_HIGHLIGHT,
              ID_SEARCH_BAR_CLICKABLE_AREA,
              ID_GF_MENU_ROOT,
              ID_EDIT_MENU_ROOT,
              ID_BASKET_ROOT,
              ID_NODE_CONFIRMATION,
              ID_PROMINENCE_BANNER_CONTAINER,
              ID_BOOKING_OPTION_CONTAINER,
              ID_BOOK_BUTTON_CONTAINER,
              ID_MAP_BASE_DRAGGABLE_CARD,
              ID_ATTRIBUTION_VIEW,
              ID_PIN_INFO_MARKER,
              ID_PIN_INFO_ARROW,
              ID_VG_MAP_ROUTE,
              ID_TRANSPORT_BOOK_BTN_LABEL,
              ID_PREFIX + "shortcut_divider_blueprint",
              ID_PREFIX + "feed_divider_blueprint",
              ID_PREFIX + "section_separator_view",
              ID_PREFIX + "exo_ad_overlay",
              ID_PREFIX + "exo_overlay",
              ID_PREFIX + "exo_subtitles",
              ID_PREFIX + "gf_topfold_mex_background",
              ID_PREFIX + "gf_topfold_mex_background_cover",
              ID_PREFIX + "foodStatusBarShadow",
              ID_PREFIX + "menuEditStatusBarShadow",
              ID_PREFIX + "gds_appbar_inner_left_margin",
              ID_PREFIX + "gds_appbar_inner_right_margin",
              ID_PREFIX + "menu_dialog_view",
              ID_PREFIX + "delivery_guide_popup_overlay",
              ID_PREFIX + "basketAnimationLayer",
              ID_PREFIX + "service_selector_top_padding",
              ID_PREFIX + "payment_list_section_header_top_padding",
              ID_PREFIX + "promos_top_padding",
              ID_PREFIX + "gf_address_dining_option_divider",
              ID_PREFIX + "basket_screen_terms_and_conditions_divider",
              ID_PREFIX + "gf_payment_details_static_tooltip_anchor",
              ID_PREFIX + "duxton_menu_edit_instructions_top_divider",
              ID_PREFIX + "gf_menu_space_holder",
              ID_PREFIX + "upSelling_place_holder",
              ID_PREFIX + "optionDivider",
              ID_PREFIX + "nbf_reward_status_icon",
              ID_PREFIX + "group_ride_icon",
              ID_PREFIX + "iv_chevron_down",
              ID_PREFIX + "gds_icon_label_image",
              ID_PREFIX + "bottom_control_card_note_to_driver_edit_img",
              ID_PREFIX + "bottom_wheel_item_back_to_top_up_arrow"));

  private static final Pattern CODE_TOKEN_PATTERN = Pattern.compile("CODE_[A-Z0-9_]+");
  private static final Pattern RATING_WITH_COUNT_PATTERN =
      Pattern.compile("(?<=^|\\s|·)i\\s+(\\d+(?:[.,]\\d+)?)\\s*\\((\\d+)\\)");
  private static final Pattern RATING_ONLY_PATTERN =
      Pattern.compile("(?<=^|\\s|·)i\\s+(\\d+(?:[.,]\\d+)?)\\b");
  private static final Pattern BARE_PRICE_PATTERN = Pattern.compile("^\\d{1,3}(?:\\.\\d{3})+$");
  private static final Pattern RATING_NUMBER_PATTERN = Pattern.compile("^\\d[.,]\\d$");
  private static final Pattern REVIEW_COUNT_PATTERN = Pattern.compile("^\\((\\d+)\\)$");
  private static final Pattern NA_ADDRESS_PATTERN = Pattern.compile(",\\s*n/a\\b", Pattern.CASE_INSENSITIVE);
  private static final Pattern DROP_OFF_PREFIX = Pattern.compile("(?i)^DropOff-?:\\s*");
  private static final Pattern PICK_UP_PREFIX = Pattern.compile("(?i)^PickUp-?:\\s*");
  private static final Pattern REPLACEMENT_CHAR_PATTERN = Pattern.compile("[\\uFFFD\\uFFFC]");
  private static final Pattern ICON_TAG_PATTERN = Pattern.compile("\\[icon\\]", Pattern.CASE_INSENSITIVE);
  private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s{2,}");

  private GrabAccessibilityHelper() {}

  public static boolean isGrabPackage(@Nullable CharSequence packageName) {
    if (!AppEnhancementPlugins.isLegacyFallbackEnabled(AppEnhancementPlugins.GRAB)) return false;
    return packageName != null && GRAB_PACKAGE.contentEquals(packageName);
  }

  public static boolean isGrabNode(@Nullable AccessibilityNodeInfoCompat node) {
    return node != null && isGrabPackage(node.getPackageName());
  }

  /** Cleans visible text for Grab nodes (ratings, technical tokens, addresses, replacement chars). */
  @Nullable
  public static CharSequence filterText(
      @Nullable AccessibilityNodeInfoCompat node, @Nullable CharSequence rawText) {
    if (rawText == null || !isGrabNode(node)) {
      return rawText;
    }
    return cleanGrabText(rawText.toString());
  }

  /**
   * Cleans content descriptions and synthesizes complete Vietnamese labels for grouped cards,
   * unlabeled buttons, and Compose cards with offscreen {@code dlv1} children.
   */
  @Nullable
  public static CharSequence filterContentDescription(
      @Nullable AccessibilityNodeInfoCompat node, @Nullable CharSequence rawDescription) {
    if (!isGrabNode(node)) {
      return rawDescription;
    }

    // 1. Explicit ID-based labels for unlabeled buttons & composite containers.
    String id = node.getViewIdResourceName();
    if (id != null) {
      if (ID_GDS_APPBAR_NAV_BTN.equals(id)) {
        return hasAncestorWithId(node, ID_MODIFIER_APPBAR, 4) ? "Đóng" : "Quay lại";
      }
      if (ID_GDS_APPBAR_ACTION_BTN_ONE.equals(id)) {
        return "Chia sẻ";
      }
      if (ID_MAP_BASE_BACK_BTN.equals(id) || ID_BACK_BUTTON_CARD.equals(id)) {
        return "Quay lại";
      }
      if (ID_MAP_BASE_POI_ICON.equals(id)) {
        return "Chọn trên bản đồ";
      }
      if (ID_MAP_BASE_POI_CAMERA.equals(id)) {
        return "Chụp ảnh điểm đón";
      }
      if (ID_OPTION_CONTAINER.equals(id)) {
        return "Tùy chọn khác";
      }
      if (ID_GDS_SECTION_HEADER_ICON_BTN.equals(id)) {
        return "Xem tất cả";
      }
      if (ID_CAROUSEL_AD_VIEWPAGER.equals(id)) {
        return "";
      }
      if (ID_SEARCH_ENTRY_CONTENT.equals(id)) {
        return "Tìm trên ứng dụng Grab";
      }
      if (ID_ROOT_PAYMENT_STATUS.equals(id)) {
        return "Thanh toán, Thêm thẻ";
      }
      if (ID_TRANSPORT_BOOK_BTN.equals(id)) {
        String siblingLabel = findSiblingTextById(node, ID_TRANSPORT_BOOK_BTN_LABEL);
        return !TextUtils.isEmpty(siblingLabel) ? siblingLabel : "Đặt xe";
      }
      if (ID_GF_MENU_TOPFOLD_MEX_INFO.equals(id)) {
        return buildMerchantInfoLabel(node);
      }
      if (ID_DUXTON_DISH_HEADER.equals(id)) {
        return buildDishHeaderLabel(node);
      }
      if (ID_MENU_EDIT_COMMENT_HEADER.equals(id)) {
        return joinCleanTexts(collectAllTexts(node, 16));
      }
      if (ID_MENU_EDIT_STEPPER.equals(id)) {
        String qty = findFirstDigitText(node);
        return qty != null ? "Số lượng: " + qty : "Số lượng";
      }
      if (ID_MENU_EDIT_BASKET_BTN.equals(id)) {
        return buildAddToBasketLabel(node);
      }
      if (ID_GF_BASKET_BTN_DOCK.equals(id)) {
        return buildBasketDockLabel(node);
      }
      if (ID_GDS_APPBAR_CUSTOM_TITLE.equals(id)) {
        return joinCleanTexts(collectAllTexts(node, 16));
      }
      if (ID_LAYOUT_ITEM_DUXTON.equals(id)) {
        return buildBasketDishLabel(node);
      }
      if (ID_ITEM_SECTION_HEADER_FEED.equals(id) || ID_REVIEW_TITLE_CONTAINER.equals(id)) {
        String heading = joinCleanTexts(collectAllTexts(node, 16));
        if (!TextUtils.isEmpty(heading)) {
          return heading + ", xem tất cả";
        }
      }
      if (ID_PIN_INFO_TITLE_CONTAINER.equals(id)) {
        return buildMapPinLabel(node);
      }
      if (ID_GROUP_RIDE_BUTTON_CARD.equals(id)) {
        return "Đặt xe nhóm";
      }
      if (ID_NBF_VIEW_PROMO.equals(id)) {
        return joinCleanTexts(collectAllTexts(node, 8));
      }
    }

    // 2. Contextual structural labels (Compose cards & unlabeled icon buttons).
    if (isMapMyLocationButton(node)) {
      return "Vị trí của tôi";
    }
    if (isMerchantFavoriteButton(node)) {
      return "Thêm vào quán yêu thích";
    }
    if (isTransportBackButton(node)) {
      return "Quay lại";
    }
    if (isDishGalleryNode(node)) {
      return "Ảnh món ăn";
    }
    if (isRiderSelectorNode(node)) {
      String rider = findDescendantTextById(node, ID_RIDER_USERNAME);
      return !TextUtils.isEmpty(rider) ? "Người đi: " + rider : "Người đi";
    }
    if (isPaymentTagButton(node)) {
      String payment = joinCleanTexts(collectAllTexts(node, 8));
      return !TextUtils.isEmpty(payment) ? "Thanh toán: " + payment : "Thanh toán";
    }
    if (isGrabRewardsShortcutCard(node)) {
      return buildRewardsShortcutLabel(node);
    }
    if (isHomeServiceTile(node)) {
      return buildHomeServiceTileLabel(node);
    }
    if (isHomeRestaurantCard(node)) {
      return joinCleanTexts(collectAllTexts(node, 24));
    }
    if (isDishCardNode(node)) {
      return buildDishCardLabel(node);
    }
    if (isVehicleOptionRow(node)) {
      return buildVehicleOptionLabel(node);
    }
    if (isTransportPickupRow(node)) {
      return buildPickupRowLabel(node);
    }
    if (isPromoCheckboxCard(node) || isCutleryRow(node) || isBasketPaymentRow(node)) {
      return joinCleanTexts(collectAllTexts(node, 24));
    }
    if (isDeliveryOptionRow(node)) {
      return buildDeliveryOptionLabel(node);
    }
    if (isPricingRow(node)) {
      return buildPricingRowLabel(node);
    }
    if (isBasketTotalGroup(node)) {
      return buildBasketTotalLabel(node);
    }
    if (isTransportSeeAllTile(node)) {
      return "Xem tất cả";
    }
    String grabXuLabel = resolveGrabXuBannerLabel(node);
    if (grabXuLabel != null) {
      return grabXuLabel;
    }
    String stepperChildLabel = resolveStepperChildLabel(node);
    if (stepperChildLabel != null) {
      return stepperChildLabel;
    }
    if (isReviewCard(node)) {
      return joinCleanTexts(collectAllTexts(node, 24));
    }
    if (isAdSlideCard(node)) {
      return joinCleanTexts(collectAllTexts(node, 32));
    }
    if (isGroupedGenericComposeCard(node)) {
      String joined = joinCleanTexts(collectAllTexts(node, 24));
      if (!TextUtils.isEmpty(joined)) {
        return joined;
      }
    }

    // 3. Default cleaning of raw contentDescription.
    if (rawDescription != null) {
      return cleanGrabDescription(rawDescription.toString());
    }
    return null;
  }

  /** Normalizes button and tab roles across Grab screens. */
  @Nullable
  @RoleName
  public static Integer getRoleOverride(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isGrabNode(node)) {
      return null;
    }
    String id = node.getViewIdResourceName();
    if (id != null) {
      if (BOTTOM_TAB_IDS.contains(id)) {
        return Role.ROLE_TAB_BAR;
      }
      if (ID_SEARCH_ENTRY_CONTENT.equals(id)
          || ID_ROOT_PAYMENT_STATUS.equals(id)
          || ID_GDS_APPBAR_NAV_BTN.equals(id)
          || ID_GDS_APPBAR_ACTION_BTN_ONE.equals(id)
          || ID_GDS_APPBAR_LABEL_ACTION.equals(id)
          || ID_GDS_SECTION_HEADER_ICON_BTN.equals(id)
          || ID_GDS_SECTION_HEADER_LINK_ACTION.equals(id)
          || ID_ITEM_SECTION_HEADER_FEED.equals(id)
          || ID_REVIEW_TITLE_CONTAINER.equals(id)
          || ID_GF_MENU_TOPFOLD_MEX_INFO.equals(id)
          || ID_GF_BASKET_BTN_DOCK.equals(id)
          || ID_GRAB_MORE_FLOATING_BTN.equals(id)
          || ID_MENU_EDIT_BASKET_BTN.equals(id)
          || ID_LAYOUT_ITEM_DUXTON.equals(id)
          || ID_MAP_BASE_BACK_BTN.equals(id)
          || ID_MAP_BASE_POI_ICON.equals(id)
          || ID_MAP_BASE_POI_SEARCH.equals(id)
          || ID_MAP_BASE_POI_CAMERA.equals(id)
          || ID_BOTTOM_CARD_NOTE.equals(id)
          || ID_BOTTOM_CARD_CLICK_BTN.equals(id)
          || ID_BACK_BUTTON_CARD.equals(id)
          || ID_GROUP_RIDE_BUTTON_CARD.equals(id)
          || ID_NBF_VIEW_PROMO.equals(id)
          || ID_OPTION_CONTAINER.equals(id)
          || ID_TRANSPORT_GRAB_NOW_BTN.equals(id)
          || ID_TRANSPORT_BOOK_BTN.equals(id)
          || ID_PIN_INFO_TITLE_CONTAINER.equals(id)
          || ID_PIN_INFO_EXTRA.equals(id)) {
        return Role.ROLE_BUTTON;
      }
    }
    if (isServiceSelectorTab(node)) {
      return Role.ROLE_TAB_BAR;
    }
    if (isMapMyLocationButton(node)
        || isMerchantFavoriteButton(node)
        || isTransportBackButton(node)
        || isRiderSelectorNode(node)
        || isPaymentTagButton(node)
        || isGrabRewardsShortcutCard(node)
        || isHomeServiceTile(node)
        || isHomeRestaurantCard(node)
        || isDishCardNode(node)
        || isVehicleOptionRow(node)
        || isTransportPickupRow(node)
        || isPromoCheckboxCard(node)
        || isBasketPaymentRow(node)
        || isDeliveryOptionRow(node)
        || isTransportSeeAllTile(node)
        || resolveGrabXuBannerLabel(node) != null
        || resolveStepperChildLabel(node) != null
        || isHeaderIconButton(node)
        || isGdsButtonWrapper(node)) {
      return Role.ROLE_BUTTON;
    }
    return null;
  }

  /** Groups composite Grab cards/buttons/tabs so accessibility focus stops once per logical item. */
  public static boolean isGroupedCard(@Nullable AccessibilityNodeInfoCompat node) {
    if (!UniversalAccessibilityHelper.isFocusFilterEnabled() || !isGrabNode(node)) {
      return false;
    }
    String id = node.getViewIdResourceName();
    if (id != null) {
      if (BOTTOM_TAB_IDS.contains(id)
          || ID_SEARCH_ENTRY_CONTENT.equals(id)
          || ID_ROOT_PAYMENT_STATUS.equals(id)
          || ID_GDS_APPBAR_NAV_BTN.equals(id)
          || ID_GDS_APPBAR_ACTION_BTN_ONE.equals(id)
          || ID_GDS_APPBAR_LABEL_ACTION.equals(id)
          || ID_GDS_APPBAR_CUSTOM_TITLE.equals(id)
          || ID_GDS_APPBAR_TITLE_SUB.equals(id)
          || ID_ITEM_SECTION_HEADER_FEED.equals(id)
          || ID_REVIEW_TITLE_CONTAINER.equals(id)
          || ID_GF_MENU_TOPFOLD_MEX_INFO.equals(id)
          || ID_GF_BASKET_BTN_DOCK.equals(id)
          || ID_GRAB_MORE_FLOATING_BTN.equals(id)
          || ID_DUXTON_DISH_HEADER.equals(id)
          || ID_MENU_EDIT_COMMENT_HEADER.equals(id)
          || ID_MENU_EDIT_STEPPER.equals(id)
          || ID_MENU_EDIT_BASKET_BTN.equals(id)
          || ID_LAYOUT_ITEM_DUXTON.equals(id)
          || ID_MAP_BASE_BACK_BTN.equals(id)
          || ID_MAP_BASE_POI_ICON.equals(id)
          || ID_MAP_BASE_POI_SEARCH.equals(id)
          || ID_MAP_BASE_POI_CAMERA.equals(id)
          || ID_BOTTOM_CARD_NOTE.equals(id)
          || ID_BOTTOM_CARD_CLICK_BTN.equals(id)
          || ID_BACK_BUTTON_CARD.equals(id)
          || ID_GROUP_RIDE_BUTTON_CARD.equals(id)
          || ID_NBF_VIEW_PROMO.equals(id)
          || ID_OPTION_CONTAINER.equals(id)
          || ID_TRANSPORT_GRAB_NOW_BTN.equals(id)
          || ID_TRANSPORT_BOOK_BTN.equals(id)
          || ID_PIN_INFO_TITLE_CONTAINER.equals(id)) {
        return true;
      }
    }
    return isServiceSelectorTab(node)
        || isMapMyLocationButton(node)
        || isMerchantFavoriteButton(node)
        || isTransportBackButton(node)
        || isDishGalleryNode(node)
        || isRiderSelectorNode(node)
        || isPaymentTagButton(node)
        || isGrabRewardsShortcutCard(node)
        || isHomeServiceTile(node)
        || isHomeRestaurantCard(node)
        || isDishCardNode(node)
        || isVehicleOptionRow(node)
        || isTransportPickupRow(node)
        || isPromoCheckboxCard(node)
        || isCutleryRow(node)
        || isBasketPaymentRow(node)
        || isDeliveryOptionRow(node)
        || isPricingRow(node)
        || isBasketTotalGroup(node)
        || isReviewCard(node)
        || isAdSlideCard(node)
        || isHeaderIconButton(node)
        || isGdsButtonWrapper(node)
        || isGroupedGenericComposeCard(node);
  }

  /**
   * Hides giant clickable root wrappers, decorative overlays, empty lists/views, duplicate wrappers,
   * and background merchant-menu subtrees while the dish-detail overlay is open.
   */
  public static boolean shouldHideNode(@Nullable AccessibilityNodeInfoCompat node) {
    if (!UniversalAccessibilityHelper.isFocusFilterEnabled() || !isGrabNode(node)) {
      return false;
    }
    String id = node.getViewIdResourceName();
    if (id != null && ALWAYS_HIDDEN_IDS.contains(id)) {
      return true;
    }
    if (ID_GDS_APPBAR_HEADING_REGULAR.equals(id)
        && TextUtils.isEmpty(node.getText())
        && TextUtils.isEmpty(node.getContentDescription())) {
      return true;
    }
    if (ID_NODE_MESSAGES_CONTAINER.equals(id) && node.getChildCount() == 0) {
      return true;
    }
    // Hide the empty EditText inside the fake Home search bar.
    if (node.isEditable() && hasAncestorWithId(node, ID_SEARCH_ENTRY_DUXTON_BG, 5)) {
      return true;
    }
    // Hide outer "Mở tính năng tìm kiếm" wrapper so focus lands once on search_entry_content.
    if (node.isClickable()
        && "Mở tính năng tìm kiếm".equals(trimmed(node.getContentDescription()))
        && hasDescendantWithId(node, ID_SEARCH_ENTRY_CONTENT, 6)) {
      return true;
    }
    // Hide background merchant menu when dish-detail overlay (edit_menu_root) is open.
    if (isOccludedByDishDetailModal(node)) {
      return true;
    }
    // Hide unlabeled map pin overlay wrapper in map_base_discovery_map_layers.
    if (node.isClickable()
        && TextUtils.isEmpty(node.getText())
        && TextUtils.isEmpty(node.getContentDescription())
        && hasAncestorWithId(node, ID_MAP_BASE_MAP_LAYERS, 3)) {
      return true;
    }
    // Hide empty clickable View right before prominenceBannerContainer in navBookingDetail.
    if (node.isClickable()
        && node.getChildCount() == 0
        && TextUtils.isEmpty(node.getText())
        && TextUtils.isEmpty(node.getContentDescription())
        && isViewClass(node.getClassName())
        && hasAncestorWithId(node, ID_PREFIX + "navBookingDetail", 3)) {
      return true;
    }
    // Hide redundant outer wrappers that wrap an already-grouped card.
    if (isRedundantOuterWrapper(node)) {
      return true;
    }
    // Hide purely decorative empty leaf Views/Buttons with no label.
    if (node.getChildCount() == 0
        && !node.isEditable()
        && TextUtils.isEmpty(node.getText())
        && TextUtils.isEmpty(node.getContentDescription())
        && !isMapMyLocationButton(node)
        && !isDishGalleryNode(node)
        && resolveGrabXuBannerLabel(node) == null
        && resolveStepperChildLabel(node) == null
        && !node.isClickable()
        && !node.isFocusable()) {
      return true;
    }
    // Hide decorative ImageView inside dlv1 with no label (e.g., Transport home illustration).
    if (isImageViewClass(node.getClassName())
        && !node.isClickable()
        && TextUtils.isEmpty(node.getContentDescription())
        && TextUtils.isEmpty(node.getText())) {
      return true;
    }
    return false;
  }

  /** Allows auto-OCR on unlabeled GrabXu promo image banners in Transport Home. */
  public static boolean shouldAllowAutoOcr(@Nullable AccessibilityNodeInfoCompat node) {
    return isGrabNode(node) && resolveGrabXuBannerLabel(node) != null;
  }

  // ===== Public helpers shared with GrabActionsMenu =====

  public static boolean isDishCardNode(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isGrabNode(node) || !node.isClickable() || !node.isFocusable() || node.getChildCount() < 2) {
      return false;
    }
    if (!isViewClass(node.getClassName())) {
      return false;
    }
    if (!hasAncestorWithId(node, ID_HORIZONTAL_RECYCLER_VIEW, 4)
        && !hasAncestorWithId(node, ID_GF_MENUS, 5)
        && !hasAncestorWithId(node, ID_RV_RECOMMEND_ITEMS, 4)) {
      return false;
    }
    return findDishQuickAddButton(node) != null;
  }

  /** Finds the inner unlabeled quick-add ("+") button inside a GrabFood dish card. */
  @Nullable
  public static AccessibilityNodeInfoCompat findDishQuickAddButton(
      @Nullable AccessibilityNodeInfoCompat dishCard) {
    if (dishCard == null) {
      return null;
    }
    for (int i = 0; i < dishCard.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = dishCard.getChild(i);
      if (child != null
          && child.isClickable()
          && child.isFocusable()
          && isViewClass(child.getClassName())
          && TextUtils.isEmpty(child.getText())
          && TextUtils.isEmpty(child.getContentDescription())
          && collectAllTexts(child, 6).isEmpty()) {
        return child;
      }
    }
    return null;
  }

  public static boolean isQuantityStepperNode(@Nullable AccessibilityNodeInfoCompat node) {
    return isGrabNode(node) && ID_MENU_EDIT_STEPPER.equals(node.getViewIdResourceName());
  }

  /**
   * Finds the decrement ({@code increment == false}) or increment ({@code increment == true})
   * button inside {@code menu_edit_duxton_quantity_stepper}.
   */
  @Nullable
  public static AccessibilityNodeInfoCompat findStepperButton(
      @Nullable AccessibilityNodeInfoCompat stepperRoot, boolean increment) {
    if (stepperRoot == null) {
      return null;
    }
    List<AccessibilityNodeInfoCompat> buttons = new ArrayList<>();
    collectClickableLeafButtons(stepperRoot, buttons, 0);
    if (buttons.size() < 2) {
      return null;
    }
    return increment ? buttons.get(buttons.size() - 1) : buttons.get(0);
  }

  public static boolean isBasketDishItemNode(@Nullable AccessibilityNodeInfoCompat node) {
    return isGrabNode(node) && ID_LAYOUT_ITEM_DUXTON.equals(node.getViewIdResourceName());
  }

  /** Finds the inner quantity button inside a basket dish item ({@code layout_item_duxton}). */
  @Nullable
  public static AccessibilityNodeInfoCompat findBasketDishQuantityButton(
      @Nullable AccessibilityNodeInfoCompat dishItem) {
    if (dishItem == null) {
      return null;
    }
    AccessibilityNodeInfoCompat wrapper = dishItem.getChildCount() == 1 ? dishItem.getChild(0) : dishItem;
    if (wrapper == null) {
      return null;
    }
    for (int i = 0; i < wrapper.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = wrapper.getChild(i);
      if (child != null && child.isClickable() && child.isFocusable()) {
        List<String> texts = collectAllTexts(child, 4);
        if (texts.size() == 1 && texts.get(0).matches("^\\d+$")) {
          return child;
        }
      }
    }
    return null;
  }

  public static boolean isPromoCheckboxCard(@Nullable AccessibilityNodeInfoCompat node) {
    if (!isGrabNode(node) || !node.isClickable() || !node.isFocusable()) {
      return false;
    }
    if (findPromoCheckboxButton(node) == null) {
      return false;
    }
    // Only match the innermost card that directly owns text + checkbox, not outer Compose wrappers.
    return hasDirectTextChild(node) && !isCutleryRow(node);
  }

  /** Finds the inner clickable checkbox button containing {@code checkbox_tick}. */
  @Nullable
  public static AccessibilityNodeInfoCompat findPromoCheckboxButton(
      @Nullable AccessibilityNodeInfoCompat card) {
    if (card == null) {
      return null;
    }
    for (int i = 0; i < card.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = card.getChild(i);
      if (child != null && child.isClickable() && containsDescription(child, "checkbox_tick", 2)) {
        return child;
      }
    }
    return null;
  }

  // ===== Pure logic helpers (unit-tested directly) =====

  public static String cleanGrabText(@Nullable String raw) {
    if (raw == null) {
      return "";
    }
    String s = raw;
    s = CODE_TOKEN_PATTERN.matcher(s).replaceAll("");
    s = ICON_TAG_PATTERN.matcher(s).replaceAll("");
    s = REPLACEMENT_CHAR_PATTERN.matcher(s).replaceAll("");
    s = NA_ADDRESS_PATTERN.matcher(s).replaceAll("");
    s = RATING_WITH_COUNT_PATTERN.matcher(s).replaceAll("$1 sao, $2 đánh giá");
    s = RATING_ONLY_PATTERN.matcher(s).replaceAll("$1 sao");
    s = s.replace("  •  ", ", ").replace(" • ", ", ");
    s = MULTI_SPACE_PATTERN.matcher(s).replaceAll(" ").trim();
    s = s.replace(" ,", ",");
    if ("Payment".equalsIgnoreCase(s)) {
      return "Thanh toán";
    }
    if ("Add a card".equalsIgnoreCase(s)) {
      return "Thêm thẻ";
    }
    return s;
  }

  public static String cleanGrabDescription(@Nullable String raw) {
    if (raw == null) {
      return "";
    }
    String trimmed = raw.trim();
    if (trimmed.isEmpty()) {
      return "";
    }
    if ("DuxtonIconButton".equalsIgnoreCase(trimmed)
        || "CategoryIcon".equalsIgnoreCase(trimmed)
        || "checkbox_tick".equalsIgnoreCase(trimmed)
        || "FEED_ADS_EXTERNAL".equalsIgnoreCase(trimmed)) {
      return "";
    }
    if (trimmed.startsWith("Showing a Map created with grabmap")) {
      return "Bản đồ Grab";
    }
    String s = DROP_OFF_PREFIX.matcher(trimmed).replaceFirst("Điểm đến: ");
    s = PICK_UP_PREFIX.matcher(s).replaceFirst("Điểm đón: ");
    return cleanGrabText(s);
  }

  public static String formatBarePrice(String token) {
    if (token == null) {
      return "";
    }
    String t = token.trim();
    if (BARE_PRICE_PATTERN.matcher(t).matches()) {
      return t + "đ";
    }
    return t;
  }

  public static String formatDishParts(List<String> rawParts) {
    String dishName = null;
    String price = null;
    List<String> extras = new ArrayList<>();
    for (String part : rawParts) {
      String cleaned = cleanGrabText(part);
      if (cleaned.isEmpty()
          || "·".equals(cleaned)
          || "•".equals(cleaned)
          || ",".equals(cleaned)) {
        continue;
      }
      if (BARE_PRICE_PATTERN.matcher(cleaned).matches()
          || cleaned.endsWith("₫")
          || cleaned.endsWith("đ")) {
        if (price == null) {
          price = formatBarePrice(cleaned);
        }
      } else if ("Bán chạy".equalsIgnoreCase(cleaned)) {
        extras.add(cleaned);
      } else if (dishName == null) {
        dishName = cleaned;
      } else if (!cleaned.equalsIgnoreCase(dishName)) {
        extras.add(cleaned);
      }
    }
    List<String> ordered = new ArrayList<>();
    if (dishName != null) {
      ordered.add(dishName);
    }
    if (price != null) {
      ordered.add(price);
    }
    ordered.addAll(extras);
    return String.join(", ", ordered);
  }

  public static String formatVehicleOptionParts(List<String> rawParts) {
    List<String> result = new ArrayList<>();
    String firstPrice = null;
    String pendingSeats = null;
    for (String raw : rawParts) {
      String c = cleanGrabText(raw);
      if (c.isEmpty() || "·".equals(c) || "•".equals(c) || ",".equals(c)) {
        continue;
      }
      if (c.endsWith("₫") && !c.contains("-")) {
        if (pendingSeats != null) {
          result.add(pendingSeats + " chỗ");
          pendingSeats = null;
        }
        if (firstPrice == null) {
          firstPrice = c;
          result.add(c);
        } else {
          result.add("giá gốc " + c);
        }
        continue;
      }
      if (c.matches("^\\+\\d+$")) {
        if (pendingSeats != null) {
          result.add(pendingSeats + " chỗ");
          pendingSeats = null;
        }
        result.add(c + " điểm");
        continue;
      }
      if (c.matches("^\\d{1,2}$")) {
        pendingSeats = c;
        continue;
      }
      if (pendingSeats != null) {
        if (!c.toLowerCase(Locale.ROOT).contains(pendingSeats + " chỗ")) {
          result.add(pendingSeats + " chỗ");
        }
        pendingSeats = null;
      }
      result.add(c);
    }
    if (pendingSeats != null) {
      result.add(pendingSeats + " chỗ");
    }
    return String.join(", ", result);
  }

  // ===== Structural matchers & label builders =====

  private static boolean isOccludedByDishDetailModal(AccessibilityNodeInfoCompat node) {
    if (hasAncestorWithId(node, ID_EDIT_MENU_ROOT, 24)
        || ID_EDIT_MENU_ROOT.equals(node.getViewIdResourceName())) {
      return false;
    }
    AccessibilityNodeInfoCompat gfMenuRoot = findAncestorWithId(node, ID_GF_MENU_ROOT, 24);
    if (gfMenuRoot == null) {
      return false;
    }
    for (int i = 0; i < gfMenuRoot.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = gfMenuRoot.getChild(i);
      if (child != null
          && ID_EDIT_MENU_ROOT.equals(child.getViewIdResourceName())
          && child.isVisibleToUser()) {
        return true;
      }
    }
    return false;
  }

  private static boolean isRedundantOuterWrapper(AccessibilityNodeInfoCompat node) {
    String id = node.getViewIdResourceName();
    if (ID_NEWFACE_SHORTCUT_CARDVIEW.equals(id) || ID_DUXTON_SHORTCUT.equals(id)) {
      return true;
    }
    if (!node.isClickable() || !node.isFocusable()) {
      return false;
    }
    // Outer FrameLayout wrapping item_section_header_feed or duxton_card or ad_compose_view.
    if (isFrameLayoutClass(node.getClassName()) && node.getChildCount() == 1) {
      AccessibilityNodeInfoCompat child = node.getChild(0);
      if (child != null) {
        String cid = child.getViewIdResourceName();
        if (ID_ITEM_SECTION_HEADER_FEED.equals(cid)
            || ID_DUXTON_CARD.equals(cid)
            || ID_CAROUSEL_AD_VIEWPAGER.equals(cid)
            || (ID_PREFIX + "carousel_ad_viewpager_wrapper").equals(cid)
            || ID_NEWFACE_SHORTCUT_CARDVIEW.equals(cid)
            || hasDescendantWithId(child, ID_AD_COMPOSE_VIEW, 3)) {
          return true;
        }
      }
    }
    // Outer clickable View wrapping another single clickable View in Promo list ("Dùng GrabGifts",
    // "Giảm 25.000₫").
    if (isViewClass(node.getClassName())
        && TextUtils.isEmpty(node.getText())
        && TextUtils.isEmpty(node.getContentDescription())
        && !hasDirectTextChild(node)
        && hasAncestorWithId(node, ID_PREFIX + "recycler_view", 5)) {
      AccessibilityNodeInfoCompat cur = node;
      for (int depth = 0; depth < 2 && cur != null && cur.getChildCount() == 1; depth++) {
        cur = cur.getChild(0);
        if (cur != null && cur.isClickable() && cur.isFocusable() && hasDirectTextChild(cur)) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean isMapMyLocationButton(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && TextUtils.isEmpty(node.getText())
        && TextUtils.isEmpty(node.getContentDescription())
        && hasAncestorWithId(node, ID_MAP_BASE_BOTTOM_BTN_CONTAINER, 2);
  }

  private static boolean isMerchantFavoriteButton(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && isViewClass(node.getClassName())
        && hasAncestorWithId(node, ID_GDS_APPBAR_CUSTOM_ACTIONS, 4)
        && containsDescription(node, "DuxtonIconButton", 3)
        && collectAllTexts(node, 8).isEmpty();
  }

  private static boolean isTransportBackButton(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && isViewClass(node.getClassName())
        && hasAncestorWithId(node, ID_TRANSPORT_BOOKSMART_HOME, 7)
        && containsDescription(node, "DuxtonIconButton", 2)
        && collectAllTexts(node, 4).isEmpty();
  }

  private static boolean isDishGalleryNode(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && isViewClass(node.getClassName())
        && hasAncestorWithId(node, ID_MENU_EDIT_GALLERY, 3);
  }

  private static boolean isRiderSelectorNode(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && hasAncestorWithId(node, ID_SHIMMER_LAYOUT, 2)
        && hasDescendantWithId(node, ID_RIDER_USERNAME, 3);
  }

  private static boolean isPaymentTagButton(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && isViewClass(node.getClassName())
        && hasAncestorWithId(node, ID_NODE_PAYMENT_TAG_COMPOSE, 3);
  }

  private static boolean isGrabRewardsShortcutCard(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable() || !node.isFocusable() || !isViewClass(node.getClassName())) {
      return false;
    }
    if (!hasAncestorWithId(node, ID_SHORTCUT_RECYCLER_VIEW, 8)) {
      return false;
    }
    return !hasAncestorWithId(node, ID_ROOT_PAYMENT_STATUS, 8) && hasDirectTextChild(node);
  }

  private static boolean isHomeServiceTile(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && isViewClass(node.getClassName())
        && hasAncestorWithId(node, ID_HOMECOMING_COMPOSE_VIEW, 3);
  }

  private static boolean isHomeRestaurantCard(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && isViewClass(node.getClassName())
        && hasAncestorWithId(node, ID_DUXTON_CARD, 3);
  }

  private static boolean isVehicleOptionRow(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && isViewClass(node.getClassName())
        && hasAncestorWithId(node, ID_REDBULL_CONFIRMATION_COMPOSE, 4)
        && containsDescription(node, "CategoryIcon", 2);
  }

  private static boolean isTransportPickupRow(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && node.isLongClickable()
        && isComposeViewClass(node.getClassName())
        && hasAncestorWithId(node, ID_MAP_BASE_DEFAULT_LIST, 3);
  }

  private static boolean isCutleryRow(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable() || !node.isFocusable() || !hasDirectTextChild(node)) {
      return false;
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat c = node.getChild(i);
      if (c != null && "Dụng cụ ăn uống".equals(trimmed(c.getText()))) {
        return true;
      }
    }
    return false;
  }

  private static boolean isBasketPaymentRow(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && isViewClass(node.getClassName())
        && hasDirectTextChild(node)
        && hasAncestorWithId(node, ID_GF_DELV_BASKET_PAYMENT, 5);
  }

  private static boolean isServiceSelectorTab(AccessibilityNodeInfoCompat node) {
    if (!node.isFocusable()) {
      return false;
    }
    AccessibilityNodeInfoCompat p = node.getParent();
    AccessibilityNodeInfoCompat gp = p != null ? p.getParent() : null;
    return gp != null && ID_SERVICE_SELECTOR_TABS.equals(gp.getViewIdResourceName());
  }

  private static boolean isDeliveryOptionRow(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable()
        || !node.isFocusable()
        || !isViewClass(node.getClassName())
        || !hasDirectTextChild(node)
        || !hasAncestorWithId(node, ID_BASKET_ROOT, 12)) {
      return false;
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat c = node.getChild(i);
      String t = c != null ? trimmed(c.getText()) : "";
      if (t.startsWith("Ưu tiên")
          || t.startsWith("Nhanh")
          || t.startsWith("Tiết kiệm")
          || "Đặt giao sau".equals(t)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isPricingRow(AccessibilityNodeInfoCompat node) {
    if (!isViewClass(node.getClassName()) || !hasDirectTextChild(node)) {
      return false;
    }
    return hasAncestorWithId(node, ID_FOOD_PRICING_RECYCLER, 4);
  }

  private static boolean isBasketTotalGroup(AccessibilityNodeInfoCompat node) {
    if (!isViewClass(node.getClassName())
        || node.isClickable()
        || !hasDirectTextChild(node)
        || !hasAncestorWithId(node, ID_DELV_BASKET_BOTTOM, 7)) {
      return false;
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat c = node.getChild(i);
      if (c != null && "Tổng cộng".equals(trimmed(c.getText()))) {
        return true;
      }
    }
    return false;
  }

  private static boolean isReviewCard(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && isViewClass(node.getClassName())
        && hasAncestorWithId(node, ID_REVIEW_CAROUSEL, 5);
  }

  private static boolean isAdSlideCard(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && isViewClass(node.getClassName())
        && hasDirectTextChild(node)
        && hasAncestorWithId(node, ID_AD_COMPOSE_VIEW, 3);
  }

  private static boolean isTransportSeeAllTile(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable()
        || !node.isFocusable()
        || !isViewClass(node.getClassName())
        || !hasAncestorWithId(node, ID_TRANSPORT_BOOKSMART_HOME, 8)) {
      return false;
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat c = node.getChild(i);
      if (c != null && "Xem tất cả".equals(trimmed(c.getText()))) {
        return true;
      }
    }
    return false;
  }

  @Nullable
  private static String resolveGrabXuBannerLabel(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable()
        || !node.isFocusable()
        || !isViewClass(node.getClassName())
        || !collectAllTexts(node, 4).isEmpty()
        || !TextUtils.isEmpty(node.getContentDescription())
        || !hasAncestorWithId(node, ID_TRANSPORT_BOOKSMART_HOME, 9)) {
      return null;
    }
    AccessibilityNodeInfoCompat parent = node.getParent();
    if (parent == null || !parent.isScrollable()) {
      return null;
    }
    int idx = -1;
    for (int i = 0; i < parent.getChildCount(); i++) {
      AccessibilityNodeInfoCompat c = parent.getChild(i);
      if (c != null && c.equals(node)) {
        idx = i + 1;
        break;
      }
    }
    return idx > 0 ? "Ưu đãi GrabXu " + idx : "Ưu đãi GrabXu";
  }

  @Nullable
  private static String resolveStepperChildLabel(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable()
        || !node.isFocusable()
        || !isViewClass(node.getClassName())
        || !hasAncestorWithId(node, ID_MENU_EDIT_STEPPER, 3)) {
      return null;
    }
    AccessibilityNodeInfoCompat parent = node.getParent();
    if (parent == null || parent.getChildCount() < 3) {
      return null;
    }
    if (node.equals(parent.getChild(0))) {
      return "Giảm số lượng";
    }
    if (node.equals(parent.getChild(parent.getChildCount() - 1))) {
      return "Tăng số lượng";
    }
    return null;
  }

  private static boolean isHeaderIconButton(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && isViewClass(node.getClassName())
        && hasAncestorWithId(node, ID_ACCOUNT_ENTRY_POINT, 4);
  }

  private static boolean isGdsButtonWrapper(AccessibilityNodeInfoCompat node) {
    return node.isClickable()
        && node.isFocusable()
        && hasDescendantWithId(node, ID_GDS_BUTTON_ROOT, 2);
  }

  private static boolean isGroupedGenericComposeCard(AccessibilityNodeInfoCompat node) {
    if (!node.isClickable() || !node.isFocusable() || !isViewClass(node.getClassName())) {
      return false;
    }
    return hasAncestorWithId(node, ID_GF_MENU_TOPFOLD_ACTION_TOOLS, 5)
        || hasAncestorWithId(node, ID_GF_MENU_TOPFOLD_PROMOS, 5)
        || hasAncestorWithId(node, ID_SHORTCUT_COMPOSE_CONTAINER, 4)
        || hasAncestorWithId(node, ID_PROMOS_COMPOSE_VIEW, 4)
        || hasAncestorWithId(node, ID_GF_BASKET_ADDRESS, 5)
        || (hasAncestorWithId(node, ID_TRANSPORT_BOOKSMART_HOME, 8) && hasDirectTextChild(node));
  }

  private static String buildMerchantInfoLabel(AccessibilityNodeInfoCompat node) {
    List<String> raw = collectAllTexts(node, 16);
    List<String> formatted = new ArrayList<>();
    for (int i = 0; i < raw.size(); i++) {
      String t = cleanGrabText(raw.get(i));
      if (t.isEmpty()) {
        continue;
      }
      if (RATING_NUMBER_PATTERN.matcher(t).matches()) {
        formatted.add(t + " sao");
        continue;
      }
      Matcher m = REVIEW_COUNT_PATTERN.matcher(t);
      if (m.matches()) {
        formatted.add(m.group(1) + " đánh giá");
        continue;
      }
      formatted.add(t);
    }
    return TextUtils.join(", ", formatted);
  }

  private static String buildDishHeaderLabel(AccessibilityNodeInfoCompat node) {
    return formatDishParts(collectAllTexts(node, 8));
  }

  private static String buildAddToBasketLabel(AccessibilityNodeInfoCompat node) {
    String btnText = joinCleanTexts(collectAllTexts(node, 12));
    if (TextUtils.isEmpty(btnText)) {
      return "Thêm vào giỏ hàng";
    }
    // Append "đ" to bare trailing price if needed.
    int dashIdx = btnText.lastIndexOf('-');
    if (dashIdx >= 0 && dashIdx + 1 < btnText.length()) {
      String pricePart = btnText.substring(dashIdx + 1).trim();
      String formattedPrice = formatBarePrice(pricePart);
      btnText = btnText.substring(0, dashIdx).trim() + ", " + formattedPrice;
    }
    AccessibilityNodeInfoCompat modal = findAncestorWithId(node, ID_EDIT_MENU_ROOT, 5);
    if (modal != null) {
      AccessibilityNodeInfoCompat header = findDescendantById(modal, ID_DUXTON_DISH_HEADER, 12);
      if (header != null) {
        List<String> headerTexts = collectAllTexts(header, 6);
        if (!headerTexts.isEmpty()) {
          String dishName = cleanGrabText(headerTexts.get(0));
          if (!dishName.isEmpty()
              && btnText.startsWith("Thêm vào giỏ hàng")
              && !btnText.contains(dishName)) {
            return btnText.replaceFirst(
                "^Thêm vào giỏ hàng", "Thêm " + Matcher.quoteReplacement(dishName) + " vào giỏ hàng");
          }
        }
      }
    }
    return btnText;
  }

  private static String buildBasketDockLabel(AccessibilityNodeInfoCompat node) {
    List<String> raw = collectAllTexts(node, 16);
    StringBuilder sb = new StringBuilder();
    for (String part : raw) {
      String c = cleanGrabText(part);
      if (c.isEmpty() || "•".equals(c) || "·".equals(c)) {
        continue;
      }
      if (sb.length() > 0) {
        if ("món".equalsIgnoreCase(c)) {
          sb.append(' ');
        } else {
          sb.append(", ");
        }
      }
      sb.append(c);
    }
    return sb.toString();
  }

  private static String buildBasketDishLabel(AccessibilityNodeInfoCompat node) {
    List<String> raw = collectAllTexts(node, 16);
    List<String> parts = new ArrayList<>();
    for (String r : raw) {
      String c = cleanGrabText(r);
      if (c.isEmpty()) {
        continue;
      }
      if (c.matches("^\\d{1,2}$")) {
        parts.add("số lượng " + c);
      } else {
        parts.add(formatBarePrice(c));
      }
    }
    return TextUtils.join(", ", parts);
  }

  private static String buildDishCardLabel(AccessibilityNodeInfoCompat node) {
    return formatDishParts(collectAllTexts(node, 16));
  }

  private static String buildVehicleOptionLabel(AccessibilityNodeInfoCompat node) {
    return formatVehicleOptionParts(collectAllTexts(node, 20));
  }

  private static String buildPickupRowLabel(AccessibilityNodeInfoCompat node) {
    return joinCleanTexts(collectAllTexts(node, 12));
  }

  private static String buildDeliveryOptionLabel(AccessibilityNodeInfoCompat node) {
    List<String> raw = collectAllTexts(node, 12);
    List<String> parts = new ArrayList<>();
    for (String r : raw) {
      String c = cleanGrabText(r);
      if (!c.isEmpty()) {
        parts.add(formatBarePrice(c));
      }
    }
    return TextUtils.join(", ", parts);
  }

  private static String buildPricingRowLabel(AccessibilityNodeInfoCompat node) {
    List<String> raw = collectAllTexts(node, 8);
    List<String> parts = new ArrayList<>();
    for (String r : raw) {
      String c = cleanGrabText(r);
      if (!c.isEmpty()) {
        parts.add(formatBarePrice(c));
      }
    }
    return TextUtils.join(", ", parts);
  }

  private static String buildBasketTotalLabel(AccessibilityNodeInfoCompat node) {
    List<String> raw = collectAllTexts(node, 6);
    if (raw.size() >= 2) {
      return cleanGrabText(raw.get(0)) + ": " + formatBarePrice(cleanGrabText(raw.get(1)));
    }
    return joinCleanTexts(raw);
  }

  private static String buildRewardsShortcutLabel(AccessibilityNodeInfoCompat node) {
    List<String> raw = collectAllTexts(node, 8);
    List<String> parts = new ArrayList<>();
    parts.add("Ưu đãi");
    for (String r : raw) {
      String c = cleanGrabText(r);
      if (!c.isEmpty() && !"-".equals(c) && !"Ưu đãi".equalsIgnoreCase(c)) {
        parts.add(c);
      }
    }
    return TextUtils.join(", ", parts);
  }

  private static String buildHomeServiceTileLabel(AccessibilityNodeInfoCompat node) {
    List<String> texts = collectAllTexts(node, 8);
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = node.getChild(i);
      String d = child != null ? cleanGrabDescription(trimmed(child.getContentDescription())) : "";
      if ("Tất cả dịch vụ".equals(d)) {
        return d;
      }
    }
    return joinCleanTexts(texts);
  }

  private static String buildMapPinLabel(AccessibilityNodeInfoCompat node) {
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat c = node.getChild(i);
      if (c == null) {
        continue;
      }
      String label = findFirstPinTitleDescription(c, 0);
      if (!TextUtils.isEmpty(label)) {
        return cleanGrabDescription(label);
      }
    }
    return joinCleanTexts(collectAllTexts(node, 8));
  }

  @Nullable
  private static String findFirstPinTitleDescription(AccessibilityNodeInfoCompat node, int depth) {
    if (depth > 3) {
      return null;
    }
    if ((ID_PREFIX + "pin_info_redesign_tv_title").equals(node.getViewIdResourceName())) {
      CharSequence desc = node.getContentDescription();
      if (!TextUtils.isEmpty(desc)) {
        return desc.toString();
      }
      CharSequence text = node.getText();
      if (!TextUtils.isEmpty(text)) {
        return text.toString();
      }
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat child = node.getChild(i);
      if (child != null) {
        String found = findFirstPinTitleDescription(child, depth + 1);
        if (found != null) {
          return found;
        }
      }
    }
    return null;
  }

  // ===== Generic tree utilities =====

  private static List<String> collectAllTexts(AccessibilityNodeInfoCompat root, int maxNodes) {
    List<String> out = new ArrayList<>();
    int[] visited = new int[] {0};
    collectAllTextsDfs(root, out, visited, maxNodes);
    return out;
  }

  private static void collectAllTextsDfs(
      AccessibilityNodeInfoCompat node, List<String> out, int[] visited, int maxNodes) {
    if (node == null || visited[0] >= maxNodes) {
      return;
    }
    visited[0]++;
    CharSequence text = node.getText();
    if (!TextUtils.isEmpty(text)) {
      String t = text.toString().trim();
      if (!t.isEmpty()) {
        out.add(t);
      }
    }
    for (int i = 0; i < node.getChildCount() && visited[0] < maxNodes; i++) {
      collectAllTextsDfs(node.getChild(i), out, visited, maxNodes);
    }
  }

  private static String joinCleanTexts(List<String> raw) {
    List<String> cleaned = new ArrayList<>();
    for (String r : raw) {
      String c = cleanGrabText(r);
      if (!c.isEmpty() && !"·".equals(c) && !"•".equals(c)) {
        cleaned.add(c);
      }
    }
    return TextUtils.join(", ", cleaned);
  }

  @Nullable
  private static String findFirstDigitText(AccessibilityNodeInfoCompat root) {
    for (String t : collectAllTexts(root, 10)) {
      if (t.matches("^\\d+$")) {
        return t;
      }
    }
    return null;
  }

  private static void collectClickableLeafButtons(
      AccessibilityNodeInfoCompat node, List<AccessibilityNodeInfoCompat> out, int depth) {
    if (node == null || depth > 5) {
      return;
    }
    if (node.isClickable() && node.isFocusable() && !ID_MENU_EDIT_STEPPER.equals(node.getViewIdResourceName())) {
      out.add(node);
      return;
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      collectClickableLeafButtons(node.getChild(i), out, depth + 1);
    }
  }

  private static boolean hasDirectTextChild(AccessibilityNodeInfoCompat node) {
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat c = node.getChild(i);
      if (c != null && !TextUtils.isEmpty(c.getText())) {
        return true;
      }
    }
    return false;
  }

  private static boolean containsDescription(
      AccessibilityNodeInfoCompat node, String target, int maxDepth) {
    if (node == null || maxDepth < 0) {
      return false;
    }
    if (target.equals(trimmed(node.getContentDescription()))) {
      return true;
    }
    if (maxDepth == 0) {
      return false;
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      if (containsDescription(node.getChild(i), target, maxDepth - 1)) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasAncestorWithId(
      AccessibilityNodeInfoCompat node, String targetId, int maxDepth) {
    return findAncestorWithId(node, targetId, maxDepth) != null;
  }

  @Nullable
  private static AccessibilityNodeInfoCompat findAncestorWithId(
      AccessibilityNodeInfoCompat node, String targetId, int maxDepth) {
    AccessibilityNodeInfoCompat cur = node.getParent();
    for (int depth = 0; depth < maxDepth && cur != null; depth++) {
      if (targetId.equals(cur.getViewIdResourceName())) {
        return cur;
      }
      cur = cur.getParent();
    }
    return null;
  }

  private static boolean hasDescendantWithId(
      AccessibilityNodeInfoCompat node, String targetId, int maxDepth) {
    return findDescendantById(node, targetId, maxDepth) != null;
  }

  @Nullable
  private static AccessibilityNodeInfoCompat findDescendantById(
      AccessibilityNodeInfoCompat node, String targetId, int maxDepth) {
    if (node == null || maxDepth < 0) {
      return null;
    }
    if (targetId.equals(node.getViewIdResourceName())) {
      return node;
    }
    if (maxDepth == 0) {
      return null;
    }
    for (int i = 0; i < node.getChildCount(); i++) {
      AccessibilityNodeInfoCompat found = findDescendantById(node.getChild(i), targetId, maxDepth - 1);
      if (found != null) {
        return found;
      }
    }
    return null;
  }

  @Nullable
  private static String findDescendantTextById(AccessibilityNodeInfoCompat node, String targetId) {
    AccessibilityNodeInfoCompat found = findDescendantById(node, targetId, 4);
    if (found != null && !TextUtils.isEmpty(found.getText())) {
      return found.getText().toString().trim();
    }
    return null;
  }

  @Nullable
  private static String findSiblingTextById(AccessibilityNodeInfoCompat node, String siblingId) {
    AccessibilityNodeInfoCompat parent = node.getParent();
    if (parent == null) {
      return null;
    }
    for (int i = 0; i < parent.getChildCount(); i++) {
      AccessibilityNodeInfoCompat c = parent.getChild(i);
      if (c != null && siblingId.equals(c.getViewIdResourceName()) && !TextUtils.isEmpty(c.getText())) {
        return c.getText().toString().trim();
      }
    }
    return null;
  }

  private static boolean isViewClass(@Nullable CharSequence cls) {
    return cls != null && "android.view.View".contentEquals(cls);
  }

  private static boolean isFrameLayoutClass(@Nullable CharSequence cls) {
    return cls != null && cls.toString().endsWith("FrameLayout");
  }

  private static boolean isComposeViewClass(@Nullable CharSequence cls) {
    return cls != null && cls.toString().endsWith("ComposeView");
  }

  private static boolean isImageViewClass(@Nullable CharSequence cls) {
    if (cls == null) {
      return false;
    }
    String s = cls.toString();
    return s.endsWith("ImageView") || s.endsWith("ImageButton");
  }

  private static String trimmed(@Nullable CharSequence cs) {
    return cs == null ? "" : cs.toString().trim();
  }
}
