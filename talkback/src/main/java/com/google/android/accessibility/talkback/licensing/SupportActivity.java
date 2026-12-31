package com.google.android.accessibility.talkback.licensing;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import com.google.android.accessibility.talkback.BuildConfig;
import com.google.android.accessibility.talkback.report.DiagnosticsExport;
import com.google.android.accessibility.utils.widget.AccessibleSpinner;
import io.meridian.licensing.PrivateLogFiles;
import io.meridian.licensing.SupportAttachment;
import io.meridian.licensing.SupportInbox;
import io.meridian.licensing.SupportProtocol;
import io.meridian.licensing.VpsStore;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import org.json.JSONObject;

public final class SupportActivity extends Activity {
  private LinearLayout root;
  private TextView status;
  private TextView detailsLabel;
  private EditText summaryInput, detailsInput;
  private CheckBox attach;
  private Spinner typeSpinner, categorySpinner;
  private Button send;
  private String snapshotFile = "", replyTicket;
  private JSONObject replyHeader;
  private boolean editing, preparing, logReady, submitting;
  private int screen, generation;
  private boolean allHistory, listening, staffView;
  private boolean pendingCompose, pendingLatestLog;
  private int inboxPage;
  private final BroadcastReceiver updates = new BroadcastReceiver() {
    @Override public void onReceive(Context context, Intent intent) {
      if (editing || submitting) return;
      if (screen == 0) home(allHistory, inboxPage);
      else if (screen == 1 && replyTicket != null) thread(replyTicket, null);
    }
  };
  private final ThreadLocal<Integer> sourceGeneration = new ThreadLocal<>();

  @Override public void onCreate(Bundle saved) {
    super.onCreate(saved);
    if (!ApkSignatureVerifier.isOfficial(this)) {
      page("Nhật ký và báo lỗi"); setStatus("Bản cài đặt chưa được xác thực."); return;
    }
    if (saved != null && saved.getBoolean("submitting")) queue();
    else if (saved != null && saved.getBoolean("editing")) {
      try {
        JSONObject header = saved.containsKey("replyHeader") ? new JSONObject(saved.getString("replyHeader")) : null;
        compose(saved.getBoolean("attached"), saved.getString("replyTicket"), header, saved);
      } catch (Exception e) { home(); }
    } else if (getIntent().hasExtra(SupportNotifications.TICKET)) {
      page("Trao đổi hỗ trợ");
      thread(getIntent().getStringExtra(SupportNotifications.TICKET), null);
    } else if (getIntent().getBooleanExtra("compose", false)) {
      pendingLatestLog = getIntent().getBooleanExtra("latestLog", false);
      if (AccountSession.isCachedDeveloper(this)) {
        pendingCompose = true;
        home();
      } else {
        compose(pendingLatestLog, null, null, null);
      }
    } else home();
  }

  @Override protected void onResume() {
    super.onResume();
    HelpCenterUnreadStore.clear(this, HelpCenterUnreadStore.BUCKET_SUPPORT);
    SupportClient.opened(this);
    if (!listening) {
      ContextCompat.registerReceiver(this, updates, new IntentFilter(SupportNotifications.UPDATED),
          ContextCompat.RECEIVER_NOT_EXPORTED);
      listening = true;
    }
    String active = snapshotFile;
    SupportClient.LOCAL.execute(() -> { try { new SupportStore(this).pruneLogs(active); } catch (Exception ignored) {} });
    if (!editing && !submitting) {
      if (screen == 0) home(allHistory, inboxPage);
      else if (screen == 3) queue();
    }
  }

  @Override protected void onPause() {
    super.onPause();
    if (listening) { unregisterReceiver(updates); listening = false; }
  }

  @Override protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    String ticket = intent.getStringExtra(SupportNotifications.TICKET);
    if (ticket != null && ticket.matches("[0-9]{13}-[0-9a-f]{20}")) {
      if (editing) {
        new AlertDialog.Builder(this).setMessage("Mở cập nhật hỗ trợ và bỏ nội dung đang soạn?")
            .setPositiveButton("Mở cập nhật", (dialog, which) -> { editing = false; discard(snapshotFile); thread(ticket, null); })
            .setNegativeButton("Tiếp tục soạn", null).show();
      } else thread(ticket, null);
    }
  }

  @Override protected void onDestroy() {
    if (isFinishing() && editing && !submitting) discard(snapshotFile);
    super.onDestroy();
  }

  @Override protected void onSaveInstanceState(Bundle out) {
    super.onSaveInstanceState(out);
    if (!editing) return;
    out.putBoolean("editing", true);
    out.putBoolean("submitting", submitting);
    out.putBoolean("attached", attach != null && attach.isChecked());
    out.putString("summary", summaryInput == null ? "" : summaryInput.getText().toString());
    out.putString("details", detailsInput == null ? "" : detailsInput.getText().toString());
    out.putInt("type", typeSpinner == null ? 0 : typeSpinner.getSelectedItemPosition());
    out.putInt("category", categorySpinner == null ? 0 : categorySpinner.getSelectedItemPosition());
    out.putString("snapshotFile", snapshotFile);
    out.putString("replyTicket", replyTicket);
    if (replyHeader != null) out.putString("replyHeader", replyHeader.toString());
  }

  private void ui(Runnable action) {
    Integer expected = sourceGeneration.get();
    runOnUiThread(() -> {
      if (!isFinishing() && !isDestroyed() && (expected == null || expected == generation)) action.run();
    });
  }

  private interface Work { void run() throws Exception; }
  private void work(Work action) { work(SupportClient.WORKER, action); }

  private void work(java.util.concurrent.ExecutorService executor, Work action) {
    int expected = generation;
    executor.execute(() -> {
      sourceGeneration.set(expected);
      try { action.run(); }
      catch (Exception e) { ui(() -> setStatus(SupportClient.error(e))); }
      finally { sourceGeneration.remove(); }
    });
  }

  private void discard(String id) {
    if (id == null || id.isEmpty()) return;
    SupportClient.LOCAL.execute(() -> { try { new SupportStore(this).discardLog(id); } catch (Exception ignored) {} });
  }

  private void page(String title) {
    if (editing && !submitting) discard(snapshotFile);
    generation++; editing = false; snapshotFile = "";
    ScrollView scroll = new ScrollView(this);
    root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
    int padding = (int) (20 * getResources().getDisplayMetrics().density);
    root.setPadding(padding, padding, padding, padding); scroll.addView(root); setContentView(scroll);
    TextView heading = text(title);
    heading.setTextSize(22);
    heading.setTextIsSelectable(false);
    ViewCompat.setAccessibilityHeading(heading, true);
    status = text("");
    status.setTextIsSelectable(false);
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    status.setVisibility(View.GONE);
  }

  private void setStatus(String value) {
    if (status == null) return;
    String textValue = value == null ? "" : value.trim();
    status.setText(textValue);
    status.setVisibility(textValue.isEmpty() ? View.GONE : View.VISIBLE);
  }

  private TextView text(String value) {
    TextView view = new TextView(this); view.setText(value); view.setTextSize(16);
    view.setPadding(0, 10, 0, 10); view.setTextIsSelectable(true); root.addView(view); return view;
  }

  private Button button(String title, Runnable action) {
    Button button = new Button(this); button.setAllCaps(false); button.setText(title);
    button.setOnClickListener(v -> action.run()); root.addView(button); return button;
  }

  private EditText field(String title, String value, int limit, boolean multiline) {
    TextView label = text(title); label.setTextIsSelectable(false);
    EditText input = new EditText(this); input.setId(View.generateViewId()); label.setLabelFor(input.getId());
    input.setInputType(InputType.TYPE_CLASS_TEXT | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
    input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)}); input.setText(value); root.addView(input); return input;
  }

  private String date(long value) { return DateFormat.getDateTimeInstance().format(new Date(value)); }

  private void home() { home(false, 0); }

  private void home(boolean history, int pageNumber) {
    home(history, pageNumber, AccountSession.isCachedDeveloper(this));
  }

  private void home(boolean history, int pageNumber, boolean cachedStaff) {
    allHistory = history;
    inboxPage = pageNumber;
    page(cachedStaff
        ? (history ? "Toàn bộ thư báo lỗi và nhật ký" : "Thư báo lỗi và nhật ký người dùng")
        : (history ? "Toàn bộ lịch sử hỗ trợ" : "Hộp thư hỗ trợ"));
    screen = 0;
    if (!cachedStaff) {
      button("Hàng chờ gửi", this::queue);
    }
    if (!SupportNotifications.enabled(this)) {
      button("Bật thông báo hỗ trợ trong cài đặt Android", () -> {
        try {
          startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
              .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName()));
        } catch (android.content.ActivityNotFoundException unavailable) {
          setStatus("Hãy mở cài đặt Android và bật thông báo cho Meridian.");
        }
      });
    }
    button(cachedStaff
        ? (history ? "Thư chưa xử lý" : "Toàn bộ thư báo lỗi và nhật ký")
        : (history ? "Thư chưa hoàn tất" : "Toàn bộ lịch sử hỗ trợ"), () -> home(!history, 0));
    setStatus("");
    work(() -> {
      VpsStore service = Enrollment.support(this);
      boolean isStaff = isSupportStaff(service);
      AccountSession.setCachedDeveloper(this, isStaff);
      staffView = isStaff;
      boolean showStaff = isStaff;
      JSONObject items;
      if (showStaff) {
        JSONObject idx = service.get("supportIndex");
        JSONObject states = new JSONObject();
        try { states = service.get("supportStates"); } catch (Exception ignored) {}
        items = new JSONObject();
        for (java.util.Iterator<String> it = idx.keys(); it.hasNext();) {
          String k = it.next();
          JSONObject row = idx.optJSONObject(k);
          if (row == null) continue;
          JSONObject merged = new JSONObject(row.toString());
          JSONObject st = states.optJSONObject(k);
          if (st != null && st.has("state")) merged.put("status", st.optString("state", "new"));
          items.put(k, merged);
        }
      } else {
        items = service.get("supportUsers/" + service.uid());
      }
      List<String> keys = SupportInbox.newest(items);
      if (!history) keys.removeIf(key -> "resolved".equals(items.optJSONObject(key).optString("status")));
      int visiblePage = Math.min(Math.max(0, pageNumber), Math.max(0, (keys.size() - 1) / 20));
      int start = visiblePage * 20;
      java.util.Map<String, String> ownerNames = new java.util.HashMap<>();
      if (showStaff) {
        for (int index = start; index < Math.min(start + 20, keys.size()); index++) {
          JSONObject row = items.optJSONObject(keys.get(index));
          if (row == null) continue;
          String ownerUid = row.optString("owner", "");
          if (ownerUid.isEmpty() || ownerNames.containsKey(ownerUid)) continue;
          String resolved = "";
          try { resolved = service.get("forumProfiles/" + ownerUid).optString("name", "").trim(); } catch (Exception ignored) {}
          ownerNames.put(ownerUid, resolved);
        }
      }
      ui(() -> {
        if (screen != 0 || editing) return;
        inboxPage = visiblePage;
        if (pendingCompose) {
          pendingCompose = false;
          if (!isStaff) {
            compose(pendingLatestLog, null, null, null);
            return;
          }
        }
        if (isStaff != cachedStaff) {
          home(history, visiblePage, isStaff);
          return;
        }
        for (int index = start; index < Math.min(start + 20, keys.size()); index++) {
          String id = keys.get(index);
          JSONObject item = items.optJSONObject(id);
          String ownerUid = item.optString("owner", "");
          String ownerDisplay = ownerNames.getOrDefault(ownerUid, "");
          if (ownerDisplay.isEmpty()) ownerDisplay = ownerUid;
          String ownerSuffix = showStaff && !ownerDisplay.isEmpty() ? " · " + ownerDisplay : "";
          button(SupportProtocol.typeName(item.optString("type")) + ": " + item.optString("subject")
              + " · " + SupportProtocol.stateName(item.optString("status", "new"))
              + ownerSuffix
              + " · " + date(SupportInbox.activityAt(item)), () -> thread(id, null));
        }
        if (keys.isEmpty()) text("Chưa có yêu cầu trong danh sách này.");
        if (start > 0) button("Phản hồi mới hơn", () -> home(history, Math.max(0, visiblePage - 1)));
        if (start + 20 < keys.size()) button("Phản hồi cũ hơn", () -> home(history, visiblePage + 1));
      });
    });
  }

  private void thread(String id, String before) {
    generation++; screen = 1; setStatus("");
    work(() -> {
      VpsStore service = Enrollment.support(this);
      String myUid = service.uid();
      boolean isStaff = isSupportStaff(service);
      AccountSession.setCachedDeveloper(this, isStaff);
      JSONObject header = service.get("supportIndex/" + id);
      JSONObject publicState = new JSONObject();
      try { publicState = service.get("supportUsers/" + myUid + "/" + id); } catch (Exception ignored) {}
      if (isStaff) {
        try {
          JSONObject st = service.get("supportStates/" + id);
          if (st.has("state")) publicState.put("status", st.optString("state", "new"));
        } catch (Exception ignored) {}
      }
      String ownerUid = header.optString("owner", "");
      String ownerDisplay = ownerUid;
      if (!ownerUid.isEmpty()) {
        try {
          String resolvedOwner = service.get("forumProfiles/" + ownerUid).optString("name", "").trim();
          if (!resolvedOwner.isEmpty()) ownerDisplay = resolvedOwner;
        } catch (Exception ignored) {}
      }
      final String finalOwnerDisplay = ownerDisplay;
      final JSONObject finalState = publicState;
      JSONObject messages = service.recent("supportMessages/" + id, "$key", 11, before);
      java.util.Map<String,String> badges = new java.util.HashMap<>();
      java.util.Map<String,String> senderNames = new java.util.HashMap<>();
      for (java.util.Iterator<String> keys = messages.keys(); keys.hasNext();) {
        JSONObject entry = messages.optJSONObject(keys.next());
        if (entry == null) continue;
        String from = entry.optString("uid");
        if (from.isEmpty()) continue;
        if (!badges.containsKey(from)) {
          String badge = "";
          try {
            String role = service.get("forumPublicRoles/" + from).optString("badge");
            if ("developer".equals(role)) badge = " · Thẻ Nhà phát triển";
            else if ("moderator".equals(role)) badge = " · Thẻ Quản trị viên";
          } catch (Exception ignored) {}
          badges.put(from, badge);
        }
        if (!senderNames.containsKey(from)) {
          String resolved = "";
          try { resolved = service.get("forumProfiles/" + from).optString("name", "").trim(); } catch (Exception ignored) {}
          senderNames.put(from, resolved);
        }
      }
      ui(() -> {
        if (editing) return;
        page(header.optString("subject", "Trao đổi hỗ trợ")); screen = 1;
        if (isStaff) {
          button("Quay lại thư báo lỗi và nhật ký", () -> home(allHistory, inboxPage));
        }
        String category = header.optString("category", "").trim();
        String info = "Mã phản hồi: " + id
            + "\nTrạng thái: " + SupportProtocol.stateName(finalState.optString("status", "new"));
        if (!category.isEmpty()) {
          info += "\nDanh mục: " + category;
        }
        if (isStaff && !finalOwnerDisplay.isEmpty()) {
          info += "\nNgười gửi: " + finalOwnerDisplay;
        }
        text(info);
        List<String> ids = SupportProtocol.keys(messages); if (before != null) ids.remove(before);
        if (ids.size() > 10) ids = new ArrayList<>(ids.subList(0, 10));
        String oldest = ids.isEmpty() ? null : ids.get(ids.size() - 1);
        Collections.reverse(ids);
        for (String messageId : ids) {
          JSONObject message = messages.optJSONObject(messageId); if (message == null) continue;
          String from = message.optString("uid");
          String badge = badges.getOrDefault(from, "");
          String displayName = senderNames.getOrDefault(from, "");
          if (displayName.isEmpty()) displayName = message.optString("name", "").trim();
          String author;
          if ("staff".equals(message.optString("kind"))) {
            String staffName = displayName.isEmpty() ? "Nhà phát triển" : displayName;
            author = "Hỗ trợ: " + staffName + badge;
          } else if (myUid.equals(from)) {
            author = (displayName.isEmpty() ? "Bạn" : displayName + " (Bạn)") + badge;
          } else {
            author = (displayName.isEmpty() ? "Người dùng" : displayName) + badge;
          }
          text(author + " · " + date(message.optLong("createdAt")) + "\n" + message.optString("text"));
          if (SupportAttachment.present(message)) {
            if (isStaff) {
              long logBytes = message.optLong("logBytes", 0L);
              String viewLabel = logBytes > 0
                  ? "Xem nhật ký (" + Math.max(1L, logBytes / 1024L) + " KB)"
                  : "Xem nhật ký đã gửi";
              LinearLayout logRow = new LinearLayout(this);
              logRow.setOrientation(LinearLayout.HORIZONTAL);
              Button viewBtn = new Button(this);
              viewBtn.setAllCaps(false);
              viewBtn.setText(viewLabel);
              viewBtn.setOnClickListener(v -> receivedLog(id, messageId, message));
              LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
              logRow.addView(viewBtn, lp1);
              Button dlBtn = new Button(this);
              dlBtn.setAllCaps(false);
              dlBtn.setText("Tải xuống nhật ký");
              dlBtn.setOnClickListener(v -> downloadReceivedLog(id, messageId, message));
              LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
              logRow.addView(dlBtn, lp2);
              root.addView(logRow);
            } else {
              TextView attachedNote = text("Đã đính kèm nhật ký");
              attachedNote.setTextIsSelectable(false);
            }
          }
        }
        if (ids.isEmpty()) text("Nội dung đang được đồng bộ.");
        if (isStaff) {
          EditText replyInput = field("Phản hồi", "", SupportProtocol.TEXT_LIMIT, true);
          button("Gửi trả lời", () -> sendStaffReply(id, header, replyInput.getText().toString().trim()));
          button("Đánh dấu Đang xử lý", () -> updateStaffState(id, header, "working"));
          button("Đánh dấu Đã hoàn tất", () -> updateStaffState(id, header, "resolved"));
          button("Đánh dấu Cần thêm thông tin", () -> updateStaffState(id, header, "need_info"));
        } else {
          button("Trả lời", () -> compose(false, id, header, null));
        }
        button("Tải tin nhắn mới nhất", () -> thread(id, null));
        if (oldest != null && ids.size() == 10) button("Tin nhắn cũ hơn", () -> thread(id, oldest));
        button("Về hộp thư", () -> home(allHistory, inboxPage));
      });
    });
  }

  private void compose(boolean latestLog, String ticket, JSONObject header, Bundle saved) {
    String pageTitle = ticket != null
        ? "Trả lời hỗ trợ"
        : (latestLog ? "Gửi nhật ký cho nhà phát triển" : "Gửi báo lỗi hoặc đóng góp ý kiến");
    page(pageTitle);
    editing = true; screen = 2; replyTicket = ticket; replyHeader = header;
    snapshotFile = saved == null ? "" : saved.getString("snapshotFile", "");
    logReady = !snapshotFile.isEmpty(); preparing = false; submitting = false;
    typeSpinner = null; categorySpinner = null; summaryInput = null; detailsInput = null; detailsLabel = null;

    if (ticket == null) {
      TextView typeLabel = text("Loại gửi"); typeLabel.setTextIsSelectable(false);
      typeSpinner = new AccessibleSpinner(this);
      typeSpinner.setId(View.generateViewId());
      typeLabel.setLabelFor(typeSpinner.getId());
      typeSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
          SupportProtocol.TYPE_OPTIONS));
      root.addView(typeSpinner);

      TextView categoryLabel = text("Danh mục"); categoryLabel.setTextIsSelectable(false);
      categorySpinner = new AccessibleSpinner(this);
      categorySpinner.setId(View.generateViewId());
      categoryLabel.setLabelFor(categorySpinner.getId());
      root.addView(categorySpinner);

      int initialType = saved != null ? saved.getInt("type", 0) : (latestLog ? 1 : 0);
      int initialCategory = saved != null ? saved.getInt("category", 0) : 0;

      summaryInput = field("Mô tả", saved == null ? "" : saved.getString("summary", ""), 140, false);

      detailsLabel = text("Mô tả chi tiết"); detailsLabel.setTextIsSelectable(false);
      detailsInput = new EditText(this);
      detailsInput.setId(View.generateViewId());
      detailsLabel.setLabelFor(detailsInput.getId());
      detailsInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
      detailsInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6000)});
      detailsInput.setText(saved == null ? "" : saved.getString("details", ""));
      root.addView(detailsInput);

      updateCategoryOptions(initialType, initialCategory);
      final int[] lastType = {initialType};
      typeSpinner.setSelection(initialType, false);
      typeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
        @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
          if (position != lastType[0]) {
            lastType[0] = position;
            updateCategoryOptions(position, 0);
          }
        }
        @Override public void onNothingSelected(AdapterView<?> parent) {}
      });
    } else {
      detailsInput = field("Nội dung trả lời", saved == null ? "" : saved.getString("details", ""), 6000, true);
    }

    attach = new CheckBox(this);
    attach.setText("Đính kèm nhật ký");
    root.addView(attach);

    send = button("Gửi", this::send);

    attach.setOnCheckedChangeListener((buttonView, checked) -> {
      send.setEnabled(!checked || logReady);
      if (checked && !logReady) prepareLog();
    });
    attach.setChecked(saved != null ? saved.getBoolean("attached", false) : latestLog);

    String accUser = AccountSession.username(this);
    if (accUser.isEmpty()) {
      send.setEnabled(false);
      setStatus("Hãy đăng nhập tài khoản Meridian trước khi gửi.");
    }
  }

  private void updateCategoryOptions(int typePos, int selectedCategory) {
    String code = (typePos >= 0 && typePos < SupportProtocol.TYPE_CODES.length)
        ? SupportProtocol.TYPE_CODES[typePos] : "";
    String[] categories = SupportProtocol.categoriesForType(code);
    if (categorySpinner != null) {
      categorySpinner.setAdapter(new ArrayAdapter<>(this,
          android.R.layout.simple_spinner_dropdown_item, categories));
      int safeIndex = (selectedCategory >= 0 && selectedCategory < categories.length) ? selectedCategory : 0;
      categorySpinner.setSelection(safeIndex, false);
    }
    if (detailsLabel != null) {
      if ("bug".equals(code)) {
        detailsLabel.setText("Các bước tái hiện lỗi");
      } else if ("feedback".equals(code)) {
        detailsLabel.setText("Chi tiết mong muốn");
      } else {
        detailsLabel.setText("Mô tả chi tiết");
      }
    }
  }

  private void prepareLog() {
    if (preparing) return;
    preparing = true; setStatus("Đang chuẩn bị nhật ký...");
    int expected = generation;
    SupportClient.WORKER.execute(() -> {
      try {
        String result = new SupportStore(this).logs().write(destination ->
            DiagnosticsExport.INSTANCE.writeExportZip(getApplicationContext(), destination,
                "meridian-diagnostics.txt", DiagnosticsExport.EXPORT_BYTES));
        runOnUiThread(() -> {
          if (isFinishing() || isDestroyed() || generation != expected) { discard(result); return; }
          discard(snapshotFile); snapshotFile = result; logReady = true; preparing = false; send.setEnabled(true);
          setStatus("Đã sẵn sàng đính kèm nhật ký.");
        });
      } catch (Exception e) {
        runOnUiThread(() -> {
          if (isFinishing() || isDestroyed() || generation != expected) return;
          preparing = false; attach.setChecked(false); send.setEnabled(true);
          setStatus(e instanceof IllegalArgumentException ? e.getMessage() : "Không đọc được nhật ký.");
        });
      }
    });
  }

  private void send() {
    try {
      String accUser = AccountSession.username(this);
      if (accUser.isEmpty()) {
        setStatus("Hãy đăng nhập tài khoản Meridian trước khi gửi.");
        return;
      }
      if (attach.isChecked() && (!logReady || preparing)) {
        setStatus("Đang chuẩn bị nhật ký...");
        return;
      }
      String logFile = attach.isChecked() ? snapshotFile : "";
      String title;
      String body;
      String typeCode;
      String categoryName = "";
      if (replyTicket == null) {
        int typePos = typeSpinner == null ? 0 : typeSpinner.getSelectedItemPosition();
        int categoryPos = categorySpinner == null ? 0 : categorySpinner.getSelectedItemPosition();
        String summary = summaryInput == null ? "" : summaryInput.getText().toString().trim();
        String details = detailsInput == null ? "" : detailsInput.getText().toString().trim();
        if (typePos <= 0 || categoryPos <= 0 || summary.isEmpty() || details.isEmpty()) {
          setStatus("Hãy nhập đầy đủ thông tin");
          return;
        }
        typeCode = SupportProtocol.TYPE_CODES[typePos];
        categoryName = String.valueOf(categorySpinner.getSelectedItem());
        String rawTitle = "[" + categoryName + "] " + summary;
        title = SupportProtocol.text(rawTitle.length() > 160 ? rawTitle.substring(0, 160) : rawTitle, 160, true);
        String detailHeading = "bug".equals(typeCode) ? "Các bước tái hiện lỗi" : "Chi tiết mong muốn";
        body = "Danh mục: " + categoryName + "\nMô tả: " + summary + "\n\n" + detailHeading + ":\n" + details;
      } else {
        String replyText = detailsInput == null ? "" : detailsInput.getText().toString().trim();
        if (replyText.isEmpty()) {
          setStatus("Hãy nhập đầy đủ thông tin");
          return;
        }
        typeCode = replyHeader != null ? replyHeader.optString("type", "feedback") : "feedback";
        title = SupportProtocol.text(replyHeader != null ? replyHeader.optString("subject", "Trả lời hỗ trợ") : "Trả lời hỗ trợ", 160, true);
        body = replyText;
      }
      SupportProtocol.text(body, SupportProtocol.TEXT_LIMIT, true);
      JSONObject draft = new JSONObject()
          .put("ticket", replyTicket == null ? SupportProtocol.id() : replyTicket)
          .put("message", SupportProtocol.id())
          .put("name", accUser)
          .put("subject", title)
          .put("type", typeCode)
          .put("category", categoryName)
          .put("request", DeviceLicenseManager.recoveryRequest(this))
          .put("appVersion", BuildConfig.MERIDIAN_VERSION)
          .put("androidVersion", Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")")
          .put("text", body)
          .put("log", "")
          .put("logFile", logFile);
      send.setEnabled(false); submitting = true;
      int expected = generation;
      SupportClient.enqueue(this, draft, (saved, message) -> ui(() -> {
        if (generation != expected) { if (!saved) discard(logFile); return; }
        submitting = false;
        if (saved) queue(); else send.setEnabled(true);
        setStatus(message);
      }));
    } catch (Exception e) { setStatus(SupportClient.error(e)); }
  }

  private void preview(String value) {
    preview(value, null);
  }

  private void preview(String value, Runnable onDownload) {
    ScrollView scroll = new ScrollView(this); TextView text = new TextView(this);
    text.setText(value); text.setTextIsSelectable(true); text.setPadding(20, 20, 20, 20); scroll.addView(text);
    AlertDialog.Builder builder = new AlertDialog.Builder(this)
        .setTitle("Nhật ký chẩn đoán")
        .setView(scroll)
        .setPositiveButton("Đóng", null);
    if (onDownload != null) {
      builder.setNeutralButton("Tải xuống", (d, w) -> onDownload.run());
    }
    builder.show();
  }

  private void receivedLog(String ticket, String message, JSONObject entry) {
    if (!staffView && !AccountSession.isCachedDeveloper(this)) return;
    if (entry.optInt("logBytes") == 0) {
      preview(entry.optString("log"), () -> downloadReceivedLog(ticket, message, entry));
      return;
    }
    setStatus("Đang tải nhật ký đính kèm...");
    int expected = generation;
    work(() -> {
      String file = new SupportStore(this).logs().write(destination ->
          SupportAttachment.download(Enrollment.support(this), ticket, message, entry, destination));
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed() || generation != expected) { discard(file); return; }
        setStatus("");
        showLog(file, true, () -> downloadReceivedLog(ticket, message, entry));
      });
    });
  }

  private static boolean isZipFile(File file) {
    byte[] magic = new byte[4];
    try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
      return in.read(magic) == 4
          && magic[0] == 0x50 && magic[1] == 0x4B && magic[2] == 0x03 && magic[3] == 0x04;
    } catch (Exception ignored) {
      return false;
    }
  }

  private static String readLogPreviewText(File file) throws Exception {
    final int MAX_PREVIEW_BYTES = 128 * 1024;
    if (isZipFile(file)) {
      try (java.util.zip.ZipInputStream zin = new java.util.zip.ZipInputStream(new java.io.FileInputStream(file))) {
        java.util.zip.ZipEntry ze = zin.getNextEntry();
        if (ze == null) return "";
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        long total = 0;
        boolean truncated = false;
        while ((n = zin.read(buf)) > 0) {
          if (out.size() < MAX_PREVIEW_BYTES) {
            int take = Math.min(n, MAX_PREVIEW_BYTES - out.size());
            out.write(buf, 0, take);
          } else {
            truncated = true;
          }
          total += n;
        }
        String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
        if (truncated) {
          text += "\n\n... (Đã rút gọn để xem nhanh. Tổng dung lượng gốc: " + Math.max(1L, total / 1024L)
              + " KB — bấm Tải xuống để xem trọn tệp.)";
        }
        return text;
      }
    }
    byte[] data = new byte[(int) Math.min(file.length(), MAX_PREVIEW_BYTES)];
    try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
      int read = 0;
      while (read < data.length) {
        int n = in.read(data, read, data.length - read);
        if (n < 0) break;
        read += n;
      }
      String text = new String(data, 0, read, StandardCharsets.UTF_8);
      if (file.length() > MAX_PREVIEW_BYTES) {
        text += "\n\n... (Đã rút gọn để xem nhanh. Tổng dung lượng: " + Math.max(1L, file.length() / 1024L)
            + " KB — bấm Tải xuống để xem trọn tệp.)";
      }
      return text;
    }
  }

  private void downloadReceivedLog(String ticket, String message, JSONObject entry) {
    if (!staffView && !AccountSession.isCachedDeveloper(this)) return;
    setStatus("Đang tải nhật ký xuống thư mục Tải xuống...");
    int expected = generation;
    work(() -> {
      File temp = File.createTempFile("meridian-support-dl-", ".tmp", getCacheDir());
      try {
        if (entry.optInt("logBytes") == 0) {
          try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(entry.optString("log").getBytes(StandardCharsets.UTF_8));
          }
        } else {
          try (FileOutputStream out = new FileOutputStream(temp)) {
            SupportAttachment.download(Enrollment.support(this), ticket, message, entry, out);
          }
        }
        boolean zip = isZipFile(temp);
        String ext = zip ? ".zip" : ".txt";
        String mime = zip ? "application/zip" : "text/plain";
        String safeTicket = ticket.replaceAll("[^A-Za-z0-9_-]", "_");
        String fileName = "meridian-log-" + safeTicket + ext;
        String savedLocation = saveToDownloads(temp, fileName, mime);
        runOnUiThread(() -> {
          if (isFinishing() || isDestroyed() || generation != expected) return;
          setStatus("Đã tải xuống nhật ký: " + savedLocation);
        });
      } finally {
        temp.delete();
      }
    });
  }

  private String saveToDownloads(File source, String fileName, String mimeType) throws Exception {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      ContentValues values = new ContentValues();
      values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
      values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
      values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
      Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
      if (uri == null) throw new IllegalStateException("Không tạo được tệp trong thư mục Tải xuống.");
      try (java.io.FileInputStream in = new java.io.FileInputStream(source);
           OutputStream out = getContentResolver().openOutputStream(uri)) {
        if (out == null) throw new IllegalStateException("Không mở được tệp trong thư mục Tải xuống.");
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
      }
      return "Tải xuống/" + fileName;
    } else {
      File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
      if (!dir.exists()) dir.mkdirs();
      File dest = new File(dir, fileName);
      try (java.io.FileInputStream in = new java.io.FileInputStream(source);
           FileOutputStream out = new FileOutputStream(dest)) {
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
      }
      return dest.getAbsolutePath();
    }
  }

  private void showLog(String file, boolean deleteAfter) {
    showLog(file, deleteAfter, null);
  }

  private void showLog(String file, boolean deleteAfter, Runnable onDownload) {
    if (!staffView && !AccountSession.isCachedDeveloper(this)) return;
    int expected = generation;
    work(SupportClient.LOCAL, () -> {
      SupportStore store = new SupportStore(this);
      File temp = File.createTempFile("meridian-log-preview-", ".tmp", getCacheDir());
      String text;
      try {
        try (java.io.InputStream in = store.logs().source(file).open();
             FileOutputStream out = new FileOutputStream(temp)) {
          byte[] buf = new byte[16384];
          int n;
          while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        text = readLogPreviewText(temp);
      } finally {
        temp.delete();
        if (deleteAfter) store.discardLog(file);
      }
      runOnUiThread(() -> {
        if (!isFinishing() && !isDestroyed() && generation == expected) preview(text, onDownload);
      });
    });
  }

  private void queue() {
    page("Hàng chờ gửi"); screen = 3;
    button("Gửi lại ngay", () -> {
      setStatus("Đang thử gửi hàng chờ...");
      work(() -> { SupportClient.drain(this, () -> false); ui(this::queue); });
    });
    button("Về hộp thư", this::home);
    boolean isDev = staffView || AccountSession.isCachedDeveloper(this);
    work(SupportClient.LOCAL, () -> {
      JSONObject queue = new SupportStore(this).queue();
      ui(() -> {
        if (screen != 3 || editing) return;
        if (queue.length() == 0) text("Không có nội dung chờ gửi.");
        for (String id : SupportProtocol.keys(queue)) {
          JSONObject item = queue.optJSONObject(id); if (item == null) continue;
          boolean sending = SupportClient.sending(id);
          text(item.optString("subject") + (sending ? " · Đang gửi" : " · Chờ gửi")
              + (item.optString("error").isEmpty() ? "" : "\n" + item.optString("error")));
          button("Xem nội dung chờ gửi", () -> preview(item.optString("text")));
          if (isDev && !item.optString("logFile").isEmpty()) {
            button("Xem nhật ký chờ gửi", () -> showLog(item.optString("logFile"), false));
          }
          button("Hủy nội dung chờ gửi", () -> {
            int expected = generation;
            SupportClient.cancel(this, id, message -> ui(() -> {
              if (expected != generation) return;
              queue(); setStatus(message);
            }));
          }).setEnabled(!sending);
        }
      });
    });
  }

  private boolean isSupportStaff(VpsStore service) {
    try {
      if (service.flag("admins/" + service.uid())) return true;
    } catch (Exception ignored) {}
    try {
      return new ForumCommunityService(this).isOwner();
    } catch (Exception ignored) {
      return false;
    }
  }

  private void sendStaffReply(String ticketId, JSONObject header, String body) {
    if (body.isEmpty()) {
      setStatus("Hãy nhập đầy đủ thông tin");
      return;
    }
    setStatus("Đang gửi trả lời...");
    work(() -> {
      VpsStore service = Enrollment.support(this);
      String msgId = SupportProtocol.id();
      String sender = AccountSession.username(this);
      if (sender.isEmpty()) sender = "Nhà phát triển";
      SupportProtocol.publishReply(service, ticketId, msgId, sender, body);
      ui(() -> thread(ticketId, null));
    });
  }

  private void updateStaffState(String ticketId, JSONObject header, String chosen) {
    setStatus("Đang cập nhật trạng thái...");
    work(() -> {
      VpsStore service = Enrollment.support(this);
      String sender = AccountSession.username(this);
      if (sender.isEmpty()) sender = "Nhà phát triển";
      SupportProtocol.changeState(service, ticketId, chosen, sender);
      ui(() -> thread(ticketId, null));
    });
  }
}
