package com.google.android.accessibility.talkback.preference.base;

import android.content.Context;
import android.os.Bundle;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.CheckBoxPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;
import androidx.preference.PreferenceViewHolder;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.selector.SelectorGroupManager;
import com.google.android.accessibility.talkback.selector.SelectorGroupManager.Group;
import com.google.android.accessibility.talkback.selector.SelectorGroupManager.ItemInfo;
import java.util.ArrayList;
import java.util.List;

public final class SelectorGroupItemsFragment extends TalkbackBaseFragment {
  private static final String KEY_SELECT_ALL = "sgm_select_all_toggle";
  private static final String KEY_PRESENT = "sgm_present";
  private static final String KEY_AVAILABLE = "sgm_available";
  private static final String KEY_NO_AVAILABLE = "sgm_no_available";
  private static final String PREFIX_CURRENT = "sgm_current_";
  private static final String PREFIX_AVAILABLE = "sgm_available_";

  private String groupId;
  private Preference selectAllToggle;
  private PreferenceCategory present;
  private PreferenceCategory notIncluded;
  private List<String> displayedItems = new ArrayList<>();

  @Override
  public CharSequence getTitle() {
    return getText(R.string.sgm_edit_items);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    groupId =
        getArguments() == null ? "" : getArguments().getString(SelectorGroupScreenUi.GROUP_ID, "");
    setPreferenceScreen(getPreferenceManager().createPreferenceScreen(requireContext()));
    refresh();
  }

  @Override
  public void onResume() {
    super.onResume();
    Group group = currentGroup();
    if (group == null) {
      requireView().post(
          () -> {
            if (isAdded()) {
              getParentFragmentManager().popBackStack();
            }
          });
    } else if (selectAllToggle == null || !group.items.equals(displayedItems)) {
      refresh();
    }
  }

  private Group currentGroup() {
    for (Group group : SelectorGroupManager.getGroups(requireContext())) {
      if (group.id.equals(groupId)) {
        return group;
      }
    }
    return null;
  }

  private void refresh() {
    Context context = requireContext();
    PreferenceScreen screen = getPreferenceScreen();
    screen.removeAll();
    Group group = currentGroup();
    if (group == null) {
      selectAllToggle = null;
      present = null;
      notIncluded = null;
      displayedItems = new ArrayList<>();
      return;
    }
    List<ItemInfo> available = SelectorGroupManager.availableItems(context);

    selectAllToggle = new Preference(context);
    selectAllToggle.setKey(KEY_SELECT_ALL);
    selectAllToggle.setPersistent(false);
    selectAllToggle.setIconSpaceReserved(false);
    selectAllToggle.setOrder(0);
    selectAllToggle.setOnPreferenceClickListener(
        preference -> {
          Group latest = currentGroup();
          if (latest != null) {
            toggleGroupSelectAll(
                latest.items.size() > 1, SelectorGroupManager.availableItems(requireContext()));
          }
          return true;
        });
    screen.addPreference(selectAllToggle);

    present = new PreferenceCategory(context);
    present.setKey(KEY_PRESENT);
    present.setTitle(R.string.sgm_present);
    present.setOrder(1);
    screen.addPreference(present);

    notIncluded = new PreferenceCategory(context);
    notIncluded.setKey(KEY_AVAILABLE);
    notIncluded.setTitle(R.string.sgm_available);
    notIncluded.setOrder(2);
    screen.addPreference(notIncluded);

    populateCategories(context, group, available);
  }

  private void populateCategories(Context context, Group group, List<ItemInfo> available) {
    present.removeAll();
    notIncluded.removeAll();
    updateSelectAllTitle(group.items.size());
    for (int index = 0; index < group.items.size(); index++) {
      String itemId = group.items.get(index);
      present.addPreference(createCurrentRow(context, itemId, titleFor(available, itemId), index));
    }
    int count = 0;
    for (int i = 0; i < available.size(); i++) {
      ItemInfo item = available.get(i);
      if (group.items.contains(item.id)) {
        continue;
      }
      count++;
      notIncluded.addPreference(createAvailableRow(context, item, i));
    }
    if (count == 0) {
      addEmptyAvailablePlaceholder(context);
    }
    displayedItems = new ArrayList<>(group.items);
  }

  private void updateSelectAllTitle(int currentCount) {
    if (selectAllToggle != null) {
      selectAllToggle.setTitle(
          currentCount > 1 ? R.string.item_list_deselect_all : R.string.item_list_select_all);
    }
  }

  private void addEmptyAvailablePlaceholder(Context context) {
    if (notIncluded.findPreference(KEY_NO_AVAILABLE) != null) {
      return;
    }
    Preference empty = new Preference(context);
    empty.setKey(KEY_NO_AVAILABLE);
    empty.setTitle(R.string.sgm_no_available);
    empty.setSelectable(false);
    empty.setOrder(Integer.MAX_VALUE);
    notIncluded.addPreference(empty);
  }

  private CheckBoxPreference createCurrentRow(
      Context context, String itemId, String title, int order) {
    CheckBoxPreference row =
        new CheckBoxPreference(context) {
          @Override
          public void onBindViewHolder(PreferenceViewHolder holder) {
            super.onBindViewHolder(holder);
            Group group = currentGroup();
            int itemIndex = group == null ? -1 : group.items.indexOf(itemId);
            int totalItems = group == null ? 0 : group.items.size();
            List<PreferenceCustomActions.Entry> actions = new ArrayList<>();
            if (itemIndex > 0) {
              actions.add(
                  new PreferenceCustomActions.Entry(
                      getString(R.string.sgm_move_up),
                      () -> {
                        moveItem(itemId, -1, title);
                        return kotlin.Unit.INSTANCE;
                      }));
            }
            if (itemIndex >= 0 && itemIndex < totalItems - 1) {
              actions.add(
                  new PreferenceCustomActions.Entry(
                      getString(R.string.sgm_move_down),
                      () -> {
                        moveItem(itemId, 1, title);
                        return kotlin.Unit.INSTANCE;
                      }));
            }
            actions.add(
                new PreferenceCustomActions.Entry(
                    getString(R.string.sgm_remove_item),
                    () -> {
                      removeItem(itemId, title, Math.max(0, itemIndex));
                      return kotlin.Unit.INSTANCE;
                    }));
            PreferenceCustomActions.INSTANCE.bind(holder.itemView, getTitle(), actions);
          }
        };
    row.setKey(PREFIX_CURRENT + itemId);
    row.setPersistent(false);
    row.setIconSpaceReserved(false);
    row.setChecked(true);
    row.setTitle(title);
    row.setOrder(order);
    row.setOnPreferenceChangeListener(
        (preference, newValue) -> {
          Group group = currentGroup();
          int currentIndex = group == null ? 0 : Math.max(0, group.items.indexOf(itemId));
          removeItem(itemId, title, currentIndex);
          return false;
        });
    return row;
  }

  private CheckBoxPreference createAvailableRow(Context context, ItemInfo item, int order) {
    CheckBoxPreference row = new CheckBoxPreference(context);
    row.setKey(PREFIX_AVAILABLE + item.id);
    row.setPersistent(false);
    row.setChecked(false);
    row.setTitle(item.title);
    row.setIconSpaceReserved(false);
    row.setOrder(order);
    row.setOnPreferenceChangeListener(
        (preference, newValue) -> {
          addItemInPlace(item, row);
          return false;
        });
    return row;
  }

  private void addItemInPlace(ItemInfo item, Preference row) {
    if (!SelectorGroupManager.addItem(requireContext(), groupId, item.id)) {
      showMessage(R.string.sgm_save_failed);
      return;
    }
    Group after = currentGroup();
    if (after == null || present == null || notIncluded == null) {
      refresh();
      return;
    }
    int oldIndex = indexOfPreference(notIncluded, row);
    notIncluded.removePreference(row);
    int newOrder = after.items.indexOf(item.id);
    present.addPreference(
        createCurrentRow(
            requireContext(),
            item.id,
            item.title.toString(),
            newOrder >= 0 ? newOrder : present.getPreferenceCount()));
    updateSelectAllTitle(after.items.size());
    displayedItems = new ArrayList<>(after.items);

    String focusKey;
    if (notIncluded.getPreferenceCount() > 0) {
      int targetIndex =
          oldIndex >= 0
              ? Math.min(oldIndex, notIncluded.getPreferenceCount() - 1)
              : 0;
      Preference nextAvailable = notIncluded.getPreference(targetIndex);
      focusKey = nextAvailable.getKey();
    } else {
      addEmptyAvailablePlaceholder(requireContext());
      focusKey = KEY_AVAILABLE;
    }
    SelectorGroupScreenUi.focus(this, focusKey, getString(R.string.sgm_added, item.title));
  }

  private static int indexOfPreference(PreferenceCategory category, Preference target) {
    for (int i = 0; i < category.getPreferenceCount(); i++) {
      if (category.getPreference(i) == target) {
        return i;
      }
    }
    return -1;
  }

  private void showItemActions(String itemId) {
    Group group = currentGroup();
    if (group == null) {
      return;
    }
    List<ItemInfo> items = SelectorGroupManager.availableItems(requireContext());
    int index = group.items.indexOf(itemId);
    if (index < 0) {
      return;
    }
    String title = titleFor(items, itemId);
    ArrayList<String> labels = new ArrayList<>();
    ArrayList<Runnable> actions = new ArrayList<>();
    if (index > 0) {
      labels.add(getString(R.string.sgm_move_up));
      actions.add(() -> moveItem(itemId, -1, title));
    }
    if (index < group.items.size() - 1) {
      labels.add(getString(R.string.sgm_move_down));
      actions.add(() -> moveItem(itemId, 1, title));
    }
    labels.add(getString(R.string.sgm_remove_item));
    actions.add(() -> removeItem(itemId, title, index));

    new AlertDialog.Builder(requireContext())
        .setTitle(title)
        .setItems(labels.toArray(new String[0]), (dialog, which) -> actions.get(which).run())
        .setNegativeButton(R.string.sgm_cancel, null)
        .show();
  }

  private void moveItem(String itemId, int direction, String title) {
    if (!SelectorGroupManager.moveItem(requireContext(), groupId, itemId, direction)) {
      showMessage(R.string.sgm_save_failed);
      return;
    }
    Group group = currentGroup();
    if (group == null) {
      return;
    }
    int position = group.items.indexOf(itemId);
    if (present != null) {
      for (int i = 0; i < group.items.size(); i++) {
        Preference row = present.findPreference(PREFIX_CURRENT + group.items.get(i));
        if (row != null) {
          row.setOrder(i);
        }
      }
      displayedItems = new ArrayList<>(group.items);
    } else {
      refresh();
    }
    SelectorGroupScreenUi.focus(
        this,
        PREFIX_CURRENT + itemId,
        getString(R.string.sgm_moved, title, position + 1, group.items.size()));
  }

  private void removeItem(String itemId, String title, int oldPosition) {
    Group before = currentGroup();
    if (before == null) {
      return;
    }
    List<Group> groupsBefore = SelectorGroupManager.getGroups(requireContext());
    int groupPosition = 0;
    for (int index = 0; index < groupsBefore.size(); index++) {
      if (groupsBefore.get(index).id.equals(groupId)) {
        groupPosition = index;
        break;
      }
    }
    if (!SelectorGroupManager.removeItem(requireContext(), groupId, itemId)) {
      showMessage(
          SelectorGroupManager.getGroups(requireContext()).size() == 1
              ? R.string.sgm_minimum_group
              : R.string.sgm_minimum_enabled);
      return;
    }
    Group after = currentGroup();
    if (after == null) {
      Bundle result = new Bundle();
      List<Group> remaining = SelectorGroupManager.getGroups(requireContext());
      if (!remaining.isEmpty()) {
        result.putString(
            SelectorGroupScreenUi.FOCUS_ID,
            remaining.get(Math.min(groupPosition, remaining.size() - 1)).id);
      }
      result.putString(SelectorGroupScreenUi.MESSAGE, getString(R.string.sgm_removed, title));
      getParentFragmentManager().setFragmentResult(SelectorGroupScreenUi.RESULT, result);
      getParentFragmentManager().popBackStack();
      return;
    }
    if (present != null && notIncluded != null) {
      Preference removedRow = present.findPreference(PREFIX_CURRENT + itemId);
      if (removedRow != null) {
        present.removePreference(removedRow);
      }
      for (int i = 0; i < after.items.size(); i++) {
        Preference row = present.findPreference(PREFIX_CURRENT + after.items.get(i));
        if (row != null) {
          row.setOrder(i);
        }
      }
      Preference emptyPlaceholder = notIncluded.findPreference(KEY_NO_AVAILABLE);
      if (emptyPlaceholder != null) {
        notIncluded.removePreference(emptyPlaceholder);
      }
      List<ItemInfo> available = SelectorGroupManager.availableItems(requireContext());
      for (int i = 0; i < available.size(); i++) {
        ItemInfo item = available.get(i);
        if (item.id.equals(itemId)) {
          notIncluded.addPreference(createAvailableRow(requireContext(), item, i));
          break;
        }
      }
      updateSelectAllTitle(after.items.size());
      displayedItems = new ArrayList<>(after.items);
    } else {
      refresh();
    }
    String nextItem = after.items.get(Math.min(oldPosition, after.items.size() - 1));
    SelectorGroupScreenUi.focus(
        this, PREFIX_CURRENT + nextItem, getString(R.string.sgm_removed, title));
  }

  private void toggleGroupSelectAll(boolean deselect, List<ItemInfo> available) {
    Context context = requireContext();
    List<Group> all = SelectorGroupManager.getGroups(context);
    ArrayList<Group> updated = new ArrayList<>();
    for (Group g : all) {
      Group copy = g.copy();
      if (copy.id.equals(groupId)) {
        if (deselect && copy.items.size() > 1) {
          String keep = copy.items.get(0);
          copy.items.clear();
          copy.items.add(keep);
        } else if (!deselect) {
          for (ItemInfo item : available) {
            if (!copy.items.contains(item.id)) {
              copy.items.add(item.id);
            }
          }
        }
      }
      updated.add(copy);
    }
    if (!SelectorGroupManager.saveGroups(context, updated)) {
      showMessage(R.string.sgm_save_failed);
      return;
    }
    Group after = currentGroup();
    if (after != null && present != null && notIncluded != null) {
      populateCategories(context, after, available);
    } else {
      refresh();
    }
    SelectorGroupScreenUi.focus(
        this,
        KEY_SELECT_ALL,
        getString(deselect ? R.string.item_list_deselected_all : R.string.item_list_selected_all));
  }

  private String titleFor(List<ItemInfo> items, String itemId) {
    for (ItemInfo item : items) {
      if (item.id.equals(itemId)) {
        return item.title.toString();
      }
    }
    return itemId;
  }

  private void showMessage(int resourceId) {
    Toast.makeText(requireContext(), resourceId, Toast.LENGTH_SHORT).show();
  }
}
