package com.google.android.accessibility.talkback.preference.base;

import android.content.Context;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.view.View;
import android.view.ViewGroup;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;
import androidx.preference.PreferenceScreen;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.preference.PreferencesActivityUtils;
import com.google.android.accessibility.talkback.gesture.CustomMenus;
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.function.IntConsumer;

public final class CustomMenuEditorFragment extends TalkbackBaseFragment {
  public static final String ARG_MENU_ID = "menu_id";
  private String menuId;

  @Override
  public CharSequence getTitle() {
    CustomMenus.Menu menu = CustomMenus.find(requireContext(), menuId);
    return menu == null ? getText(R.string.custom_menus_title) : menu.name;
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    getPreferenceManager().setStorageDeviceProtected();
    menuId = getArguments() == null ? "" : getArguments().getString(ARG_MENU_ID, "");
    setPreferenceScreen(getPreferenceManager().createPreferenceScreen(requireContext()));
    refresh();
  }

  private void refresh() {
    Context context = requireContext();
    CustomMenus.Menu menu = CustomMenus.find(context, menuId);
    PreferenceScreen screen = getPreferenceScreen();
    screen.removeAll();
    if (menu == null) return;
    int total = menu.items.size();
    for (int i = 0; i < total; i++) {
      CustomMenus.Item item = menu.items.get(i);
      int index = i;
      Preference row = new ActionablePreference(context, () -> {
        List<PreferenceCustomActions.Entry> actions = new ArrayList<>();
        if (index > 0) {
          actions.add(new PreferenceCustomActions.Entry(
              getString(R.string.custom_menu_move_up),
              () -> {
                CustomMenus.moveItem(context, menuId, index, -1);
                refresh();
                return kotlin.Unit.INSTANCE;
              }));
        }
        if (index < total - 1) {
          actions.add(new PreferenceCustomActions.Entry(
              getString(R.string.custom_menu_move_down),
              () -> {
                CustomMenus.moveItem(context, menuId, index, 1);
                refresh();
                return kotlin.Unit.INSTANCE;
              }));
        }
        actions.add(new PreferenceCustomActions.Entry(
            getString(R.string.menu_replace_item),
            () -> {
              chooseAction(index);
              return kotlin.Unit.INSTANCE;
            }));
        actions.add(new PreferenceCustomActions.Entry(
            getString(R.string.custom_menu_remove_item),
            () -> {
              CustomMenus.removeItem(context, menuId, index);
              refresh();
              return kotlin.Unit.INSTANCE;
            }));
        return actions;
      });
      row.setTitle(item.label);
      row.setKey("custom_menu_item_" + i);
      row.setOnPreferenceClickListener(
          preference -> {
            itemOptions(index);
            return true;
          });
      screen.addPreference(row);
    }
    Preference add = new Preference(context);
    add.setTitle(R.string.custom_menu_add_action);
    add.setOnPreferenceClickListener(preference -> {
      chooseAction(-1);
      return true;
    });
    screen.addPreference(CreateNewShortcut.mark(add));

    Preference rename = new Preference(context);
    rename.setTitle(R.string.custom_menu_rename);
    rename.setOnPreferenceClickListener(preference -> {
      rename();
      return true;
    });
    screen.addPreference(rename);

    Preference remove = new Preference(context);
    remove.setTitle(R.string.custom_menu_delete);
    remove.setOnPreferenceClickListener(preference -> {
      confirmDelete();
      return true;
    });
    screen.addPreference(remove);
  }

  private void chooseAction(int index) {
    Context context = requireContext();
    CustomMenus.Menu menu = CustomMenus.find(context, menuId);
    if (menu == null || index >= menu.items.size()) return;
    String expected = index < 0 ? "" : menu.items.get(index).value;
    HashSet<String> used = new HashSet<>();
    if (index >= 0) for (CustomMenus.Item item : menu.items) used.add(item.value);
    GestureListPreference picker = new GestureListPreference(context, null);
    List<GestureListPreference.ActionItem> actions = new ArrayList<>();
    for (GestureListPreference.ActionItem item : picker.getActionItems()) {
      if (item.viewType == GestureListPreference.TYPE_ACTION_ITEM
          && !item.value.isEmpty()
          && !item.value.equals(getString(R.string.shortcut_value_unassigned))
          && !CustomMenus.isMenuAction(item.value) && (index < 0 || used.add(item.value))) {
        actions.add(item);
      }
    }
    List<String> titles = new ArrayList<>();
    for (GestureListPreference.ActionItem action : actions) titles.add(action.text);
    showPicker(context, index < 0 ? R.string.custom_menu_add_action : R.string.menu_replace_item,
        titles, position -> {
          if (!isAdded()) return;
          GestureListPreference.ActionItem choice = actions.get(position);
          if (index < 0) {
            if (CustomMenus.addItem(context, menuId, choice.text, choice.value)) refresh();
          } else if (CustomMenus.replaceItem(context, menuId, index, expected, choice.text, choice.value)) {
            refresh();
            androidx.recyclerview.widget.RecyclerView rows = getListView();
            rows.post(() -> {
              rows.scrollToPosition(index);
              rows.postOnAnimation(() -> {
                androidx.recyclerview.widget.RecyclerView.ViewHolder holder =
                    rows.findViewHolderForAdapterPosition(index);
                if (holder != null) holder.itemView.performAccessibilityAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
              });
            });
          }
        });
  }

  static void showPicker(Context context, int title, List<String> titles, IntConsumer select) {
    if (titles.isEmpty()) {
      new AlertDialog.Builder(context).setTitle(title).setMessage(R.string.menu_replace_empty)
          .setPositiveButton(android.R.string.ok, null).show();
      return;
    }
    List<Integer> visible = new ArrayList<>();
    ArrayAdapter<String> adapter = new ArrayAdapter<>(context, android.R.layout.simple_list_item_1);
    for (int i = 0; i < titles.size(); i++) {
      visible.add(i);
      adapter.add(titles.get(i));
    }
    LinearLayout content = new LinearLayout(context);
    content.setOrientation(LinearLayout.VERTICAL);
    content.setFocusableInTouchMode(true);
    content.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    AccessibleSearchBar search = new AccessibleSearchBar(context);
    search.setHint(context.getString(R.string.gesture_search_actions));
    TextView empty = new TextView(context);
    empty.setText(R.string.command_search_empty);
    empty.setVisibility(View.GONE);
    ListView list = new ListView(context);
    list.setAdapter(adapter);
    list.setEmptyView(empty);
    content.addView(search);
    content.addView(empty);
    content.addView(list, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    AlertDialog dialog = new AlertDialog.Builder(context)
        .setTitle(title)
        .setView(content)
        .setNegativeButton(android.R.string.cancel, null)
        .create();
    list.setOnItemClickListener((parent, view, position, id) -> {
      int selected = visible.get(position);
      dialog.dismiss();
      select.accept(selected);
    });
    search.setListener(new AccessibleSearchBar.Listener() {
      @Override
      public void onQuerySubmitted(String query) {
        search.dismissKeyboard();
      }

      @Override
      public void onQueryChanged(String query) {
        List<Integer> nextVisible = new ArrayList<>();
        for (int i = 0; i < titles.size(); i++) {
          if (SearchMatcher.matches(query, titles.get(i))) {
            nextVisible.add(i);
          }
        }
        if (nextVisible.equals(visible)) {
          return;
        }
        visible.clear();
        visible.addAll(nextVisible);
        adapter.setNotifyOnChange(false);
        adapter.clear();
        for (int idx : nextVisible) {
          adapter.add(titles.get(idx));
        }
        adapter.notifyDataSetChanged();
      }
    });
    dialog.setOnShowListener(shown -> {
      search.clearFocus();
      content.requestFocus();
    });
    dialog.show();
    dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
        (int) (context.getResources().getDisplayMetrics().heightPixels * 0.8f));
  }

  private void itemOptions(int index) {
    Context context = requireContext();
    CustomMenus.Menu menu = CustomMenus.find(context, menuId);
    if (menu == null || index < 0 || index >= menu.items.size()) return;
    CharSequence[] options = {
      getString(R.string.custom_menu_move_up),
      getString(R.string.custom_menu_move_down),
      getString(R.string.menu_replace_item),
      getString(R.string.custom_menu_remove_item)
    };
    new AlertDialog.Builder(context)
        .setTitle(menu.items.get(index).label)
        .setItems(options, (dialog, option) -> {
          if (option == 0) {
            CustomMenus.moveItem(context, menuId, index, -1);
            PreferencesActivityUtils.announceText(R.string.custom_menu_move_up, context);
          }
          if (option == 1) {
            CustomMenus.moveItem(context, menuId, index, 1);
            PreferencesActivityUtils.announceText(R.string.custom_menu_move_down, context);
          }
          if (option == 2) { chooseAction(index); return; }
          if (option == 3) {
            CustomMenus.removeItem(context, menuId, index);
            PreferencesActivityUtils.announceText(R.string.granular_editing_deleted, context);
          }
          refresh();
        })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void rename() {
    Context context = requireContext();
    CustomMenus.Menu menu = CustomMenus.find(context, menuId);
    if (menu == null) return;
    KeyboardSafeEditText field = new KeyboardSafeEditText(context);
    field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
    field.setSingleLine(true);
    field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(60)});
    field.setText(menu.name);
    field.setSelection(field.length());
    AlertDialog dialog = new AlertDialog.Builder(context)
        .setTitle(R.string.custom_menu_rename)
        .setView(field)
        .setPositiveButton(android.R.string.ok, null)
        .setNegativeButton(android.R.string.cancel, null)
        .create();
    dialog.setOnShowListener(shown ->
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
          String name = field.getText().toString().trim();
          if (name.isEmpty()) {
            field.setError(getString(R.string.custom_menu_name_required));
            return;
          }
          if (CustomMenus.nameTaken(context, menuId, name)) {
            field.setError(getString(R.string.custom_menu_name_taken));
            return;
          }
          if (CustomMenus.rename(context, menuId, name)) {
            PreferencesActivityUtils.announceText(R.string.notification_saved, context);
            dialog.dismiss();
            refresh();
          }
        }));
    dialog.show();
  }

  private void confirmDelete() {
    new AlertDialog.Builder(requireContext())
        .setTitle(R.string.custom_menu_delete)
        .setMessage(R.string.custom_menu_delete_confirm)
        .setPositiveButton(android.R.string.ok, (dialog, which) -> {
          Context ctx = requireContext();
          CustomMenus.delete(ctx, menuId);
          PreferencesActivityUtils.announceText(R.string.granular_editing_deleted, ctx);
          requireActivity().getOnBackPressedDispatcher().onBackPressed();
        })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }
}
