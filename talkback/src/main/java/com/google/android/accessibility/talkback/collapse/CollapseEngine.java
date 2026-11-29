/*
 * Copyright 2026 SandFly contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.android.accessibility.talkback.collapse;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.collapse.CollapseScript.Activation;
import com.google.android.accessibility.talkback.collapse.CollapseScript.Field;
import com.google.android.accessibility.talkback.collapse.CollapseScript.Section;
import com.google.android.accessibility.talkback.collapse.CollapsedItem.ChildAction;
import com.google.android.accessibility.talkback.compositor.CompositorUtils;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.Filter;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * The shared engine behind per-app list item collapsing. Every entry point first checks the
 * user switch and the package gate: packages without a script, and all packages while the
 * switch is off, keep upstream behaviour exactly. Matching is fail-safe: any doubt means the
 * item is left untouched, never half-collapsed.
 */
public final class CollapseEngine {
  private static final int MAX_ITEM_SEARCH_DEPTH = 24;
  private static final long SHORT_CACHE_TTL_MS = 60L;
  private static final int MAX_SHORT_CACHE_ENTRIES = 48;

  private static final class CachedMatch {
    final long uptimeMs;
    final int childCount;
    final Rect bounds;
    final List<CollapsedItem> items;

    CachedMatch(long uptimeMs, int childCount, Rect bounds, List<CollapsedItem> items) {
      this.uptimeMs = uptimeMs;
      this.childCount = childCount;
      this.bounds = bounds;
      this.items = items;
    }
  }

  private static final LinkedHashMap<AccessibilityNodeInfoCompat, CachedMatch> shortCache =
      new LinkedHashMap<AccessibilityNodeInfoCompat, CachedMatch>(
          MAX_SHORT_CACHE_ENTRIES, 0.75f, /* accessOrder= */ true) {
        @Override
        protected boolean removeEldestEntry(
            Map.Entry<AccessibilityNodeInfoCompat, CachedMatch> eldest) {
          return size() > MAX_SHORT_CACHE_ENTRIES;
        }
      };

  private CollapseEngine() {}

  static void clearCacheForTesting() {
    shortCache.clear();
  }

  public static boolean isEnabled(Context context) {
    if (context == null) {
      return false;
    }
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    return prefs.getBoolean(
        context.getString(R.string.pref_collapse_list_item_actions_key),
        context.getResources().getBoolean(R.bool.pref_collapse_list_item_actions_default));
  }

  /**
   * Composes the collapse rule into a swipe-navigation node filter: inside a collapsed item
   * only the representative passes; the representative itself passes on visibility alone,
   * because its spoken label may be composed by the engine rather than carried by the node.
   */
  public static Filter<AccessibilityNodeInfoCompat> composeNodeFilter(
      Context context, Filter<AccessibilityNodeInfoCompat> baseFilter) {
    if (!isEnabled(context)) {
      return baseFilter;
    }
    return composeNodeFilter(baseFilter, CollapseScripts.all());
  }

  static Filter<AccessibilityNodeInfoCompat> composeNodeFilter(
      Filter<AccessibilityNodeInfoCompat> baseFilter, Map<String, CollapseScript> scripts) {
    final Map<AccessibilityNodeInfoCompat, List<CollapsedItem>> passCache = new HashMap<>();
    return new Filter<AccessibilityNodeInfoCompat>() {
      @Override
      public boolean accept(AccessibilityNodeInfoCompat node) {
        CollapsedItem item = matchContaining(node, scripts, passCache);
        if (item == null) {
          return baseFilter.accept(node);
        }
        if (node.equals(item.representative())) {
          return AccessibilityNodeInfoUtils.isVisible(node);
        }
        return false;
      }
    };
  }

  /** The composed spoken label for a focused composite representative, or null if none. */
  public static @Nullable CharSequence composedLabel(
      Context context, AccessibilityNodeInfoCompat node) {
    CollapsedItem item = matchRepresentative(context, node);
    return item == null ? null : item.composedLabel();
  }

  /** The node a touch on any part of a collapsed item should focus: its representative. */
  public static @Nullable AccessibilityNodeInfoCompat touchTarget(
      Context context, @Nullable AccessibilityNodeInfoCompat node) {
    if (node == null || !isEnabled(context)) {
      return node;
    }
    CollapsedItem item = matchContaining(node, CollapseScripts.all());
    return item == null ? node : item.representative();
  }

  /** The node a double-tap should click instead of the representative, or null for itself. */
  public static @Nullable AccessibilityNodeInfoCompat activationTarget(
      Context context, AccessibilityNodeInfoCompat node) {
    CollapsedItem item = matchRepresentative(context, node);
    return item == null ? null : item.activationTarget();
  }

  /** The node text selection should target instead of the representative, or null for itself. */
  public static @Nullable AccessibilityNodeInfoCompat selectionTarget(
      Context context, AccessibilityNodeInfoCompat node) {
    CollapsedItem item = matchRepresentative(context, node);
    return item == null ? null : item.selectionTarget();
  }

  /** The collapsed item whose representative is exactly this node, or null. */
  public static @Nullable CollapsedItem matchRepresentative(
      Context context, AccessibilityNodeInfoCompat node) {
    if (node == null || !isEnabled(context)) {
      return null;
    }
    CollapsedItem item = matchContaining(node, CollapseScripts.all());
    return (item != null && node.equals(item.representative())) ? item : null;
  }

  /** Finds the collapsed item containing a node, via its nearest collection-item ancestor. */
  static @Nullable CollapsedItem matchContaining(
      AccessibilityNodeInfoCompat node, Map<String, CollapseScript> scripts) {
    return matchContaining(node, scripts, /* passCache= */ null);
  }

  private static @Nullable CollapsedItem matchContaining(
      AccessibilityNodeInfoCompat node,
      Map<String, CollapseScript> scripts,
      @Nullable Map<AccessibilityNodeInfoCompat, List<CollapsedItem>> passCache) {
    if (node == null) {
      return null;
    }
    CollapseScript script = scripts.get(packageName(node));
    if (script == null) {
      return null;
    }
    AccessibilityNodeInfoCompat current = node;
    for (int depth = 0; current != null && depth < MAX_ITEM_SEARCH_DEPTH; depth++) {
      if (script.isCandidateRoot(current)) {
        List<CollapsedItem> items = matchAllCached(script, current, passCache);
        if (!items.isEmpty() || script.pattern() != CollapseScript.Pattern.APP_TREE) {
          return resolveItemForNode(node, items);
        }
      }
      current = current.getParent();
    }
    return null;
  }

  private static @Nullable CollapsedItem resolveItemForNode(
      AccessibilityNodeInfoCompat node, List<CollapsedItem> items) {
    if (items.isEmpty()) {
      return null;
    }
    if (items.size() == 1) {
      return items.get(0);
    }
    for (CollapsedItem item : items) {
      if (node.equals(item.representative())) {
        return item;
      }
    }
    for (CollapsedItem item : items) {
      if (item.ownsNode(node)) {
        return item;
      }
    }
    return items.get(0);
  }

  private static List<CollapsedItem> matchAllCached(
      CollapseScript script,
      AccessibilityNodeInfoCompat itemRoot,
      @Nullable Map<AccessibilityNodeInfoCompat, List<CollapsedItem>> passCache) {
    if (passCache != null) {
      List<CollapsedItem> cached = passCache.get(itemRoot);
      if (cached != null) {
        return cached;
      }
    }
    boolean useShortCache =
        passCache == null
            && Looper.myLooper() == Looper.getMainLooper();
    if (useShortCache) {
      long now = SystemClock.uptimeMillis();
      CachedMatch entry = shortCache.get(itemRoot);
      if (entry != null && now >= entry.uptimeMs && (now - entry.uptimeMs) <= SHORT_CACHE_TTL_MS) {
        Rect bounds = new Rect();
        itemRoot.getBoundsInScreen(bounds);
        if (entry.childCount == itemRoot.getChildCount() && entry.bounds.equals(bounds)) {
          return entry.items;
        }
      }
      List<CollapsedItem> computed = matchAll(script, itemRoot);
      Rect bounds = new Rect();
      itemRoot.getBoundsInScreen(bounds);
      shortCache.put(
          itemRoot, new CachedMatch(now, itemRoot.getChildCount(), bounds, computed));
      return computed;
    }
    List<CollapsedItem> computed = matchAll(script, itemRoot);
    if (passCache != null) {
      passCache.put(itemRoot, computed);
    }
    return computed;
  }

  /** Matches a node treated as a collection item root against its package's script. */
  static @Nullable CollapsedItem matchItemRoot(
      AccessibilityNodeInfoCompat itemRoot, Map<String, CollapseScript> scripts) {
    List<CollapsedItem> all = matchItemRootAll(itemRoot, scripts);
    return all.isEmpty() ? null : all.get(0);
  }

  /** Matches all collapsed sections for a collection item root (fresh, bypassing short cache). */
  static List<CollapsedItem> matchItemRootAll(
      AccessibilityNodeInfoCompat itemRoot, Map<String, CollapseScript> scripts) {
    if (itemRoot == null) {
      return Collections.emptyList();
    }
    CollapseScript script = scripts.get(packageName(itemRoot));
    return script == null ? Collections.emptyList() : matchAll(script, itemRoot);
  }

  static @Nullable CollapsedItem match(
      CollapseScript script, AccessibilityNodeInfoCompat itemRoot) {
    List<CollapsedItem> all = matchAll(script, itemRoot);
    return all.isEmpty() ? null : all.get(0);
  }

  static List<CollapsedItem> matchAll(
      CollapseScript script, AccessibilityNodeInfoCompat itemRoot) {
    if (itemRoot == null || !script.isCandidateRoot(itemRoot)) {
      return Collections.emptyList();
    }
    if (!script.packageName().contentEquals(packageName(itemRoot))) {
      return Collections.emptyList();
    }
    if (AccessibilityNodeInfoUtils.isSelfOrAncestorRoleWebView(itemRoot)) {
      return Collections.emptyList();
    }
    ItemScan scan = ItemScan.of(itemRoot);
    if (scan == null) {
      return Collections.emptyList();
    }
    if (script.pattern() == CollapseScript.Pattern.APP_TREE) {
      CollapsedItem item = script.resolveAppTree(scan);
      return item == null ? Collections.emptyList() : Collections.singletonList(item);
    }
    if (scan.hasEssentialDescendant()
        || (scan.hasSeekControlDescendant() && !script.allowsSeekControlDescendant())
        || scan.hasScrollableDescendant()) {
      return Collections.emptyList();
    }
    if (script.pattern() == CollapseScript.Pattern.SECTIONED_ROOT) {
      List<CollapsedItem> sections = matchSectionedRoot(script, itemRoot, scan);
      if (!sections.isEmpty()) {
        return sections;
      }
      CollapseScript fallback = script.fallbackScript();
      return fallback == null ? Collections.emptyList() : matchAll(fallback, itemRoot);
    }
    CollapsedItem item =
        switch (script.pattern()) {
          case PRIMARY_CHILD -> matchPrimaryChild(script, itemRoot, scan);
          case COMPOSITE_ROOT -> matchCompositeRoot(script, itemRoot, scan);
          case ROOT_MENU -> matchRootMenu(script, itemRoot);
          case COMPOSITE_TRAY -> matchCompositeTray(script, itemRoot, scan);
          case SECTIONED_ROOT, APP_TREE -> null;
        };
    if (item != null) {
      return Collections.singletonList(item);
    }
    CollapseScript fallback = script.fallbackScript();
    return fallback == null ? Collections.emptyList() : matchAll(fallback, itemRoot);
  }

  private static List<CollapsedItem> matchSectionedRoot(
      CollapseScript script, AccessibilityNodeInfoCompat itemRoot, ItemScan scan) {
    if (!itemRoot.isClickable() || !itemRoot.isFocusable()) {
      if (!script.allowsUnflaggedRepresentative()
          || !AccessibilityNodeInfoUtils.isTopLevelScrollItem(itemRoot)) {
        return Collections.emptyList();
      }
    }
    if (!TextUtils.isEmpty(ItemScan.spokenLabel(itemRoot))) {
      return Collections.emptyList();
    }
    List<Section> sections = script.resolveSections(scan);
    if (sections == null || sections.isEmpty()) {
      return Collections.emptyList();
    }
    List<ChildAction> clickActions = new ArrayList<>();
    for (AccessibilityNodeInfoCompat node : scan.clickables()) {
      CharSequence childLabel = actionLabel(script, node);
      if (TextUtils.isEmpty(childLabel)) {
        continue;
      }
      clickActions.add(new ChildAction(node, /* longClick= */ false, childLabel));
    }
    clickActions = dedupNestedSameLabel(clickActions);
    if (clickActions.size() > script.maxActions()) {
      return Collections.emptyList();
    }
    if (clickActions.isEmpty() && script.requiresActionsForSectionedRoot()) {
      return Collections.emptyList();
    }
    List<ChildAction> sharedActions =
        expandTray(
            script, retargetActions(script, scan, withLongClickTwins(script, scan, clickActions)));
    List<CollapsedItem> items = new ArrayList<>(sections.size());
    for (Section section : sections) {
      if (TextUtils.isEmpty(section.composedLabel)) {
        continue;
      }
      items.add(
          new CollapsedItem(
              itemRoot,
              section.representative,
              sharedActions,
              section.composedLabel,
              /* activationTarget= */ null,
              section.selectionTarget,
              script.pattern(),
              section.memberNodes));
    }
    return items;
  }

  private static @Nullable CollapsedItem matchPrimaryChild(
      CollapseScript script, AccessibilityNodeInfoCompat itemRoot, ItemScan scan) {
    long itemArea = area(itemRoot);
    if (itemArea <= 0) {
      return null;
    }
    AccessibilityNodeInfoCompat primary = null;
    for (AccessibilityNodeInfoCompat node : scan.clickables()) {
      if ((double) area(node) >= script.primaryMinAreaFraction() * itemArea
          && !TextUtils.isEmpty(ItemScan.spokenLabel(node))) {
        if (primary != null) {
          return null;
        }
        primary = node;
      }
    }
    if (primary == null) {
      return null;
    }
    List<ChildAction> clickActions = new ArrayList<>();
    for (AccessibilityNodeInfoCompat node : scan.clickables()) {
      if (node.equals(primary)) {
        continue;
      }
      if (AccessibilityNodeInfoUtils.hasAncestor(primary, node)) {
        return null;
      }
      if (TextUtils.isEmpty(ItemScan.spokenLabel(node))
          || (double) area(node) > script.auxMaxAreaFraction() * itemArea) {
        return null;
      }
      clickActions.add(
          new ChildAction(node, /* longClick= */ false, actionLabel(script, node)));
    }
    clickActions = dedupNestedSameLabel(clickActions);
    if (clickActions.isEmpty() || clickActions.size() > script.maxActions()) {
      return null;
    }
    return new CollapsedItem(
        itemRoot,
        primary,
        withLongClickTwins(script, scan, expandMenu(script, itemRoot, clickActions)),
        /* composedLabel= */ null,
        /* activationTarget= */ null,
        /* selectionTarget= */ null,
        script.pattern());
  }

  /**
   * Replaces the item's overflow-menu button with the catalog of its menu items, plus a trailing
   * fallback that opens the menu as usual. The action cap above counts real child buttons only;
   * the catalog is a fixed declaration, not scanned children. Expansion happens only when
   * exactly one child qualifies as the menu button — any doubt leaves the actions untouched.
   */
  private static List<ChildAction> expandMenu(
      CollapseScript script,
      AccessibilityNodeInfoCompat itemRoot,
      List<ChildAction> clickActions) {
    CollapseScript.MenuCatalog catalog = script.menuCatalog();
    if (catalog == null) {
      return clickActions;
    }
    int menuIndex = -1;
    for (int i = 0; i < clickActions.size(); i++) {
      if (script.isMenuButton(clickActions.get(i).node, itemRoot)) {
        if (menuIndex >= 0) {
          return clickActions;
        }
        menuIndex = i;
      }
    }
    if (menuIndex < 0) {
      return clickActions;
    }
    AccessibilityNodeInfoCompat menuButton = clickActions.get(menuIndex).node;
    List<ChildAction> expanded = new ArrayList<>();
    for (int i = 0; i < clickActions.size(); i++) {
      if (i != menuIndex) {
        expanded.add(clickActions.get(i));
        continue;
      }
      for (CollapseScript.MenuCatalog.Item item : catalog.items) {
        expanded.add(ChildAction.menuItem(menuButton, item, catalog));
      }
    }
    expanded.add(ChildAction.menuOpen(menuButton, catalog.openMenuLabelResId));
    return expanded;
  }

  private static @Nullable CollapsedItem matchCompositeRoot(
      CollapseScript script, AccessibilityNodeInfoCompat itemRoot, ItemScan scan) {
    boolean unflaggedRepresentative = false;
    if (!itemRoot.isClickable() || !itemRoot.isFocusable()) {
      // A script may opt in to a representative that carries no flags of its own. The only
      // thing that can still land focus on such a node is TalkBack's fallback focusability,
      // so the opt-in is honoured solely for its exact shape — a top-level scroll item.
      // That the item also speaks is proven below: without resolvable labelled fields and
      // a non-empty composed label there is no match.
      if (!script.allowsUnflaggedRepresentative()
          || !AccessibilityNodeInfoUtils.isTopLevelScrollItem(itemRoot)) {
        return null;
      }
      unflaggedRepresentative = true;
    }
    if (!TextUtils.isEmpty(ItemScan.spokenLabel(itemRoot))) {
      return null;
    }
    if (scan.clickables().size() < script.minCompositeClickables()) {
      return null;
    }
    List<Field> fields = script.resolveFields(scan);
    if (fields == null || fields.isEmpty()) {
      return null;
    }
    StringBuilder label = new StringBuilder();
    for (Field field : fields) {
      if (TextUtils.isEmpty(field.label)) {
        continue;
      }
      if (label.length() > 0) {
        label.append(CompositorUtils.getSeparator());
      }
      label.append(field.label);
    }
    if (label.length() == 0) {
      return null;
    }
    List<ChildAction> clickActions = new ArrayList<>();
    for (AccessibilityNodeInfoCompat node : scan.clickables()) {
      CharSequence childLabel = actionLabel(script, node);
      if (TextUtils.isEmpty(childLabel)) {
        // A clickable that neither speaks nor wraps labelled content (an empty container
        // in Facebook's comment header) is not an action; listing it would add a blank
        // entry to the Actions control and waste a slot under the cap.
        continue;
      }
      clickActions.add(new ChildAction(node, /* longClick= */ false, childLabel));
    }
    clickActions = dedupNestedSameLabel(clickActions);
    if (clickActions.isEmpty() || clickActions.size() > script.maxActions()) {
      return null;
    }
    AccessibilityNodeInfoCompat activationTarget = null;
    if (script.activation() == Activation.DESCENDANT_FIELD) {
      activationTarget = fieldNode(fields, script.activationFieldId());
      if (activationTarget == null) {
        return null;
      }
    } else if (unflaggedRepresentative && script.requiresActivationAnchor()) {
      // The representative cannot be clicked at all, so a double-tap goes to the nearest
      // clickable ancestor of the main content field — for Facebook, the shell wrapping
      // the body text. Without one there is nothing meaningful to activate: no match.
      AccessibilityNodeInfoCompat anchor = fieldNode(fields, script.activationAnchorFieldId());
      activationTarget = anchor == null ? null : closestClickable(anchor, itemRoot);
      if (activationTarget == null) {
        return null;
      }
    }
    return new CollapsedItem(
        itemRoot,
        itemRoot,
        expandTray(
            script, retargetActions(script, scan, withLongClickTwins(script, scan, clickActions))),
        label.toString(),
        activationTarget,
        fieldNode(fields, script.selectionFieldId()),
        script.pattern());
  }

  private static @Nullable CollapsedItem matchRootMenu(
      CollapseScript script, AccessibilityNodeInfoCompat itemRoot) {
    CollapseScript.MenuCatalog catalog = script.menuCatalog();
    if (catalog == null) {
      return null;
    }
    AccessibilityNodeInfoCompat target = script.menuItemTarget(itemRoot);
    if (target == null) {
      return null;
    }
    List<ChildAction> actions = new ArrayList<>();
    for (CollapseScript.MenuCatalog.Item item : catalog.items) {
      actions.add(ChildAction.menuItem(target, item, catalog));
    }
    return new CollapsedItem(
        itemRoot, target, actions, null, null, null, script.pattern());
  }

  private static @Nullable CollapsedItem matchCompositeTray(
      CollapseScript script, AccessibilityNodeInfoCompat itemRoot, ItemScan scan) {
    if (!itemRoot.isFocusable() || !TextUtils.isEmpty(ItemScan.spokenLabel(itemRoot))) {
      return null;
    }
    List<Field> fields = script.resolveFields(scan);
    CollapseScript.TrayCatalog catalog = script.trayCatalog();
    if (fields == null || fields.isEmpty() || catalog == null) {
      return null;
    }
    AccessibilityNodeInfoCompat body = fieldNode(fields, script.selectionFieldId());
    if (body == null || !body.isClickable() || !body.isLongClickable()) {
      return null;
    }
    StringBuilder label = new StringBuilder();
    for (Field field : fields) {
      if (TextUtils.isEmpty(field.label)) {
        return null;
      }
      if (label.length() > 0) {
        label.append(CompositorUtils.getSeparator());
      }
      label.append(field.label);
    }
    List<ChildAction> actions = new ArrayList<>();
    for (AccessibilityNodeInfoCompat node : scan.clickables()) {
      if (node.equals(body)
          || AccessibilityNodeInfoUtils.hasAncestor(node, body)
          || script.isTrayCounterpart(node)) {
        continue;
      }
      CharSequence actionLabel = actionLabel(script, node);
      if (!TextUtils.isEmpty(actionLabel)) {
        actions.add(new ChildAction(node, false, actionLabel));
      }
    }
    actions = dedupNestedSameLabel(actions);
    for (CollapseScript.TrayCatalog.Entry entry : catalog.entries) {
      actions.add(
          ChildAction.trayItem(
              body,
              entry.labelVi,
              entry.targetLabels,
              entry.restoreFocusOnClose,
              catalog.signatureText));
    }
    if (actions.size() > script.maxActions()) {
      return null;
    }
    return new CollapsedItem(
        itemRoot, itemRoot, actions, label.toString(), body, body, script.pattern());
  }

  /**
   * Replaces the scanned actions an item's action tray duplicates with the tray's full
   * declared contents, in tray order, at the position of the first replaced action. The
   * action cap above counts real child buttons only; the tray set is a fixed declaration,
   * not scanned children. Expansion happens only when at least one scanned action is
   * absorbed; any other shape leaves the actions untouched. The tray is offered under the
   * label set of the language the absorbed actions were read in — the live item is the
   * ground truth for the app's current language.
   */
  private static List<ChildAction> expandTray(CollapseScript script, List<ChildAction> actions) {
    CollapseScript.TrayCatalog catalog = script.trayCatalog();
    if (catalog == null) {
      return actions;
    }
    List<ChildAction> kept = new ArrayList<>();
    int insertAt = -1;
    AccessibilityNodeInfoCompat backing = null;
    Boolean vietnamese = null;
    for (ChildAction action : actions) {
      CollapseScript.TrayCatalog.Entry absorbed =
          action.kind == ChildAction.Kind.CLICK ? absorbingEntry(catalog, action.label) : null;
      if (absorbed == null) {
        kept.add(action);
        continue;
      }
      if (insertAt < 0) {
        insertAt = kept.size();
        backing = action.node;
      }
      if (vietnamese == null) {
        String label = action.label.toString().trim();
        if (label.equals(absorbed.labelVi)) {
          vietnamese = true;
        } else if (label.equals(absorbed.labelEn)) {
          vietnamese = false;
        }
      }
    }
    if (insertAt < 0) {
      return actions;
    }
    boolean vi = vietnamese != null ? vietnamese : "vi".equals(Locale.getDefault().getLanguage());
    List<ChildAction> trayActions = new ArrayList<>();
    for (CollapseScript.TrayCatalog.Entry entry : catalog.entries) {
      trayActions.add(
          ChildAction.trayItem(
              backing,
              vi ? entry.labelVi : entry.labelEn,
              new String[] {entry.labelVi, entry.labelEn},
              entry.restoreFocusOnClose));
    }
    kept.addAll(insertAt, trayActions);
    return kept;
  }

  /** The catalog entry whose scanned counterpart carries this label, or null if none does. */
  private static CollapseScript.TrayCatalog.@Nullable Entry absorbingEntry(
      CollapseScript.TrayCatalog catalog, CharSequence label) {
    if (label == null) {
      return null;
    }
    String trimmed = label.toString().trim();
    for (CollapseScript.TrayCatalog.Entry entry : catalog.entries) {
      if (entry.absorbsScanned
          && (trimmed.equals(entry.labelVi) || trimmed.equals(entry.labelEn))) {
        return entry;
      }
    }
    return null;
  }

  /** The node itself if clickable, else its nearest clickable ancestor up to the item root. */
  private static @Nullable AccessibilityNodeInfoCompat closestClickable(
      AccessibilityNodeInfoCompat node, AccessibilityNodeInfoCompat itemRoot) {
    for (AccessibilityNodeInfoCompat current = node;
        current != null;
        current = current.getParent()) {
      if (current.isClickable()) {
        return current;
      }
      if (current.equals(itemRoot)) {
        return null;
      }
    }
    return null;
  }

  private static List<ChildAction> withLongClickTwins(
      CollapseScript script, ItemScan scan, List<ChildAction> clickActions) {
    List<ChildAction> actions = new ArrayList<>();
    for (ChildAction action : clickActions) {
      actions.add(action);
      if (action.kind == ChildAction.Kind.CLICK && script.longClickTwin(action.node, scan)) {
        actions.add(new ChildAction(action.node, /* longClick= */ true, action.label));
      }
    }
    return actions;
  }

  /**
   * Points each action at the node its script names for it. This runs last: labels and
   * long-click twins are settled from the scanned children first, so a retargeted action
   * keeps the name and the twin its original child earned — only the node the press lands
   * on changes.
   */
  private static List<ChildAction> retargetActions(
      CollapseScript script, ItemScan scan, List<ChildAction> actions) {
    List<ChildAction> retargeted = new ArrayList<>();
    for (ChildAction action : actions) {
      AccessibilityNodeInfoCompat target = script.actionTargetNode(action.node, scan);
      retargeted.add(
          target == null || target.equals(action.node)
              ? action
              : new ChildAction(target, action.longClick, action.label));
    }
    return retargeted;
  }

  private static List<ChildAction> dedupNestedSameLabel(List<ChildAction> actions) {
    List<ChildAction> kept = new ArrayList<>();
    for (ChildAction candidate : actions) {
      boolean duplicate = false;
      for (ChildAction earlier : kept) {
        if (TextUtils.equals(earlier.label, candidate.label)
            && AccessibilityNodeInfoUtils.hasAncestor(candidate.node, earlier.node)) {
          duplicate = true;
          break;
        }
      }
      if (!duplicate) {
        kept.add(candidate);
      }
    }
    return kept;
  }

  private static CharSequence actionLabel(
      CollapseScript script, AccessibilityNodeInfoCompat node) {
    return script.actionLabel(node, ItemScan.spokenLabel(node));
  }

  private static @Nullable AccessibilityNodeInfoCompat fieldNode(
      List<Field> fields, @Nullable String fieldId) {
    if (fieldId == null) {
      return null;
    }
    for (Field field : fields) {
      if (field.id.equals(fieldId)) {
        return field.node;
      }
    }
    return null;
  }

  static boolean isCollectionItem(AccessibilityNodeInfoCompat node) {
    if (node.getCollectionItemInfo() != null) {
      return true;
    }
    AccessibilityNodeInfoCompat parent = node.getParent();
    if (parent == null) {
      return false;
    }
    int parentRole = Role.getRole(parent);
    return parent.getCollectionInfo() != null
        || parentRole == Role.ROLE_LIST
        || parentRole == Role.ROLE_GRID;
  }

  private static long area(AccessibilityNodeInfoCompat node) {
    Rect bounds = new Rect();
    node.getBoundsInScreen(bounds);
    return (long) bounds.width() * bounds.height();
  }

  private static String packageName(AccessibilityNodeInfoCompat node) {
    CharSequence packageName = node.getPackageName();
    return packageName == null ? "" : packageName.toString();
  }
}

