package com.google.android.accessibility.talkback.licensing;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import android.content.SharedPreferences;
import android.content.Intent;
import androidx.core.view.ViewCompat;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import androidx.core.content.ContextCompat;
import com.google.android.accessibility.talkback.R;
import java.text.Normalizer;
import java.util.Locale;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.text.InputType;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import com.google.android.accessibility.utils.widget.AccessibleSpinner;
import android.widget.TextView;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import io.meridian.licensing.VpsStore;
import io.meridian.licensing.ForumProtocol;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public final class ForumActivity extends ComponentActivity {
  private static final String TAG = "ForumActivity";
  private static final int SCREEN_NOTICES = 1;
  private static final int SCREEN_TOPICS = 2;
  private static final int SCREEN_THREAD = 3;
  private static final int SCREEN_COMPOSE_TOPIC = 4;
  private static final int SCREEN_COMPOSE_POST = 5;
  private static final int SCREEN_MODERATION = 6;
  private static final int SCREEN_MANAGE_CONTENT = 7;
  private static final int SCREEN_MOD_TOPICS = 8;
  private static final int SCREEN_MOD_COMMENTS = 9;
  private static final int SCREEN_PROFILE = 10;
  private static final int SCREEN_BANNED_USERS = 11;
  private static final int SCREEN_MOD_LOG = 12;
  private static final ExecutorService IO = Executors.newSingleThreadExecutor();
  private static final Set<String> PUBLISHING_DRAFTS = new HashSet<>();
  private LinearLayout root;
  private TextView status;
  private ProgressBar progressBar;
  private Button homeNotices;
  private Button tabTopicsButton;
  private Button tabNoticesButton;
  private Button tabProfileButton;
  private View bottomTabs;
  private View bottomDivider;
  private int topicSortMode;
  private String topicSearchQuery = "";
  private boolean topicSearchVisible;
  private boolean foreground;
  private int generation, screen;
  private String category = "", topic = "";
  private volatile String lastNoticesSig = "";
  private volatile String lastThreadSig = "";
  private volatile String lastThreadId = "";
  private final Handler autoRefresh = new Handler(Looper.getMainLooper());
  private final Runnable autoRefreshTask = new Runnable() {
    @Override public void run() {
      if (!foreground || isFinishing() || isDestroyed()) return;
      if (screen == 1) checkNoticesUpdate();
      else if (screen == 3 && !topic.isEmpty()) checkThreadUpdate(topic);
      autoRefresh.postDelayed(this, 15000);
    }
  };

  private void checkNoticesUpdate() {
    int expected = generation;
    work(() -> {
      try {
        VpsStore service = Enrollment.service(this);
        String uid = service.uid();
        JSONObject records = service.recent("forumNotices/" + uid, "$key", 40, null);
        JSONObject announcements = service.get("forumAnnouncements");
        String sig = noticeKeys(records).toString() + "|" + announcements.toString();
        if (sig.equals(lastNoticesSig)) return;
        ui(expected, () -> {
          if (foreground && screen == 1 && !sig.equals(lastNoticesSig)) {
            lastNoticesSig = sig;
            notices();
          }
        });
      } catch (Exception ignored) {}
    });
  }

  private void checkThreadUpdate(String id) {
    int expected = generation;
    work(() -> {
      try {
        VpsStore service = Enrollment.service(this);
        JSONObject records = service.recent("forumPosts/" + id, "$key", 20, null);
        JSONObject pinnedPosts = service.get("forumPinnedPosts/" + id);
        String sig = id + "|" + ForumProtocol.newest(records).toString() + "|" + pinnedPosts.toString();
        if (id.equals(lastThreadId) && sig.equals(lastThreadSig)) return;
        ui(expected, () -> {
          if (foreground && screen == 3 && id.equals(topic) && !sig.equals(lastThreadSig)) {
            lastThreadId = id;
            lastThreadSig = sig;
            thread(id, null);
          }
        });
      } catch (Exception ignored) {}
    });
  }
  private String focusAfterRefresh;
  private final Set<String> pendingReports = new HashSet<>();
  private final Set<String> submittedReports = new HashSet<>();
  private interface Task { void run() throws Exception; }

  @Override public void onCreate(Bundle state) {
    super.onCreate(state);
    getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
      @Override public void handleOnBackPressed() { back(); }
    });
    if (!ApkSignatureVerifier.isOfficial(this)) {
      page("Diễn đàn Meridian"); setStatusText("Bản Meridian chưa được xác thực."); return;
    }
    String requested = getIntent().getStringExtra("forumTopic");
    if (ForumProtocol.validId(requested)) thread(requested, null);
    else home();
  }

  @Override protected void onResume() {
    super.onResume();
    HelpCenterUnreadStore.clear(this, HelpCenterUnreadStore.BUCKET_FORUM);
    foreground = true;
    autoRefresh.removeCallbacks(autoRefreshTask);
    if (screen == SCREEN_NOTICES) notices();
    else if (screen == SCREEN_TOPICS) topics(category, null);
    else if (screen == SCREEN_THREAD && !topic.isEmpty()) thread(topic, null);
    else if (screen == SCREEN_MODERATION) moderation();
    else if (screen == SCREEN_PROFILE) profile();
    autoRefresh.postDelayed(autoRefreshTask, 15000);
  }

  @Override protected void onPause() {
    foreground = false;
    autoRefresh.removeCallbacks(autoRefreshTask);
    super.onPause();
  }

  private void back() {
    if (screen == SCREEN_MANAGE_CONTENT) moderatorTopics(null);
    else if (screen == SCREEN_MOD_TOPICS || screen == SCREEN_BANNED_USERS || screen == SCREEN_MOD_LOG) moderation();
    else if (screen == SCREEN_MOD_COMMENTS) manageContent(topic, "");
    else if (screen == SCREEN_THREAD) topics(category, null);
    else if (screen == SCREEN_COMPOSE_POST) thread(topic, null);
    else if (screen == SCREEN_COMPOSE_TOPIC) topics(category, null);
    else if (screen == SCREEN_NOTICES || screen == SCREEN_PROFILE || screen == SCREEN_MODERATION) topics(category, null);
    else finish();
  }

  private void ui(int expected, Runnable action) {
    runOnUiThread(() -> {
      if (!isFinishing() && !isDestroyed() && generation == expected) action.run();
    });
  }

  private void work(Task action) {
    int expected = generation;
    if (progressBar != null) progressBar.setVisibility(View.VISIBLE);
    IO.execute(() -> {
      try { action.run(); }
      catch (Exception error) {
        LogUtils.w(TAG, error, "Forum action failed");
        ui(expected, () -> {
          setStatusText("Không thực hiện được. Thử lại.");
        });
      } finally {
        ui(expected, () -> {
          if (progressBar != null) progressBar.setVisibility(View.GONE);
        });
      }
    });
  }

  private void setStatusText(String value) {
    if (status == null) return;
    status.setText(value);
    status.setVisibility(value == null || value.isEmpty() ? View.GONE : View.VISIBLE);
  }

  private int dp(int value) {
    return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
  }

  private void page(String heading) {
    generation++;
    homeNotices = null;
    setContentView(R.layout.activity_forum);
    root = findViewById(R.id.forum_root);
    status = findViewById(R.id.forum_status);
    progressBar = findViewById(R.id.forum_progress);
    ImageButton backButton = findViewById(R.id.forum_back_button);
    TextView headerTitle = findViewById(R.id.forum_header_title);
    headerTitle.setText(heading);
    ViewCompat.setAccessibilityHeading(headerTitle, true);
    ViewCompat.setAccessibilityPaneTitle(findViewById(android.R.id.content), heading);
    backButton.setOnClickListener(v -> back());
    bottomTabs = findViewById(R.id.forum_bottom_tabs);
    bottomDivider = findViewById(R.id.forum_bottom_divider);
    tabTopicsButton = findViewById(R.id.forum_tab_topics);
    tabNoticesButton = findViewById(R.id.forum_tab_notices);
    tabProfileButton = findViewById(R.id.forum_tab_profile);
    boolean showTabs = screen == SCREEN_TOPICS || screen == SCREEN_NOTICES || screen == SCREEN_PROFILE;
    bottomTabs.setVisibility(showTabs ? View.VISIBLE : View.GONE);
    bottomDivider.setVisibility(showTabs ? View.VISIBLE : View.GONE);
    if (showTabs) {
      int activeColor = ContextCompat.getColor(this, R.color.store_icon_tint);
      int idleColor = ContextCompat.getColor(this, R.color.store_text_secondary);
      boolean isTopics = screen == SCREEN_TOPICS;
      boolean isNotices = screen == SCREEN_NOTICES;
      boolean isProfile = screen == SCREEN_PROFILE;
      styleTab(tabTopicsButton, isTopics, activeColor, idleColor, () -> topics(category, null));
      styleTab(tabNoticesButton, isNotices, activeColor, idleColor, this::notices);
      styleTab(tabProfileButton, isProfile, activeColor, idleColor, this::profile);
      homeNotices = tabNoticesButton;
      if (foreground) refreshNoticeCount(tabNoticesButton);
    }
    setStatusText("");
  }

  private void styleTab(Button tab, boolean active, int activeColor, int idleColor, Runnable action) {
    tab.setTextColor(active ? activeColor : idleColor);
    tab.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
    tab.setSelected(active);
    tab.setOnClickListener(v -> {
      if (!active) action.run();
    });
  }

  private TextView text(String value) {
    TextView view = new TextView(this);
    view.setText(value);
    view.setTextSize(15);
    view.setTextColor(ContextCompat.getColor(this, R.color.store_text_primary));
    view.setTextIsSelectable(false);
    view.setPadding(0, dp(6), 0, dp(6));
    root.addView(view);
    return view;
  }

  private Button button(String label, Runnable action) {
    return styledButton(label, action, false);
  }

  private Button primaryButton(String label, Runnable action) {
    return styledButton(label, action, true);
  }

  private Button styledButton(String label, Runnable action, boolean primary) {
    Button view = new Button(this);
    view.setText(label);
    view.setAllCaps(false);
    view.setTextSize(14);
    view.setMinimumHeight(dp(48));
    view.setPadding(dp(16), dp(8), dp(16), dp(8));
    view.setBackgroundResource(primary ? R.drawable.bg_forum_button_primary : R.drawable.bg_forum_button);
    view.setTextColor(ContextCompat.getColor(this, primary ? android.R.color.white : R.color.store_text_primary));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = dp(8);
    view.setLayoutParams(lp);
    view.setOnClickListener(v -> action.run());
    root.addView(view);
    return view;
  }

  private LinearLayout cardContainer(Runnable primaryAction) {
    LinearLayout card = new LinearLayout(this);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setBackgroundResource(R.drawable.bg_forum_card);
    int pad = dp(14);
    card.setPadding(pad, pad, pad, pad);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = dp(10);
    card.setLayoutParams(lp);
    card.setFocusable(true);
    card.setScreenReaderFocusable(true);
    if (primaryAction != null) {
      card.setClickable(true);
      card.setOnClickListener(v -> primaryAction.run());
    }
    root.addView(card);
    return card;
  }

  private TextView cardText(LinearLayout parent, String value, int sizeSp, boolean bold, int colorRes) {
    TextView view = new TextView(this);
    view.setText(value);
    view.setTextSize(sizeSp);
    view.setTypeface(null, bold ? Typeface.BOLD : Typeface.NORMAL);
    view.setTextColor(ContextCompat.getColor(this, colorRes));
    view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    view.setTextIsSelectable(false);
    parent.addView(view);
    return view;
  }

  private LinearLayout forumItem(String label, Runnable primaryAction) {
    LinearLayout card = cardContainer(primaryAction);
    TextView view = cardText(card, label, 15, false, R.color.store_text_primary);
    view.setLineSpacing(dp(3), 1f);
    card.setContentDescription(label);
    return card;
  }

  private static String normalizeVietnamese(String input) {
    if (input == null) return "";
    String decomposed = Normalizer.normalize(input.trim(), Normalizer.Form.NFD);
    return decomposed.replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
        .replace('đ', 'd')
        .replace('Đ', 'd')
        .toLowerCase(Locale.ROOT);
  }

  private void forumAction(View view, String label, Runnable action) {
    ViewCompat.addAccessibilityAction(view, label, (target, arguments) -> {
      action.run();
      return true;
    });
  }

  private void restoreForumFocus(View view, String key) {
    if (!key.equals(focusAfterRefresh)) return;
    focusAfterRefresh = null;
    view.post(() -> {
      if (!isFinishing() && !isDestroyed()) {
        view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
      }
    });
  }

  private EditText input(String label, int max, boolean multiline) {
    TextView title = text(label);
    title.setTextIsSelectable(false);
    EditText field = new EditText(this);
    field.setId(View.generateViewId());
    title.setLabelFor(field.getId());
    field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
    field.setInputType(InputType.TYPE_CLASS_TEXT | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
    if (multiline) field.setMinLines(3);
    root.addView(field);
    return field;
  }

  private String date(long millis) {
    return DateFormat.getDateTimeInstance().format(new Date(millis));
  }

  private int roleLevelOf(VpsStore service, String uid, Map<String,Integer> roleLevels) {
    if (roleLevels.containsKey(uid)) return roleLevels.get(uid);
    int level = ForumCommunityService.roleLevel(service, uid);
    roleLevels.put(uid, level);
    return level;
  }

  private String displayName(VpsStore service, String uid, Map<String,String> names) {
    return displayName(service, uid, names, null);
  }

  private String displayName(VpsStore service, String uid, Map<String,String> names,
      Map<String,Integer> roleLevels) {
    if (names.containsKey(uid)) return names.get(uid);
    String name = "Thành viên";
    try {
      JSONObject profile = service.get("forumProfiles/" + uid);
      String candidate = profile.optString("name");
      if (!candidate.isEmpty()) name = candidate;
    } catch (Exception ignored) {}
    int level = roleLevels != null ? roleLevelOf(service, uid, roleLevels)
        : ForumCommunityService.roleLevel(service, uid);
    name += ForumCommunityService.badgeForLevel(level);
    names.put(uid, name);
    return name;
  }

  private void confirmAction(String title, String message, String confirmLabel, Runnable onConfirm) {
    new AlertDialog.Builder(this)
        .setTitle(title)
        .setMessage(message)
        .setPositiveButton(confirmLabel, (dialog, which) -> onConfirm.run())
        .setNegativeButton("Hủy", null)
        .show();
  }

  private void showRatingDialog(String topicId) {
    String[] labels = {"1 sao", "2 sao", "3 sao", "4 sao", "5 sao"};
    new AlertDialog.Builder(this)
        .setTitle("Đánh giá bài viết")
        .setItems(labels, (dialog, which) -> inlineRate(topicId, which + 1))
        .setNegativeButton("Hủy", null)
        .show();
  }


  private SharedPreferences readState() {
    return getSharedPreferences("meridian_forum_read_state", MODE_PRIVATE);
  }

  private int newCommentCount(VpsStore service, String topicId, String self,
      long lastReadAt) throws Exception {
    int count = 0;
    String before = null;
    for (;;) {
      JSONObject batch = service.recent("forumPosts/" + topicId, "$key", 50, before);
      List<String> posts = ForumProtocol.newest(batch);
      if (posts.isEmpty()) break;
      boolean finished = false;
      for (String postId : posts) {
        if (postId.equals(before)) continue;
        JSONObject post = batch.optJSONObject(postId);
        if (post == null) continue;
        long postedAt = post.optLong("createdAt");
        if (postedAt <= lastReadAt) {
          finished = true;
          break;
        }
        if (!self.equals(post.optString("uid"))) count++;
      }
      String oldest = posts.get(posts.size() - 1);
      if (finished || posts.size() < 50 || oldest.equals(before)) break;
      before = oldest;
    }
    return count;
  }

  private Map<String,Integer> newMentionCounts(VpsStore service, String self,
      List<String> topicIds, SharedPreferences state) throws Exception {
    Map<String,Integer> counts = new HashMap<>();
    long earliest = Long.MAX_VALUE;
    for (String id : topicIds) {
      long lastRead = state.getLong("seen:" + self + ":" + id, 0);
      if (lastRead > 0) earliest = Math.min(earliest, lastRead);
    }
    if (earliest == Long.MAX_VALUE) return counts;
    Set<String> counted = new HashSet<>();
    String before = null;
    for (;;) {
      JSONObject batch = service.recent("forumNotices/" + self, "$key", 100, before);
      List<String> notices = new ArrayList<>();
      for (java.util.Iterator<String> keys = batch.keys(); keys.hasNext();) {
        notices.add(keys.next());
      }
      Collections.sort(notices, Collections.reverseOrder());
      if (notices.isEmpty()) break;
      boolean finished = false;
      for (String key : notices) {
        if (key.equals(before)) continue;
        JSONObject notice = batch.optJSONObject(key);
        if (notice == null) continue;
        long createdAt = notice.optLong("createdAt");
        if (createdAt <= earliest) {
          finished = true;
          break;
        }
        String topicId = notice.optString("topic");
        if (!topicIds.contains(topicId)
            || createdAt <= state.getLong("seen:" + self + ":" + topicId, 0)) continue;
        String kind = notice.optString("kind");
        if (!"mention".equals(kind) && !"reply".equals(kind)) continue;
        if (counted.add(topicId + "/" + notice.optString("post"))) {
          counts.put(topicId, counts.getOrDefault(topicId, 0) + 1);
        }
      }
      String oldest = notices.get(notices.size() - 1);
      if (finished || notices.size() < 100 || oldest.equals(before)) break;
      before = oldest;
    }
    return counts;
  }

  private void home() {
    topics("", null);
  }

  private void profile() {
    screen = SCREEN_PROFILE;
    page("Cá nhân");
    EditText field = input("Tên hiển thị", 60, false);
    button("Lưu tên hiển thị", () -> {
      String value;
      try { value = ForumProtocol.text(field.getText().toString(), 2, 60, "Tên hiển thị"); }
      catch (Exception error) { field.setError(error.getMessage()); return; }
      setStatusText("Đang lưu tên…");
      work(() -> {
        ForumCommunityService client = new ForumCommunityService(this);
        client.changeName(value);
        int ticket = generation;
        ui(ticket, () -> { setStatusText("Đã cập nhật tên hiển thị."); field.setText(value); });
      });
    });
    work(() -> {
      ForumCommunityService client = new ForumCommunityService(this);
      String name = client.currentName();
      int ticket = generation;
      ui(ticket, () -> { if (!name.isEmpty()) field.setText(name); });
      boolean owner = client.isOwner();
      boolean staff = owner || client.isModerator();
      ui(ticket, () -> {
        text("Vai trò: " + (owner ? "Nhà phát triển" : staff ? "Quản trị viên" : "Thành viên"));
        if (staff) button("Điều hành", this::moderation);
        if (owner) {
          button("Hộp thư thành viên",
              () -> startActivity(new Intent(this, OwnerChatActivity.class)));
        }
      });
    });
  }

  private void topics(String selected, Long before) {
    screen = 2;
    category = selected;
    page(selected.isEmpty() ? getString(R.string.forum_title) : ForumProtocol.categoryName(selected));
    String currentCatLabel = selected.isEmpty() ? "Tất cả" : ForumProtocol.categoryName(selected);
    String[] sortLabels = {
        getString(R.string.forum_sort_activity),
        getString(R.string.forum_sort_newest),
        getString(R.string.forum_sort_title)
    };
    button("Chuyên mục: " + currentCatLabel, () -> {
      List<String> codes = new ArrayList<>();
      List<String> names = new ArrayList<>();
      codes.add("");
      names.add("Tất cả");
      for (int i = 0; i < ForumProtocol.categories().size(); i++) {
        codes.add(ForumProtocol.categories().get(i));
        names.add(ForumProtocol.categoryNames().get(i));
      }
      int checked = Math.max(0, codes.indexOf(selected));
      new AlertDialog.Builder(this)
          .setTitle("Chọn chuyên mục")
          .setSingleChoiceItems(names.toArray(new String[0]), checked, (dialog, which) -> {
            dialog.dismiss();
            topics(codes.get(which), null);
          })
          .setNegativeButton(android.R.string.cancel, null)
          .show();
    });
    button("Sắp xếp theo: " + sortLabels[topicSortMode], () -> {
      new AlertDialog.Builder(this)
          .setTitle("Sắp xếp chủ đề")
          .setSingleChoiceItems(sortLabels, topicSortMode, (dialog, which) -> {
            topicSortMode = which;
            dialog.dismiss();
            topics(selected, null);
          })
          .setNegativeButton(android.R.string.cancel, null)
          .show();
    });
    button(topicSearchVisible ? "Đóng tìm kiếm" : "Tìm kiếm", () -> {
      topicSearchVisible = !topicSearchVisible;
      if (!topicSearchVisible) topicSearchQuery = "";
      topics(selected, null);
    });
    if (topicSearchVisible) {
      EditText searchField = input(getString(R.string.forum_search_hint), 80, false);
      searchField.setText(topicSearchQuery);
      button("Áp dụng tìm kiếm", () -> {
        topicSearchQuery = searchField.getText().toString().trim();
        topics(selected, null);
      });
    }
    primaryButton("Tạo chủ đề", this::composeTopic);
    int target = generation;
    work(() -> {
      VpsStore service = Enrollment.service(this);
      JSONObject records = service.ranked("forumTopics", 30, before);
      JSONObject pinned = service.get("forumPinnedTopics");
      List<String> recent = ForumProtocol.newest(records);
      int pageSize = recent.size();
      long oldest = Long.MAX_VALUE;
      for (String id : recent) {
        JSONObject record = records.optJSONObject(id);
        if (record != null) oldest = Math.min(oldest, record.optLong("rankAt", record.optLong("lastAt")));
      }
      final long next = oldest;
      if (before == null) {
        for (java.util.Iterator<String> iter = pinned.keys(); iter.hasNext();) {
          String id = iter.next();
          if (!ForumProtocol.validId(id) || records.has(id)) continue;
          JSONObject entry = service.get("forumTopics/" + id);
          if (entry.length() > 0) records.put(id, entry);
        }
      }
      List<String> ids = new ArrayList<>();
      for (java.util.Iterator<String> iter = records.keys(); iter.hasNext();) {
        String id = iter.next();
        if (ForumProtocol.validId(id)) ids.add(id);
      }
      ids.sort((left, right) -> {
        JSONObject a = records.optJSONObject(left), b = records.optJSONObject(right);
        int priority = Boolean.compare(pinned.has(right), pinned.has(left));
        if (priority != 0) return priority;
        if (topicSortMode == 1) {
          int created = Long.compare(b.optLong("createdAt"), a.optLong("createdAt"));
          return created != 0 ? created : right.compareTo(left);
        }
        if (topicSortMode == 2) {
          String ta = normalizeVietnamese(a.optString("title"));
          String tb = normalizeVietnamese(b.optString("title"));
          int cmp = ta.compareTo(tb);
          return cmp != 0 ? cmp : right.compareTo(left);
        }
        int time = Long.compare(b.optLong("rankAt", b.optLong("lastAt")),
            a.optLong("rankAt", a.optLong("lastAt")));
        return time != 0 ? time : right.compareTo(left);
      });
      Map<String,String> names = new HashMap<>();
      Map<String,Integer> roleLevels = new HashMap<>();
      String self = service.uid();
      ForumCommunityService roles = new ForumCommunityService(this);
      boolean owner = roles.isOwner();
      boolean staff = owner || roles.isModerator();
      JSONObject bans = staff ? service.get("forumBans") : new JSONObject();
      JSONObject announcements = owner ? service.get("forumAnnouncements") : new JSONObject();
      List<String> labels = new ArrayList<>(), visible = new ArrayList<>();
      List<Boolean> likedStates = new ArrayList<>();
      for (String id : ids) {
        JSONObject record = records.optJSONObject(id);
        if (record == null || (!selected.isEmpty() && !selected.equals(record.optString("category")))) continue;
        String author = displayName(service, record.optString("uid"), names, roleLevels);
        if (!topicSearchQuery.isEmpty()) {
          String needle = normalizeVietnamese(topicSearchQuery);
          String haystack = normalizeVietnamese(record.optString("title") + " " + author);
          if (!haystack.contains(needle)) continue;
        }
        labels.add((pinned.has(id) ? "Đã ghim · " : "") + record.optString("title")
            + " · " + author + " · " + ForumProtocol.categoryName(record.optString("category"))
            + (record.optBoolean("locked") ? " · Đã khóa" : ""));
        visible.add(id);
        likedStates.add(service.get("forumTopicLikes/" + id + "/" + self).length() > 0);
      }
      SharedPreferences state = readState();
      Map<String,Integer> mentionCounts = newMentionCounts(service, self, visible, state);
      for (int i = 0; i < visible.size(); i++) {
        String id = visible.get(i);
        long seenAt = state.getLong("seen:" + self + ":" + id, 0);
        if (seenAt == 0) continue;
        JSONObject record = records.optJSONObject(id);
        int unread = record != null && record.optLong("lastAt") > seenAt
            ? newCommentCount(service, id, self, seenAt) : 0;
        int mentions = mentionCounts.getOrDefault(id, 0);
        if (unread > 0 || mentions > 0) {
          StringBuilder summary = new StringBuilder(labels.get(i));
          if (unread > 0) summary.append(" · ").append(unread).append(" bình luận mới");
          if (mentions > 0) summary.append(" · ").append(mentions).append(" lượt nhắc đến");
          labels.set(i, summary.toString());
        }
      }
      ui(target, () -> {
        for (int i = 0; i < visible.size(); i++) {
          String id = visible.get(i), label = labels.get(i);
          JSONObject record = records.optJSONObject(id);
          if (record == null) continue;
          boolean own = self.equals(record.optString("uid"));
          boolean locked = record.optBoolean("locked");
          boolean liked = likedStates.get(i);
          LinearLayout item = cardContainer(() -> thread(id, null));
          String itemTitle = (pinned.has(id) ? "[Đã ghim] " : "") + record.optString("title");
          String itemMeta = ForumProtocol.categoryName(record.optString("category"))
              + " • " + names.getOrDefault(record.optString("uid"), "")
              + " • " + date(record.optLong("createdAt"))
              + (locked ? " • Đã khóa" : "");
          cardText(item, itemTitle, 16, true, R.color.store_text_primary);
          TextView metaView = cardText(item, itemMeta, 13, false, R.color.store_text_secondary);
          metaView.setPadding(0, dp(4), 0, 0);
          item.setContentDescription(label);
          if (!locked) forumAction(item, "Bình luận", () -> composePost(id, "", ""));
          forumAction(item, liked ? "Bỏ thích bài viết" : "Thích bài viết",
              () -> toggleTopicLikeInList(id, selected, before));
          forumAction(item, "Báo cáo bài viết", () -> report(id, ""));
          String authorUid = record.optString("uid");
          if (!self.equals(authorUid)) {
            forumAction(item, "Báo cáo người đăng",
                () -> reportPerson(id, "", authorUid));
          }
          int authorLevel = roleLevels.getOrDefault(authorUid, 0);
          boolean canMod = ForumCommunityService.canModerateTarget(owner, staff, authorLevel, self, authorUid);
          if (canMod) {
            boolean pinnedItem = pinned.has(id);
            forumAction(item, pinnedItem ? "Bỏ ghim bài viết" : "Ghim bài viết",
                () -> inlinePin(id, "", !pinnedItem, "list:" + id, selected, before));
            if (!own) {
              String neighbor = i + 1 < visible.size() ? visible.get(i + 1)
                  : i > 0 ? visible.get(i - 1) : "";
              forumAction(item, "Xóa bài viết",
                  () -> confirmAction("Xóa bài viết", "Bạn có chắc muốn xóa bài viết này khỏi diễn đàn?", "Xóa",
                      () -> removeAsModerator(id, "", neighbor.isEmpty() ? null : "list:" + neighbor,
                          selected, before)));
            }
            forumAction(item, locked ? "Mở khóa bài viết" : "Khóa bài viết",
                () -> changeTopicLockInList(id, !locked, selected, before));
            forumAction(item, "Đánh giá bài viết", () -> showRatingDialog(id));
          }
          if (owner) {
            boolean announced = announcements.has(id);
            forumAction(item, announced ? "Gỡ thông báo quan trọng" : "Đặt làm thông báo quan trọng",
                () -> toggleAnnouncement(id, !announced, "list:" + id, selected, before));
          }
          if (ForumCommunityService.canBlockTarget(owner, staff, authorLevel, self, authorUid)) {
            boolean blocked = bans.has(authorUid);
            forumAction(item, blocked ? "Bỏ chặn người đăng" : "Chặn người đăng",
                () -> {
                  if (blocked) {
                    blockMember(authorUid, false, () -> {
                      focusAfterRefresh = "list:" + id;
                      topics(selected, before);
                    });
                  } else {
                    confirmAction("Chặn thành viên", "Chặn người dùng này đăng bài và bình luận trên diễn đàn?", "Chặn",
                        () -> blockMember(authorUid, true, () -> {
                          focusAfterRefresh = "list:" + id;
                          topics(selected, before);
                        }));
                  }
                });
          }
          if (own) {
            forumAction(item, "Sửa bài viết",
                () -> edit(id, "", record.optString("title"), record.optString("body")));
            String nextItem = i + 1 < visible.size() ? visible.get(i + 1)
                : i > 0 ? visible.get(i - 1) : "";
            forumAction(item, "Xóa bài viết",
                () -> confirmAction("Xóa bài viết", "Bạn có chắc muốn xóa bài viết này?", "Xóa",
                    () -> deleteNow(id, "", nextItem.isEmpty() ? null : "list:" + nextItem)));
            if (!canMod && !record.optBoolean("moderationLocked")) {
              forumAction(item, locked ? "Mở khóa bài viết" : "Khóa bài viết",
                  () -> changeTopicLockInList(id, !locked, selected, before));
            }
          }
          restoreForumFocus(item, "list:" + id);
        }
        if (pageSize == 30 && next > 0) button("Chủ đề cũ hơn", () -> topics(selected, next - 1));
        setStatusText(visible.isEmpty() ? "Không có chủ đề." : "");
      });
    });
  }

  private void composeTopic() {
    screen = 4;
    page("Tạo chủ đề mới");
    TextView categoryLabel = text("Chuyên mục");
    Spinner choice = new AccessibleSpinner(this);
    choice.setId(View.generateViewId());
    categoryLabel.setLabelFor(choice.getId());
    choice.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
        ForumProtocol.categoryNames()));
    root.addView(choice);
    EditText title = input("Tiêu đề", 140, false);
    EditText body = input("Nội dung", 5000, true);
    EditText poll = input("Phương án bình chọn", 800, true);
    SharedPreferences drafts = ForumTopicDraft.preferences(this);
    ForumTopicDraft saved = ForumTopicDraft.load(drafts);
    choice.setSelection(Math.max(0, ForumProtocol.categories().indexOf(saved.category())));
    title.setText(saved.title());
    body.setText(saved.body());
    poll.setText(saved.poll());
    int expected = generation;
    TextWatcher watcher = new TextWatcher() {
      @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
      @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
      @Override public void afterTextChanged(Editable text) {
        if (generation == expected) saveTopicDraft(drafts, choice, title, body, poll);
      }
    };
    title.addTextChangedListener(watcher);
    body.addTextChangedListener(watcher);
    poll.addTextChangedListener(watcher);
    choice.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
      @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
        if (generation == expected) saveTopicDraft(drafts, choice, title, body, poll);
      }
      @Override public void onNothingSelected(AdapterView<?> parent) {}
    });
    button("Đăng chủ đề", () -> {
      ForumTopicDraft submitted = saveTopicDraft(drafts, choice, title, body, poll);
      if (!PUBLISHING_DRAFTS.add(submitted.revision())) {
        setStatusText("Đang đăng chủ đề…");
        return;
      }
      List<String> options = new ArrayList<>();
      for (String line : submitted.poll().split("\\n")) {
        if (!line.trim().isEmpty()) options.add(line.trim());
      }
      setStatusText("Đang đăng chủ đề…");
      work(() -> {
        try {
          ForumCommunityService client = new ForumCommunityService(this);
          String id = client.createTopic(submitted.category(), submitted.title(), submitted.body(), options);
          runOnUiThread(() -> {
            boolean cleared = submitted.clearAfterPublishing(drafts);
            if (cleared && generation != expected && screen == 4
                && !isFinishing() && !isDestroyed()) {
              composeTopic();
            } else {
              ui(expected, () -> thread(id, null));
            }
          });
        } finally {
          runOnUiThread(() -> PUBLISHING_DRAFTS.remove(submitted.revision()));
        }
      });
    });
    button("Tên hiển thị", this::profile);
  }

  private static ForumTopicDraft saveTopicDraft(
      SharedPreferences drafts, Spinner choice, EditText title, EditText body, EditText poll) {
    int index = Math.max(0, choice.getSelectedItemPosition());
    return ForumTopicDraft.save(drafts, ForumProtocol.categories().get(index),
        title.getText().toString(), body.getText().toString(), poll.getText().toString());
  }

  private void thread(String id, String before) {
    if (!ForumProtocol.validId(id)) return;
    screen = SCREEN_THREAD;
    topic = id;
    page("Chủ đề");
    int target = generation;
    work(() -> {
      VpsStore service = Enrollment.service(this);
      String self = service.uid();
      ForumCommunityService roles = new ForumCommunityService(this);
      boolean owner = roles.isOwner();
      boolean staff = owner || roles.isModerator();
      JSONObject bans = staff ? service.get("forumBans") : new JSONObject();
      boolean announced = owner && service.get("forumAnnouncements/" + id).length() > 0;
      JSONObject data = service.get("forumTopics/" + id);
      if (data.length() == 0) throw new IllegalStateException("Không tìm thấy chủ đề.");
      if (data.has("pollOptions")) {
        try { new ForumCommunityService(this).bindInstallation(); }
        catch (Exception ignored) {}
      }
      JSONObject records = service.recent("forumPosts/" + id, "$key", 20, before);
      List<String> loaded = ForumProtocol.newest(records);
      String oldest = loaded.isEmpty() ? null : loaded.get(loaded.size() - 1);
      JSONObject pinnedPosts = service.get("forumPinnedPosts/" + id);
      if (before == null) {
        lastThreadId = id;
        lastThreadSig = id + "|" + loaded.toString() + "|" + pinnedPosts.toString();
      }
      if (before == null) {
        for (java.util.Iterator<String> keys = pinnedPosts.keys(); keys.hasNext();) {
          String post = keys.next();
          if (!ForumProtocol.validId(post) || records.has(post)) continue;
          JSONObject record = service.get("forumPosts/" + id + "/" + post);
          if (record.length() > 0) records.put(post, record);
        }
      }
      List<String> ids = ForumProtocol.newest(records);
      ids.sort((a, b) -> {
        int priority = Boolean.compare(pinnedPosts.has(b), pinnedPosts.has(a));
        return priority == 0 ? b.compareTo(a) : priority;
      });
      Map<String,String> names = new HashMap<>();
      Map<String,Integer> roleLevels = new HashMap<>();
      String author = displayName(service, data.optString("uid"), names, roleLevels);
      Map<String,Boolean> liked = new HashMap<>();
      Map<String,String> replyContext = new HashMap<>();
      boolean topicLiked = service.get("forumTopicLikes/" + id + "/" + self).length() > 0;
      for (String post : ids) {
        JSONObject item = records.optJSONObject(post);
        if (item == null) continue;
        displayName(service, item.optString("uid"), names, roleLevels);
        liked.put(post, service.get("forumPostLikes/" + id + "/" + post + "/" + self).length() > 0);
        String parent = item.optString("parent");
        if (ForumProtocol.validId(parent)) {
          JSONObject original = records.optJSONObject(parent);
          if (original == null) original = service.get("forumPosts/" + id + "/" + parent);
          if (original.length() > 0) {
            String parentName = displayName(service, original.optString("uid"), names);
            String parentText = original.optString("text");
            if (parentText.length() > 180) parentText = parentText.substring(0, 180) + "…";
            replyContext.put(post, " · Trả lời " + parentName + ": " + parentText);
          } else {
            replyContext.put(post, " · Trả lời bình luận không còn hiển thị");
          }
        } else if (ForumProtocol.validUid(item.optString("mention"))) {
          String targetName = displayName(service, item.optString("mention"), names);
          replyContext.put(post, " · Nhắc đến " + targetName);
        }
      }
      String fingerprint = service.get("forumIdentity/" + self).optString("fingerprint");
      boolean hasVoted = service.get("forumPollVotes/" + id + "/" + self).length() > 0;
      if (!hasVoted && fingerprint.matches("[0-9a-f]{64}")) {
        hasVoted = service.get("forumPollGuards/" + id + "/" + fingerprint).length() > 0;
      }
      final boolean voted = hasVoted;
      boolean locked = data.optBoolean("locked");
      boolean own = self.equals(data.optString("uid"));
      boolean pinned = service.flag("forumPinnedTopics/" + id);
      if (before == null) {
        long seenAt = service.serverTimeMillis();
        if (seenAt > 0) {
          SharedPreferences state = readState();
          long previous = state.getLong("seen:" + self + ":" + id, 0);
          state.edit().putLong("seen:" + self + ":" + id, Math.max(previous, seenAt)).apply();
        }
      }
      ui(target, () -> {
        String articleLabel = ForumProtocol.categoryName(data.optString("category"))
            + " · " + data.optString("title") + (pinned ? " · Đã ghim" : "")
            + (locked ? " · Đã khóa" : "") + " · " + author
            + " · " + date(data.optLong("createdAt")) + " · " + data.optString("body")
            + (data.has("editedAt") ? " · Đã chỉnh sửa" : "");
        LinearLayout articleCard = cardContainer(locked ? null : () -> composePost(id, "", ""));
        TextView articleHeading = cardText(articleCard, data.optString("title"), 19, true, R.color.store_text_primary);
        ViewCompat.setAccessibilityHeading(articleHeading, true);
        String articleMeta = ForumProtocol.categoryName(data.optString("category"))
            + (pinned ? " • Đã ghim" : "")
            + (locked ? " • Đã khóa" : "")
            + " • " + author + " • " + date(data.optLong("createdAt"))
            + (data.has("editedAt") ? " • Đã chỉnh sửa" : "");
        TextView metaText = cardText(articleCard, articleMeta, 13, false, R.color.store_text_secondary);
        metaText.setPadding(0, dp(4), 0, dp(10));
        TextView article = cardText(articleCard, data.optString("body"), 15, false, R.color.store_text_primary);
        article.setLineSpacing(dp(4), 1f);
        articleCard.setContentDescription(articleLabel);
        forumAction(articleCard, topicLiked ? "Bỏ thích bài viết" : "Thích bài viết",
            () -> toggleLike(id, ""));
        forumAction(articleCard, "Báo cáo bài viết", () -> report(id, ""));
        String topicAuthorUid = data.optString("uid");
        if (!self.equals(topicAuthorUid)) {
          forumAction(articleCard, "Báo cáo người đăng",
              () -> reportPerson(id, "", topicAuthorUid));
        }
        int topicAuthorLevel = roleLevels.getOrDefault(topicAuthorUid, 0);
        boolean canModTopic = ForumCommunityService.canModerateTarget(owner, staff, topicAuthorLevel, self, topicAuthorUid);
        if (canModTopic) {
          forumAction(articleCard, pinned ? "Bỏ ghim bài viết" : "Ghim bài viết",
              () -> inlinePin(id, "", !pinned, "topic:" + id, "", null));
          if (!own) {
            forumAction(articleCard, "Xóa bài viết",
                () -> confirmAction("Xóa bài viết", "Bạn có chắc muốn xóa bài viết này khỏi diễn đàn?", "Xóa",
                    () -> removeAsModerator(id, "", null, category, null)));
          }
          forumAction(articleCard, locked ? "Mở khóa bài viết" : "Khóa bài viết",
              () -> changeLocked(id, !locked));
          forumAction(articleCard, "Đánh giá bài viết", () -> showRatingDialog(id));
        }
        if (owner) {
          forumAction(articleCard, announced ? "Gỡ thông báo quan trọng" : "Đặt làm thông báo quan trọng",
              () -> toggleAnnouncement(id, !announced, "topic:" + id, "", null));
        }
        if (ForumCommunityService.canBlockTarget(owner, staff, topicAuthorLevel, self, topicAuthorUid)) {
          boolean blocked = bans.has(topicAuthorUid);
          forumAction(articleCard, blocked ? "Bỏ chặn người đăng" : "Chặn người đăng",
              () -> {
                if (blocked) {
                  blockMember(topicAuthorUid, false, () -> {
                    focusAfterRefresh = "topic:" + id;
                    thread(id, null);
                  });
                } else {
                  confirmAction("Chặn thành viên", "Chặn người dùng này đăng bài và bình luận trên diễn đàn?", "Chặn",
                      () -> blockMember(topicAuthorUid, true, () -> {
                        focusAfterRefresh = "topic:" + id;
                        thread(id, null);
                      }));
                }
              });
        }
        if (own) {
          forumAction(articleCard, "Sửa bài viết",
              () -> edit(id, "", data.optString("title"), data.optString("body")));
          forumAction(articleCard, "Xóa bài viết",
              () -> confirmAction("Xóa bài viết", "Bạn có chắc muốn xóa bài viết này?", "Xóa",
                  () -> deleteNow(id, "")));
          if (!canModTopic && !data.optBoolean("moderationLocked")) {
            forumAction(articleCard, locked ? "Mở khóa bài viết" : "Khóa bài viết",
                () -> changeLocked(id, !locked));
          }
        }
        if (!locked) forumAction(articleCard, "Bình luận", () -> composePost(id, "", ""));
        showPoll(id, data, own || canModTopic, voted, articleCard, article);
        restoreForumFocus(articleCard, "topic:" + id);
        TextView commentsHeading = text(getString(R.string.forum_comments_heading, ids.size()));
        commentsHeading.setTextSize(17);
        commentsHeading.setTypeface(null, Typeface.BOLD);
        commentsHeading.setPadding(0, dp(10), 0, dp(8));
        ViewCompat.setAccessibilityHeading(commentsHeading, true);
        for (String postId : ids) {
          JSONObject post = records.optJSONObject(postId);
          if (post == null) continue;
          String postAuthor = names.get(post.optString("uid"));
          boolean commentPinned = pinnedPosts.has(postId);
          LinearLayout comment = forumItem(
              (commentPinned ? "Đã ghim · " : "") + postAuthor + ": " + post.optString("text")
                  + (post.has("editedAt") ? " · Đã chỉnh sửa" : "")
                  + replyContext.getOrDefault(postId, ""),
              locked ? null : () -> composePost(id, postId, ""));
          String parent = post.optString("parent");
          if (!parent.isEmpty()) {
            forumAction(comment, "Xem bình luận gốc", () -> showParent(id, parent));
          }
          forumAction(comment,
              Boolean.TRUE.equals(liked.get(postId)) ? "Bỏ thích bình luận" : "Thích bình luận",
              () -> toggleLike(id, postId));
          forumAction(comment, "Báo cáo bình luận", () -> report(id, postId));
          String commentAuthorUid = post.optString("uid");
          if (!self.equals(commentAuthorUid)) {
            forumAction(comment, "Báo cáo người bình luận",
                () -> reportPerson(id, postId, commentAuthorUid));
          }
          if (!locked) {
            forumAction(comment, "Trả lời " + postAuthor,
                () -> composePost(id, postId, commentAuthorUid));
          }
          int commentAuthorLevel = roleLevels.getOrDefault(commentAuthorUid, 0);
          boolean canModComment = ForumCommunityService.canModerateTarget(
              owner, staff, commentAuthorLevel, self, commentAuthorUid);
          if (canModComment) {
            forumAction(comment, commentPinned ? "Bỏ ghim bình luận" : "Ghim bình luận",
                () -> inlinePin(id, postId, !commentPinned, "post:" + postId, "", null));
            if (!self.equals(commentAuthorUid)) {
              int index = ids.indexOf(postId);
              String neighbor = index + 1 < ids.size() ? ids.get(index + 1)
                  : index > 0 ? ids.get(index - 1) : "";
              forumAction(comment, "Xóa bình luận",
                  () -> confirmAction("Xóa bình luận", "Bạn có chắc muốn xóa bình luận này?", "Xóa",
                      () -> removeAsModerator(id, postId,
                          neighbor.isEmpty() ? "topic:" + id : "post:" + neighbor, "", null)));
            }
          }
          if (ForumCommunityService.canBlockTarget(owner, staff, commentAuthorLevel, self, commentAuthorUid)) {
            boolean blocked = bans.has(commentAuthorUid);
            forumAction(comment, blocked ? "Bỏ chặn người bình luận" : "Chặn người bình luận",
                () -> {
                  if (blocked) {
                    blockMember(commentAuthorUid, false, () -> {
                      focusAfterRefresh = "post:" + postId;
                      thread(id, null);
                    });
                  } else {
                    confirmAction("Chặn thành viên", "Chặn người dùng này đăng bài và bình luận trên diễn đàn?", "Chặn",
                        () -> blockMember(commentAuthorUid, true, () -> {
                          focusAfterRefresh = "post:" + postId;
                          thread(id, null);
                        }));
                  }
                });
          }
          if (self.equals(commentAuthorUid)) {
            forumAction(comment, "Sửa bình luận",
                () -> edit(id, postId, "", post.optString("text")));
            int index = ids.indexOf(postId);
            String neighbor = index + 1 < ids.size() ? ids.get(index + 1)
                : index > 0 ? ids.get(index - 1) : "";
            forumAction(comment, "Xóa bình luận",
                () -> confirmAction("Xóa bình luận", "Bạn có chắc muốn xóa bình luận này?", "Xóa",
                    () -> deleteNow(id, postId,
                        neighbor.isEmpty() ? "topic:" + id : "post:" + neighbor)));
          }
          restoreForumFocus(comment, "post:" + postId);
        }
        if (loaded.size() == 20 && oldest != null) button("Bình luận cũ hơn", () -> thread(id, oldest));
      });
    });
  }

  private void showPoll(String id, JSONObject topicData, boolean canClose, boolean voted,
      View articleCard, TextView article) {
    JSONArray options = topicData.optJSONArray("pollOptions");
    if (options == null) return;
    boolean closed = topicData.optBoolean("pollClosed");
    StringBuilder pollLabel = new StringBuilder("\nBình chọn");
    if (closed) pollLabel.append(" · Đã kết thúc");
    for (int i = 0; i < options.length(); i++) {
      pollLabel.append("\n").append(options.optString(i));
    }
    article.append(pollLabel.toString());
    CharSequence existingDesc = articleCard.getContentDescription();
    articleCard.setContentDescription((existingDesc == null ? "" : existingDesc) + pollLabel.toString());
    if (!closed && !voted) {
      for (int i = 0; i < options.length(); i++) {
        int selected = i;
        forumAction(articleCard, "Bỏ phiếu: " + options.optString(i), () -> {
          int expected = generation;
          work(() -> {
            new ForumCommunityService(this).castVote(id, selected);
            ui(expected, () -> {
              focusAfterRefresh = "topic:" + id;
              thread(id, null);
            });
          });
        });
      }
    }
    forumAction(articleCard, "Xem kết quả bình chọn", () -> {
      int expected = generation;
      work(() -> {
        JSONObject votes = Enrollment.service(this).get("forumPollVotes/" + id);
        int[] totals = new int[options.length()];
        for (java.util.Iterator<String> keys = votes.keys(); keys.hasNext();) {
          JSONObject vote = votes.optJSONObject(keys.next());
          int option = vote == null ? -1 : vote.optInt("choice", -1);
          if (option >= 0 && option < totals.length) totals[option]++;
        }
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < totals.length; i++) {
          result.append(options.optString(i)).append(": ").append(totals[i]).append(" phiếu\n");
        }
        ui(expected, () -> setStatusText(result.toString()));
      });
    });
    if (canClose && !closed) {
      forumAction(articleCard, "Kết thúc bình chọn", () -> {
        int expected = generation;
        work(() -> {
          new ForumCommunityService(this).closePoll(id);
          ui(expected, () -> {
            focusAfterRefresh = "topic:" + id;
            thread(id, null);
          });
        });
      });
    }
  }

  private void moderatorTopics(Long before) {
    screen = 8;
    page("Quản trị chủ đề");
    button("Điều hành", this::moderation);
    int target = generation;
    work(() -> {
      ForumCommunityService client = new ForumCommunityService(this);
      if (!client.isOwner() && !client.isModerator()) return;
      JSONObject records = Enrollment.service(this).ranked("forumTopics", 30, before);
      List<String> ids = ForumProtocol.newest(records);
      ids.sort((a, b) -> Long.compare(
          records.optJSONObject(b).optLong("rankAt", 0),
          records.optJSONObject(a).optLong("rankAt", 0)));
      long boundary = Long.MAX_VALUE;
      for (String id : ids) boundary = Math.min(boundary,
          records.optJSONObject(id).optLong("rankAt", 0));
      long older = boundary;
      ui(target, () -> {
        for (String id : ids) {
          JSONObject topicData = records.optJSONObject(id);
          if (topicData != null) button(topicData.optString("title"),
              () -> manageContent(id, ""));
        }
        if (ids.size() >= 30) button("Cũ hơn", () -> moderatorTopics(older - 1));
      });
    });
  }

  private void manageContent(String id, String post) {
    topic = id;
    screen = 7;
    page(post.isEmpty() ? "Quản trị chủ đề" : "Quản trị bình luận");
    button("Chủ đề", () -> moderatorTopics(null));
    int target = generation;
    work(() -> {
      ForumCommunityService client = new ForumCommunityService(this);
      if (!client.isOwner() && !client.isModerator()) return;
      VpsStore service = Enrollment.service(this);
      String path = post.isEmpty() ? "forumTopics/" + id : "forumPosts/" + id + "/" + post;
      JSONObject record = service.get(path);
      if (record.length() == 0) return;
      boolean pinned = post.isEmpty() ? service.flag("forumPinnedTopics/" + id)
          : service.flag("forumPinnedPosts/" + id + "/" + post);
      int rating = post.isEmpty() ? client.topicRating(id) : 0;
      ui(target, () -> {
        button(pinned ? "Bỏ ghim" : "Ghim", () -> pin(id, post, !pinned));
        button("Ẩn", () -> hide(id, post));
        if (post.isEmpty()) button("Bình luận", () -> manageTopicComments(id));
        if (post.isEmpty()) {
          button(record.optBoolean("locked") ? "Mở khóa" : "Khóa",
              () -> changeLocked(id, !record.optBoolean("locked")));
          if (record.has("pollOptions") && !record.optBoolean("pollClosed")) {
            button("Kết thúc bình chọn", () -> {
              int expected = generation;
              work(() -> {
                new ForumCommunityService(this).closePoll(id);
                ui(expected, () -> manageContent(id, ""));
              });
            });
          }
          text("Đánh giá" + (rating > 0 ? ": " + rating + " sao" : ""));
          for (int stars = 1; stars <= 5; stars++) {
            int selected = stars;
            button(stars + " sao", () -> {
              int expected = generation;
              work(() -> {
                new ForumCommunityService(this).rateTopic(id, selected);
                ui(expected, () -> manageContent(id, ""));
              });
            });
          }
        }
      });
    });
  }

  private void manageTopicComments(String id) {
    screen = 9;
    page("Quản trị bình luận");
    button("Chủ đề", () -> manageContent(id, ""));
    int target = generation;
    work(() -> {
      ForumCommunityService client = new ForumCommunityService(this);
      if (!client.isOwner() && !client.isModerator()) return;
      JSONObject posts = Enrollment.service(this).recent("forumPosts/" + id, "$key", 50, null);
      List<String> ids = ForumProtocol.newest(posts);
      ui(target, () -> {
        for (String post : ids) {
          JSONObject entry = posts.optJSONObject(post);
          if (entry != null) button(entry.optString("text"), () -> manageContent(id, post));
        }
      });
    });
  }

  private void changeLocked(String id, boolean locked) {
    int previousScreen = screen;
    int expected = generation;
    work(() -> {
      new ForumCommunityService(this).changeLock(id, locked);
      ui(expected, () -> {
        if (previousScreen == 7) manageContent(id, "");
        else {
          focusAfterRefresh = "topic:" + id;
          thread(id, null);
        }
      });
    });
  }

  private void changeTopicLockInList(String id, boolean locked, String selected, Long before) {
    int expected = generation;
    work(() -> {
      new ForumCommunityService(this).changeLock(id, locked);
      ui(expected, () -> {
        focusAfterRefresh = "list:" + id;
        topics(selected, before);
      });
    });
  }

  private void toggleTopicLikeInList(String id, String selected, Long before) {
    int expected = generation;
    work(() -> {
      ForumCommunityService client = new ForumCommunityService(this);
      client.setLiked(id, "", !client.didLike(id, ""));
      ui(expected, () -> {
        focusAfterRefresh = "list:" + id;
        topics(selected, before);
      });
    });
  }

  private void pin(String id, String post, boolean pinned) {
    int expected = generation;
    work(() -> {
      new ForumCommunityService(this).setPinned(id, post, pinned);
      ui(expected, () -> manageContent(id, post));
    });
  }

  private void hide(String id, String post) {
    int expected = generation;
    work(() -> {
      new ForumCommunityService(this).hide(id, post);
      ui(expected, () -> { if (post.isEmpty()) moderatorTopics(null); else manageTopicComments(id); });
    });
  }

  private void toggleLike(String id, String post) {
    int expected = generation;
    work(() -> {
      ForumCommunityService client = new ForumCommunityService(this);
      client.setLiked(id, post, !client.didLike(id, post));
      ui(expected, () -> {
        focusAfterRefresh = post.isEmpty() ? "topic:" + id : "post:" + post;
        thread(id, null);
      });
    });
  }

  private void showParent(String topic, String parent) {
    int expected = generation;
    work(() -> {
      JSONObject entry = Enrollment.service(this).get("forumPosts/" + topic + "/" + parent);
      ui(expected, () -> text(entry.length() == 0 ? "Không tìm thấy bình luận." : entry.optString("text")));
    });
  }

  private void composePost(String id, String parent, String mention) {
    screen = 5;
    page("Viết bình luận");
    EditText content = input("Nội dung bình luận", 3000, true);
    button("Gửi bình luận", () -> {
      String value = content.getText().toString();
      setStatusText("Đang gửi bình luận…");
      int expected = generation;
      work(() -> {
        ForumCommunityService client = new ForumCommunityService(this);
        client.reply(id, parent, mention, value);
        ui(expected, () -> thread(id, null));
      });
    });
  }

  private void reportPerson(String topic, String post, String memberUid) {
    String key = "user:" + topic + "/" + post + "/" + memberUid;
    if (submittedReports.contains(key)) {
      setStatusText("Đã báo cáo người dùng.");
      return;
    }
    if (!pendingReports.add(key)) return;
    int expected = generation;
    setStatusText("Đang báo cáo người dùng…");
    IO.execute(() -> {
      boolean success;
      try {
        new ForumCommunityService(this).reportUser(topic, post, memberUid);
        success = true;
      } catch (Exception error) {
        success = false;
      }
      boolean sent = success;
      runOnUiThread(() -> {
        pendingReports.remove(key);
        if (sent) submittedReports.add(key);
        if (generation == expected && !isFinishing() && !isDestroyed()) {
          setStatusText(sent ? "Đã báo cáo người dùng."
              : "Không gửi được báo cáo người dùng.");
        }
      });
    });
  }

  private void blockMember(String memberUid, boolean blocked, Runnable onDone) {
    int expected = generation;
    work(() -> {
      new ForumCommunityService(this).blockUser(memberUid, blocked);
      ui(expected, () -> {
        setStatusText(blocked ? "Đã chặn thành viên." : "Đã bỏ chặn thành viên.");
        if (onDone != null) onDone.run();
      });
    });
  }

  private void toggleAnnouncement(String id, boolean announced, String focus,
      String selected, Long before) {
    int expected = generation;
    work(() -> {
      new ForumCommunityService(this).setAnnouncement(id, announced);
      ui(expected, () -> {
        focusAfterRefresh = focus;
        if (focus.startsWith("list:")) topics(selected, before);
        else thread(id, null);
      });
    });
  }

  private void inlinePin(String id, String post, boolean pinned, String focus,
      String selected, Long before) {
    int expected = generation;
    work(() -> {
      new ForumCommunityService(this).setPinned(id, post, pinned);
      ui(expected, () -> {
        focusAfterRefresh = focus;
        if (focus.startsWith("list:")) topics(selected, before);
        else thread(id, null);
      });
    });
  }

  private void inlineRate(String id, int stars) {
    int expected = generation;
    work(() -> {
      new ForumCommunityService(this).rateTopic(id, stars);
      ui(expected, () -> {
        focusAfterRefresh = "topic:" + id;
        thread(id, null);
      });
    });
  }

  private void removeAsModerator(String id, String post, String focus,
      String selected, Long before) {
    int expected = generation;
    work(() -> {
      new ForumCommunityService(this).hide(id, post);
      ui(expected, () -> {
        focusAfterRefresh = focus;
        if (post.isEmpty()) topics(selected, before);
        else thread(id, null);
      });
    });
  }

  private void report(String id, String post) {
    String key = id + "/" + post;
    if (submittedReports.contains(key)) {
      setStatusText("Đã báo cáo.");
      return;
    }
    if (!pendingReports.add(key)) return;
    int expected = generation;
    setStatusText("Đang báo cáo…");
    IO.execute(() -> {
      boolean success;
      try {
        new ForumCommunityService(this).report(id, post);
        success = true;
      } catch (Exception error) {
        success = false;
      }
      boolean sent = success;
      runOnUiThread(() -> {
        pendingReports.remove(key);
        if (sent) submittedReports.add(key);
        if (generation == expected && !isFinishing() && !isDestroyed()) {
          setStatusText(sent ? "Đã báo cáo." : "Không gửi được báo cáo. Thử lại.");
        }
      });
    });
  }

  private void edit(String topic, String post, String oldTitle, String previous) {
    screen = 5;
    page(post.isEmpty() ? "Sửa chủ đề" : "Sửa bình luận");
    EditText title = post.isEmpty() ? input("Tiêu đề", 140, false) : null;
    if (title != null) title.setText(oldTitle);
    EditText content = input("Nội dung", post.isEmpty() ? 5000 : 3000, true);
    content.setText(previous);
    button("Lưu", () -> {
      String value = content.getText().toString();
      String heading = title == null ? "" : title.getText().toString();
      int expected = generation;
      work(() -> {
        ForumCommunityService client = new ForumCommunityService(this);
        if (post.isEmpty()) client.updateOwnTopic(topic, heading, value);
        else client.updateOwnComment(topic, post, value);
        ui(expected, () -> thread(topic, null));
      });
    });
  }

  private void deleteNow(String topic, String post) {
    deleteNow(topic, post, post.isEmpty() ? null : "topic:" + topic);
  }

  private void deleteNow(String topic, String post, String nextFocus) {
    int expected = generation;
    work(() -> {
      new ForumCommunityService(this).softDelete(topic, post);
      ui(expected, () -> {
        focusAfterRefresh = nextFocus;
        if (post.isEmpty()) topics(category, null);
        else thread(topic, null);
      });
    });
  }

  private void moderation() {
    screen = SCREEN_MODERATION;
    page("Điều hành");
    button("Quản trị chủ đề", () -> moderatorTopics(null));
    button("Thành viên đang bị chặn", this::bannedUsers);
    int expected = generation;
    work(() -> {
      VpsStore service = Enrollment.service(this);
      ForumCommunityService client = new ForumCommunityService(this);
      boolean owner = client.isOwner();
      boolean staff = owner || client.isModerator();
      if (!staff) {
        ui(expected, () -> setStatusText("Không thực hiện được."));
        return;
      }
      String self = service.uid();
      JSONObject topics = service.get("forumReports");
      Map<String,String> names = new HashMap<>();
      Map<String,Integer> roleLevels = new HashMap<>();
      List<String> topicIds = new ArrayList<>(), reportIds = new ArrayList<>(),
          posts = new ArrayList<>(), labels = new ArrayList<>(), reportedUsers = new ArrayList<>();
      List<Boolean> canModList = new ArrayList<>(), canBlockList = new ArrayList<>();
      for (java.util.Iterator<String> keys = topics.keys(); keys.hasNext();) {
        String threadId = keys.next();
        JSONObject reports = topics.optJSONObject(threadId);
        if (reports == null || !ForumProtocol.validId(threadId)) continue;
        JSONObject topicData = service.get("forumTopics/" + threadId);
        String topicTitle = topicData.optString("title", "Chủ đề đã ẩn");
        for (java.util.Iterator<String> rk = reports.keys(); rk.hasNext();) {
          String reportId = rk.next();
          if (!ForumProtocol.validId(reportId)) continue;
          JSONObject report = reports.optJSONObject(reportId);
          if (report == null) continue;
          String post = report.optString("post");
          String reported = report.optString("targetUid");
          String targetAuthor = reported;
          String snippet = topicTitle;
          if (!post.isEmpty()) {
            JSONObject postData = service.get("forumPosts/" + threadId + "/" + post);
            if (targetAuthor.isEmpty()) targetAuthor = postData.optString("uid");
            String body = postData.optString("text", "Bình luận đã ẩn");
            if (body.length() > 100) body = body.substring(0, 100) + "…";
            snippet = topicTitle + " · " + body;
          } else if (targetAuthor.isEmpty()) {
            targetAuthor = topicData.optString("uid");
          }
          int targetLevel = ForumProtocol.validUid(targetAuthor)
              ? roleLevelOf(service, targetAuthor, roleLevels) : 0;
          String who = ForumProtocol.validUid(targetAuthor)
              ? displayName(service, targetAuthor, names, roleLevels) : "";
          String kindLabel = ForumProtocol.validUid(reported) ? "Báo cáo người dùng"
              : post.isEmpty() ? "Báo cáo chủ đề" : "Báo cáo bình luận";
          topicIds.add(threadId);
          reportIds.add(reportId);
          posts.add(post);
          reportedUsers.add(reported);
          labels.add(kindLabel + (who.isEmpty() ? "" : " · " + who) + " · " + snippet);
          canModList.add(ForumCommunityService.canModerateTarget(owner, staff, targetLevel, self, targetAuthor));
          canBlockList.add(ForumCommunityService.canBlockTarget(owner, staff, targetLevel, self, reported));
        }
      }
      ui(expected, () -> {
        if (owner) {
          button("Nhật ký điều hành", this::moderationLogScreen);
        }
        if (topicIds.isEmpty()) setStatusText("Không có báo cáo.");
        for (int i = 0; i < topicIds.size(); i++) {
          String id = topicIds.get(i), rid = reportIds.get(i), post = posts.get(i);
          String reportedUid = reportedUsers.get(i);
          boolean canMod = canModList.get(i);
          boolean canBlock = canBlockList.get(i);
          text(labels.get(i));
          button("Xem chủ đề", () -> thread(id, null));
          if (canMod) {
            button(post.isEmpty() ? "Ẩn chủ đề" : "Ẩn bình luận",
                () -> confirmAction("Ẩn nội dung", "Bạn có chắc muốn ẩn nội dung bị báo cáo này?", "Ẩn",
                    () -> {
                      int ticket = generation;
                      work(() -> {
                        ForumCommunityService svc = new ForumCommunityService(this);
                        svc.hide(id, post);
                        try { svc.dismissReport(id, rid); } catch (Exception ignored) {}
                        ui(ticket, this::moderation);
                      });
                    }));
          }
          if (canBlock) {
            button("Chặn người dùng",
                () -> confirmAction("Chặn thành viên", "Chặn người dùng này trên diễn đàn?", "Chặn",
                    () -> blockMember(reportedUid, true, this::moderation)));
          }
          button("Đã xử lý", () -> {
            int ticket = generation;
            work(() -> {
              new ForumCommunityService(this).dismissReport(id, rid);
              ui(ticket, this::moderation);
            });
          });
        }
      });
    });
  }

  private void bannedUsers() {
    screen = SCREEN_BANNED_USERS;
    page("Thành viên đang bị chặn");
    int expected = generation;
    work(() -> {
      VpsStore service = Enrollment.service(this);
      ForumCommunityService client = new ForumCommunityService(this);
      boolean owner = client.isOwner();
      boolean staff = owner || client.isModerator();
      if (!staff) {
        ui(expected, () -> setStatusText("Không thực hiện được."));
        return;
      }
      String self = service.uid();
      JSONObject bans = service.get("forumBans");
      Map<String,String> names = new HashMap<>();
      Map<String,Integer> roleLevels = new HashMap<>();
      List<String> bannedIds = new ArrayList<>(), bannedLabels = new ArrayList<>();
      for (java.util.Iterator<String> keys = bans.keys(); keys.hasNext();) {
        String memberUid = keys.next();
        if (!ForumProtocol.validUid(memberUid)) continue;
        int level = roleLevelOf(service, memberUid, roleLevels);
        if (!ForumCommunityService.canBlockTarget(owner, staff, level, self, memberUid)) continue;
        bannedIds.add(memberUid);
        bannedLabels.add(displayName(service, memberUid, names, roleLevels));
      }
      ui(expected, () -> {
        if (bannedIds.isEmpty()) setStatusText("Không có thành viên nào đang bị chặn.");
        for (int i = 0; i < bannedIds.size(); i++) {
          String memberUid = bannedIds.get(i);
          String memberName = bannedLabels.get(i);
          text(memberName);
          button("Bỏ chặn " + memberName, () -> blockMember(memberUid, false, this::bannedUsers));
        }
      });
    });
  }

  private void moderationLogScreen() {
    screen = SCREEN_MOD_LOG;
    page("Nhật ký điều hành");
    int expected = generation;
    work(() -> {
      VpsStore service = Enrollment.service(this);
      ForumCommunityService client = new ForumCommunityService(this);
      if (!client.isOwner()) {
        ui(expected, () -> setStatusText("Chỉ nhà phát triển mới được xem nhật ký điều hành."));
        return;
      }
      JSONObject allLogs = service.get("forumModerationLog");
      Map<String,String> names = new HashMap<>();
      List<Long> times = new ArrayList<>();
      List<String> lines = new ArrayList<>();
      for (java.util.Iterator<String> targetKeys = allLogs.keys(); targetKeys.hasNext();) {
        String targetKey = targetKeys.next();
        JSONObject bucket = allLogs.optJSONObject(targetKey);
        if (bucket == null) continue;
        for (java.util.Iterator<String> logKeys = bucket.keys(); logKeys.hasNext();) {
          JSONObject entry = bucket.optJSONObject(logKeys.next());
          if (entry == null) continue;
          long ts = entry.optLong("createdAt", 0L);
          String actor = displayName(service, entry.optString("by"), names);
          String action = modActionLabel(entry.optString("action"));
          times.add(ts);
          lines.add(actor + " · " + action + (ts > 0 ? " · " + date(ts) : ""));
        }
      }
      List<Integer> order = new ArrayList<>();
      for (int i = 0; i < times.size(); i++) order.add(i);
      order.sort((a, b) -> Long.compare(times.get(b), times.get(a)));
      int limit = Math.min(order.size(), 50);
      List<String> sorted = new ArrayList<>(limit);
      for (int i = 0; i < limit; i++) sorted.add(lines.get(order.get(i)));
      ui(expected, () -> {
        if (sorted.isEmpty()) setStatusText("Chưa có nhật ký điều hành.");
        for (String line : sorted) text(line);
      });
    });
  }

  private static String modActionLabel(String action) {
    if ("pin".equals(action)) return "Ghim nội dung";
    if ("unpin".equals(action)) return "Bỏ ghim nội dung";
    if ("lock".equals(action)) return "Khóa chủ đề";
    if ("unlock".equals(action)) return "Mở khóa chủ đề";
    if ("hide_topic".equals(action)) return "Ẩn chủ đề";
    if ("hide_post".equals(action)) return "Ẩn bình luận";
    if ("ban_user".equals(action)) return "Chặn thành viên";
    if ("unban_user".equals(action)) return "Bỏ chặn thành viên";
    if ("announce".equals(action)) return "Đặt thông báo quan trọng";
    if ("unannounce".equals(action)) return "Gỡ thông báo quan trọng";
    return action;
  }

  private void refreshNoticeCount(Button noticeButton) {
    int target = generation;
    IO.execute(() -> {
      try {
        VpsStore service = Enrollment.service(this);
        String uid = service.uid();
        String path = "forumNotices/" + uid;
        JSONObject records = service.recent(path, "$key", 100, null);
        Set<String> announcements = announcementVersions(service.get("forumAnnouncements"));
        SharedPreferences state = readState();
        String lastSeen = state.getString("notice:" + uid, null);
        if (lastSeen == null) {
          ui(target, () -> markNoticesSeen(uid, records, announcements));
          return;
        }
        announcements.removeAll(state.getStringSet("announcements:" + uid, Collections.emptySet()));
        int count = announcements.size() + countNewNotices(service, path, lastSeen, records);
        ui(target, () -> noticeButton.setText(count == 0
            ? "Thông báo" : "Thông báo (" + count + " mới)"));
      } catch (Exception error) {
        LogUtils.w(TAG, error, "Forum notice count failed");
      }
    });
  }

  private static int countNewNotices(
      VpsStore service, String path, String lastSeen, JSONObject records) throws Exception {
    int count = 0;
    String before = null;
    for (;;) {
      List<String> keys = noticeKeys(records);
      for (String key : keys) {
        if (key.equals(before)) continue;
        if (key.compareTo(lastSeen) <= 0) return count;
        if (isForumNotice(records.optJSONObject(key))) count++;
      }
      if (keys.size() < 100) return count;
      String oldest = keys.get(keys.size() - 1);
      if (oldest.equals(before)) return count;
      before = oldest;
      records = service.recent(path, "$key", 100, before);
    }
  }

  private static List<String> noticeKeys(JSONObject records) {
    List<String> keys = new ArrayList<>();
    records.keys().forEachRemaining(keys::add);
    keys.sort(Collections.reverseOrder());
    return keys;
  }

  private static boolean isForumNotice(JSONObject entry) {
    if (entry == null || !ForumProtocol.validId(entry.optString("topic"))) return false;
    String kind = entry.optString("kind");
    return "reply".equals(kind) || "mention".equals(kind);
  }

  private static Set<String> announcementVersions(JSONObject announcements) {
    Set<String> versions = new HashSet<>();
    announcements.keys().forEachRemaining(id -> {
      JSONObject item = announcements.optJSONObject(id);
      if (ForumProtocol.validId(id) && item != null) {
        versions.add(id + ":" + item.optLong("createdAt"));
      }
    });
    return versions;
  }

  private void markNoticesSeen(String uid, JSONObject records, Set<String> announcements) {
    String key = "notice:" + uid;
    SharedPreferences state = readState();
    String previous = state.getString(key, "");
    List<String> keys = noticeKeys(records);
    String newest = keys.isEmpty() || keys.get(0).compareTo(previous) <= 0 ? previous : keys.get(0);
    state.edit().putString(key, newest).putStringSet("announcements:" + uid, announcements).apply();
  }

  private static String noticeAuthor(
      VpsStore service, JSONObject entry, Map<String, String> names) {
    String uid = entry.optString("by");
    if (!ForumProtocol.validUid(uid)) return "Thành viên";
    return names.computeIfAbsent(uid, key -> {
      try {
        String name = service.get("forumProfiles/" + key).optString("name").trim();
        if (!name.isEmpty()) return name;
      } catch (Exception error) {
        LogUtils.w(TAG, error, "Forum notice author lookup failed");
      }
      return "Thành viên";
    });
  }

  private void notices() {
    screen = 1;
    page("Thông báo");
    int target = generation;
    work(() -> {
      VpsStore service = Enrollment.service(this);
      String uid = service.uid();
      JSONObject records = service.recent("forumNotices/" + uid, "$key", 40, null);
      JSONObject announcements = service.get("forumAnnouncements");
      lastNoticesSig = noticeKeys(records).toString() + "|" + announcements.toString();
      Set<String> versions = announcementVersions(announcements);
      Map<String, String> names = new HashMap<>();
      List<String> topics = new ArrayList<>();
      List<String> labels = new ArrayList<>();
      for (String key : noticeKeys(records)) {
        JSONObject entry = records.optJSONObject(key);
        if (!isForumNotice(entry)) continue;
        topics.add(entry.optString("topic"));
        labels.add(noticeAuthor(service, entry, names) + ("mention".equals(entry.optString("kind"))
            ? " đã nhắc đến bạn" : " đã trả lời bạn"));
      }
      announcements.keys().forEachRemaining(id -> {
        if (ForumProtocol.validId(id) && announcements.optJSONObject(id) != null) {
          topics.add(id);
          labels.add("Thông báo quan trọng");
        }
      });
      ui(target, () -> {
        for (int i = 0; i < topics.size(); i++) {
          String id = topics.get(i);
          button(labels.get(i), () -> thread(id, null));
        }
        if (topics.isEmpty()) setStatusText("Không có thông báo.");
        markNoticesSeen(uid, records, versions);
      });
    });
  }
}
