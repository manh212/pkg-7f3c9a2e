/*
 * Copyright 2026 Meridian contributors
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

import androidx.annotation.StringRes;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import java.util.List;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * One app's declaration for collapsing the child buttons of its list items into the Actions
 * reading control. A script is pure declaration plus structure predicates for its own app; the
 * shared engine in {@link CollapseEngine} applies it. An app with no script is never touched.
 */
public abstract class CollapseScript {

  /** Which representative strategy the script uses. */
  public enum Pattern {
    /** The item has one primary child button that already speaks for the whole item. */
    PRIMARY_CHILD,
    /** The item root itself is the stop; its spoken label is composed from content fields. */
    COMPOSITE_ROOT,
    ROOT_MENU,
    COMPOSITE_TRAY,
    /**
     * One item root is split into multiple focusable sections (e.g. per-heading sections of a
     * ChatGPT reply), each with its own representative and composed label while sharing the
     * item's full set of child actions.
     */
    SECTIONED_ROOT,
    APP_TREE
  }

  /** Where a double-tap on the representative goes. */
  public enum Activation {
    ROOT_CLICK,
    DESCENDANT_FIELD
  }

  /**
   * A declaration that one child button of an item opens an overflow menu whose items should be
   * offered directly as synthesized actions, in place of the button itself. For a plain item the
   * label resource doubles as the match key: at activation time the menu is opened and the row
   * whose live label equals the resolved label is clicked, so the string must match the app's
   * own menu label in every shipped locale. A state-dependent (toggle) item is worded by the
   * app according to the item's current state, so no single resolved label can serve as the key;
   * it is offered under a neutral label instead and matched by its recorded state variants and
   * their stable cores, as declared on {@link Item}.
   */
  public static final class MenuCatalog {

    /** One item of the catalog, in the order the app's menu shows them. */
    public static final class Item {
      /** Label resource the item is offered under. */
      public final @StringRes int labelResId;

      /**
       * Toggle items only: the full live labels the item may carry, across its states and the
       * recorded locales, in the app's own wording. A live label equal to one of these (ignoring
       * case and whitespace runs) is a certain match. Null for a plain item.
       */
      public final @Nullable String[] stateVariants;

      /**
       * Toggle items only: the stable cores shared by every state variant — the part of the
       * wording the state prefix never touches, in the recorded locales. A live label carrying
       * one of these also matches; this is the general rule behind the recorded variants, so a
       * state wording nobody has recorded yet still matches. Null for a plain item.
       */
      public final @Nullable String[] stateCores;
      public final boolean restoreFocusOnClose;

      public Item(@StringRes int labelResId) {
        this(labelResId, /* stateVariants= */ null, /* stateCores= */ null);
      }

      public Item(
          @StringRes int labelResId,
          @Nullable String[] stateVariants,
          @Nullable String[] stateCores) {
        this(labelResId, stateVariants, stateCores, true);
      }

      public Item(
          @StringRes int labelResId,
          @Nullable String[] stateVariants,
          @Nullable String[] stateCores,
          boolean restoreFocusOnClose) {
        this.labelResId = labelResId;
        this.stateVariants = stateVariants;
        this.stateCores = stateCores;
        this.restoreFocusOnClose = restoreFocusOnClose;
      }

      public boolean isToggle() {
        return stateCores != null;
      }
    }

    /** The catalog's items, in the order the app's menu shows them. */
    public final Item[] items;
    /** View id of the label view inside one row of the app's open menu sheet. */
    public final String sheetItemLabelViewId;
    /** Label resource of the trailing fallback action that opens the menu as usual. */
    public final @StringRes int openMenuLabelResId;
    public final @Nullable String sheetContainerViewId;
    public final boolean longClick;

    public MenuCatalog(Item[] items, String sheetItemLabelViewId, @StringRes int openMenuLabelResId) {
      this(items, sheetItemLabelViewId, openMenuLabelResId, null, false);
    }

    public MenuCatalog(
        Item[] items,
        String sheetItemLabelViewId,
        @StringRes int openMenuLabelResId,
        @Nullable String sheetContainerViewId,
        boolean longClick) {
      this.items = items;
      this.sheetItemLabelViewId = sheetItemLabelViewId;
      this.openMenuLabelResId = openMenuLabelResId;
      this.sheetContainerViewId = sheetContainerViewId;
      this.longClick = longClick;
    }
  }

  /**
   * A declaration that an item's own action tray — the sheet the app opens on a long press —
   * should be offered directly as synthesized actions, in place of the scanned actions the
   * tray duplicates. Each entry is one button of the tray, in the tray's own order, named by
   * the tray's own recorded labels in each language the tray is recorded in. An entry whose
   * in-item counterpart the scan already carries is marked as absorbing: the scanned action
   * (and its long-click twin) is removed and the tray set takes its place in the list, under
   * the label set of the language the absorbed labels were read in.
   */
  public static final class TrayCatalog {

    /** One button of the tray, in the order the tray shows them. */
    public static final class Entry {
      /** The button's label in the tray's Vietnamese wording (the recorded ground truth). */
      public final String labelVi;
      /** The button's label in the tray's English wording. */
      public final String labelEn;
      /**
       * Whether the tray sequence restores focus to the item when the tray closes. Entries
       * whose whole result is the tray closing restore; entries that hand over to the app's
       * follow-up UI (a composer, a share or report flow, the item disappearing) do not.
       */
      public final boolean restoreFocusOnClose;
      /**
       * Whether a scanned action carrying this entry's label is the in-item counterpart the
       * tray set replaces: such actions are absorbed into the set, never duplicated by it.
       */
      public final boolean absorbsScanned;
      public final String[] targetLabels;

      public Entry(
          String labelVi, String labelEn, boolean restoreFocusOnClose, boolean absorbsScanned) {
        this(labelVi, labelEn, restoreFocusOnClose, absorbsScanned, new String[] {labelVi, labelEn});
      }

      public Entry(
          String labelVi,
          String labelEn,
          boolean restoreFocusOnClose,
          boolean absorbsScanned,
          String[] targetLabels) {
        this.labelVi = labelVi;
        this.labelEn = labelEn;
        this.restoreFocusOnClose = restoreFocusOnClose;
        this.absorbsScanned = absorbsScanned;
        this.targetLabels = targetLabels;
      }
    }

    /** The catalog's entries, in the order the app's tray shows them. */
    public final Entry[] entries;
    public final @Nullable String signatureText;

    public TrayCatalog(Entry[] entries) {
      this(entries, null);
    }

    public TrayCatalog(Entry[] entries, @Nullable String signatureText) {
      this.entries = entries;
      this.signatureText = signatureText;
    }
  }

  /** A named content field of a composite item, resolved against the item's subtree. */
  public static final class Field {
    public final String id;
    public final AccessibilityNodeInfoCompat node;
    public final CharSequence label;

    public Field(String id, AccessibilityNodeInfoCompat node, CharSequence label) {
      this.id = id;
      this.node = node;
      this.label = label;
    }
  }

  /** One focusable section inside a {@link Pattern#SECTIONED_ROOT} item. */
  public static final class Section {
    public final AccessibilityNodeInfoCompat representative;
    public final CharSequence composedLabel;
    public final @Nullable AccessibilityNodeInfoCompat selectionTarget;
    public final List<AccessibilityNodeInfoCompat> memberNodes;

    public Section(
        AccessibilityNodeInfoCompat representative,
        CharSequence composedLabel,
        @Nullable AccessibilityNodeInfoCompat selectionTarget,
        List<AccessibilityNodeInfoCompat> memberNodes) {
      this.representative = representative;
      this.composedLabel = composedLabel;
      this.selectionTarget = selectionTarget;
      this.memberNodes = memberNodes;
    }
  }

  private final String packageName;
  private final Pattern pattern;
  private final int maxActions;

  protected CollapseScript(String packageName, Pattern pattern, int maxActions) {
    this.packageName = packageName;
    this.pattern = pattern;
    this.maxActions = maxActions;
  }

  public final String packageName() {
    return packageName;
  }

  public final Pattern pattern() {
    return pattern;
  }

  /** Maximum number of synthesized click actions for one item; above it the item is untouched. */
  public final int maxActions() {
    return maxActions;
  }

  protected boolean isCandidateRoot(AccessibilityNodeInfoCompat node) {
    return CollapseEngine.isCollectionItem(node);
  }

  protected @Nullable CollapsedItem resolveAppTree(ItemScan scan) {
    return null;
  }

  /** Minimum fraction of the item's area the primary child must cover (pattern A). */
  public float primaryMinAreaFraction() {
    return 0.6f;
  }

  /** Maximum fraction of the item's area one secondary child may cover (pattern A). */
  public float auxMaxAreaFraction() {
    return 0.3f;
  }

  public Activation activation() {
    return Activation.ROOT_CLICK;
  }

  /** Field whose node receives the activation click when {@link #activation()} redirects. */
  public @Nullable String activationFieldId() {
    return null;
  }

  /** Field whose node text selection should target, or null to keep the default target. */
  public @Nullable String selectionFieldId() {
    return null;
  }

  /**
   * Whether a composite item root may be the representative without being clickable or
   * focusable itself. The engine only honours this for a root that is a top-level scroll
   * item — a direct child of a scrollable container, the shape TalkBack's own fallback
   * focusability covers — whose content fields resolve, and redirects its activation to
   * the field named by {@link #activationAnchorFieldId()}. Scripts that do not opt in keep
   * the strict rule that the root itself must be clickable and focusable.
   */
  public boolean allowsUnflaggedRepresentative() {
    return false;
  }

  public boolean requiresActivationAnchor() {
    return true;
  }

  /** Minimum number of clickable descendants required before a composite root collapses. */
  public int minCompositeClickables() {
    return 2;
  }

  /** Whether a SeekBar descendant is allowed inside a collapsed item for this script. */
  public boolean allowsSeekControlDescendant() {
    return false;
  }

  /**
   * Field anchoring activation when the representative is unflagged: a double-tap clicks
   * the field node's nearest clickable ancestor inside the item (the wrapper that carries
   * the content on screen), because the representative itself cannot be clicked at all.
   */
  public @Nullable String activationAnchorFieldId() {
    return null;
  }

  /**
   * Resolves the ordered content fields of a composite item, or returns null when any required
   * field is missing (the item then stays untouched).
   */
  protected @Nullable List<Field> resolveFields(ItemScan scan) {
    return null;
  }

  /**
   * Resolves ordered focusable sections for a {@link Pattern#SECTIONED_ROOT} item, or returns
   * null to leave the item untouched.
   */
  protected @Nullable List<Section> resolveSections(ItemScan scan) {
    return null;
  }

  /**
   * Whether a {@link Pattern#SECTIONED_ROOT} item requires at least one scanned child action to
   * collapse. Return {@code false} when partially scrolled items whose action bar is off-screen
   * should still group their content sections.
   */
  public boolean requiresActionsForSectionedRoot() {
    return true;
  }

  /** Lets a script adjust the spoken label of one synthesized action. */
  protected CharSequence actionLabel(
      AccessibilityNodeInfoCompat node, CharSequence spokenLabel) {
    return spokenLabel;
  }

  /**
   * Whether the action for this node also gets a synthesized long-click action (for child buttons
   * whose long-press carries meaning, such as opening a reaction picker).
   */
  protected boolean longClickTwin(AccessibilityNodeInfoCompat node, ItemScan scan) {
    return false;
  }

  /**
   * The node a synthesized action for {@code node} should target. The default is the node
   * itself. A script whose scanned child is only the accessibility face of an action block —
   * a button that exposes no click action of its own — can name the wrapper the press really
   * lands on instead. The engine consults this only after the action's label and long-click
   * twin have been settled from {@code node}, so retargeting never changes what an action is
   * called or whether it exists.
   */
  protected AccessibilityNodeInfoCompat actionTargetNode(
      AccessibilityNodeInfoCompat node, ItemScan scan) {
    return node;
  }

  /** The overflow-menu expansion for items matched by this script, or null for none. */
  public @Nullable MenuCatalog menuCatalog() {
    return null;
  }

  public boolean isMenuItemRoot(AccessibilityNodeInfoCompat node) {
    return false;
  }

  /**
   * For {@link Pattern#ROOT_MENU}: returns the focusable/long-clickable node inside {@code
   * itemRoot} that owns the menu (e.g. a chat message bubble or call card nested inside a
   * RecyclerView row wrapper), or {@code itemRoot} itself by default.
   */
  public @Nullable AccessibilityNodeInfoCompat menuItemTarget(
      AccessibilityNodeInfoCompat itemRoot) {
    return isMenuItemRoot(itemRoot) ? itemRoot : null;
  }

  public @Nullable CollapseScript fallbackScript() {
    return null;
  }

  protected boolean isTrayCounterpart(AccessibilityNodeInfoCompat node) {
    return false;
  }

  /** The action-tray expansion for items matched by this script, or null for none. */
  public @Nullable TrayCatalog trayCatalog() {
    return null;
  }

  /**
   * Whether a clickable child of the item is the overflow-menu button named by {@link
   * #menuCatalog()}. The engine expands the button into the catalog only when exactly one child
   * of an item qualifies; any other count leaves the item's actions untouched.
   */
  public boolean isMenuButton(
      AccessibilityNodeInfoCompat node, AccessibilityNodeInfoCompat itemRoot) {
    return false;
  }
}

