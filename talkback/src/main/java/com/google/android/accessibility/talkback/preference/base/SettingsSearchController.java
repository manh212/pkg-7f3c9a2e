package com.google.android.accessibility.talkback.preference.base;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import androidx.preference.Preference;
import androidx.preference.PreferenceScreen;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SettingsSearchController {
  private final TalkBackPreferenceFragment fragment;
  private final PreferenceScreen original;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final SettingsSearchIndex.Builder builder;
  private final PreferenceScreen results;
  private final Map<String, Preference> activeRows = new LinkedHashMap<>();
  private Preference statusRow;
  private List<SettingsSearchIndex.Entry> entries = new ArrayList<>();
  private List<SettingsSearchIndex.Entry> shownEntries;
  private boolean indexed;
  private boolean indexing;
  private boolean shownIndexed;
  private String query;
  private AccessibleSearchBar search;
  private boolean stopped;

  SettingsSearchController(TalkBackPreferenceFragment fragment, String query) {
    this.fragment = fragment;
    this.query = query;
    original = fragment.getPreferenceScreen();
    builder = new SettingsSearchIndex.Builder(fragment.requireContext());
    results = fragment.getPreferenceManager().createPreferenceScreen(fragment.requireContext());
  }

  View wrap(View preferences) {
    Context context = fragment.requireContext();
    LinearLayout layout = new LinearLayout(context);
    layout.setOrientation(LinearLayout.VERTICAL);
    search = new AccessibleSearchBar(context);
    search.setHint(context.getString(R.string.settings_search_title));
    search.setSaveFromParentEnabled(false);
    search.setQuery(query, false);
    search.clearFocus();
    search.setListener(
        new AccessibleSearchBar.Listener() {
          @Override
          public void onQuerySubmitted(String text) {
            dismissKeyboard();
          }

          @Override
          public void onQueryChanged(String text) {
            query = text;
            startIndexing();
            showResults();
          }
        });
    layout.addView(
        search,
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    layout.addView(
        preferences,
        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    startIndexing();
    showResults();
    return layout;
  }

  String query() {
    return query;
  }

  void stop() {
    stopped = true;
    search.setListener(null);
    handler.removeCallbacksAndMessages(null);
  }

  private void startIndexing() {
    if (stopped || indexed || indexing || SearchMatcher.normalize(query).isEmpty()) return;
    indexing = true;
    handler.post(this::indexNext);
  }

  private void indexNext() {
    if (stopped || !fragment.isAdded() || SearchMatcher.normalize(query).isEmpty()) {
      indexing = false;
      return;
    }
    boolean more = builder.step();
    entries = builder.entries();
    indexed = !more;
    showResults();
    if (more) {
      handler.post(this::indexNext);
    } else {
      indexing = false;
    }
  }

  private void showResults() {
    if (stopped) {
      return;
    }
    if (SearchMatcher.normalize(query).isEmpty()) {
      shownEntries = null;
      if (fragment.getPreferenceScreen() != original) {
        fragment.setPreferenceScreen(original);
      }
      return;
    }
    List<SettingsSearchIndex.Entry> matches = SettingsSearchIndex.search(entries, query);
    if (matches.equals(shownEntries) && shownIndexed == indexed) {
      return;
    }
    shownEntries = matches;
    shownIndexed = indexed;
    Context context = fragment.requireContext();

    Set<String> desiredIds = new HashSet<>(matches.size());
    for (SettingsSearchIndex.Entry entry : matches) {
      desiredIds.add(entryId(entry));
    }

    Iterator<Map.Entry<String, Preference>> it = activeRows.entrySet().iterator();
    while (it.hasNext()) {
      Map.Entry<String, Preference> existing = it.next();
      if (!desiredIds.contains(existing.getKey())) {
        results.removePreference(existing.getValue());
        it.remove();
      }
    }

    for (int i = 0; i < matches.size(); i++) {
      SettingsSearchIndex.Entry entry = matches.get(i);
      String id = entryId(entry);
      Preference row = activeRows.get(id);
      if (row == null) {
        row = new Preference(context);
        row.setKey("settings_search_row_" + id.hashCode() + "_" + i);
        row.setTitle(entry.title);
        row.setSingleLineTitle(false);
        row.setIconSpaceReserved(false);
        if (!entry.path.isEmpty()) {
          row.setSummary(entry.path);
        }
        row.setOnPreferenceClickListener(
            preference -> {
              dismissKeyboard();
              ((TalkBackPreferencesActivity) fragment.requireActivity()).openSearchResult(entry);
              return true;
            });
        row.setOrder(i);
        results.addPreference(row);
        activeRows.put(id, row);
      } else if (row.getOrder() != i) {
        row.setOrder(i);
      }
    }

    int statusTitle = 0;
    if (!indexed) {
      statusTitle = R.string.settings_search_loading;
    } else if (matches.isEmpty()) {
      statusTitle = R.string.settings_search_empty;
    }

    if (statusTitle == 0) {
      if (statusRow != null) {
        results.removePreference(statusRow);
        statusRow = null;
      }
    } else {
      if (statusRow == null) {
        statusRow = new Preference(context);
        statusRow.setKey("settings_search_status");
        statusRow.setSelectable(false);
        statusRow.setIconSpaceReserved(false);
        statusRow.setOrder(matches.size());
        statusRow.setTitle(statusTitle);
        results.addPreference(statusRow);
      } else {
        if (statusRow.getOrder() != matches.size()) {
          statusRow.setOrder(matches.size());
        }
        CharSequence desired = context.getText(statusTitle);
        if (!desired.equals(statusRow.getTitle())) {
          statusRow.setTitle(desired);
        }
      }
    }

    if (fragment.getPreferenceScreen() != results) {
      fragment.setPreferenceScreen(results);
    }
  }

  private static String entryId(SettingsSearchIndex.Entry entry) {
    return entry.fragment + "\n" + entry.key + "\n" + entry.title + "\n" + entry.arguments;
  }

  private void dismissKeyboard() {
    search.dismissKeyboard();
  }
}
