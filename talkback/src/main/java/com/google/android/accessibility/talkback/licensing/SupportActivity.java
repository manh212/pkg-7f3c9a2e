package com.google.android.accessibility.talkback.licensing;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import androidx.core.content.ContextCompat;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import com.google.android.accessibility.utils.widget.AccessibleSpinner;
import android.widget.TextView;
import com.google.android.accessibility.talkback.BuildConfig;
import com.google.android.accessibility.talkback.report.DiagnosticsExport;
import io.meridian.licensing.VpsStore;
import io.meridian.licensing.SupportProtocol;
import io.meridian.licensing.SupportAttachment;
import io.meridian.licensing.SupportInbox;
import io.meridian.licensing.PrivateLogFiles;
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
  private EditText name, subject, description, steps;
  private CheckBox attach;
  private Spinner type;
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
      page("Nhật ký và báo lỗi"); status.setText("Bản cài đặt chưa được xác thực."); return;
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
    out.putBoolean("editing", true); out.putBoolean("submitting", submitting); out.putBoolean("attached", attach.isChecked());
    out.putString("name", name.getText().toString()); out.putString("subject", subject.getText().toString());
    out.putString("description", description.getText().toString()); out.putString("steps", steps == null ? "" : steps.getText().toString());
    out.putInt("type", type.getSelectedItemPosition()); out.putString("snapshotFile", snapshotFile);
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
      catch (Exception e) { ui(() -> status.setText(SupportClient.error(e))); }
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
    TextView heading = text(title); heading.setTextSize(22);
    status = text("");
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
    EditText input = new EditText(this); input.setId(android.view.View.generateViewId()); label.setLabelFor(input.getId());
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
        ? (history ? "Toàn bộ thư báo lỗi & nhật ký" : "Thư báo lỗi & nhật ký người dùng")
        : (history ? "Toàn bộ lịch sử phản hồi" : "Hộp thư hỗ trợ"));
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
          status.setText("Hãy mở cài đặt Android và bật thông báo cho Meridian.");
        }
      });
    }
    button(cachedStaff
        ? (history ? "Thư chưa xử lý" : "Toàn bộ thư báo lỗi & nhật ký")
        : (history ? "Hộp thư hỗ trợ" : "Toàn bộ lịch sử phản hồi"), () -> home(!history, 0));
    status.setText("");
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
        status.setText(showStaff
            ? (history ? "Toàn bộ thư báo lỗi và nhật ký người dùng gửi đến, mới nhất trước." : "Thư báo lỗi và nhật ký người dùng chưa xử lý, mới nhất trước.")
            : (history ? "Toàn bộ yêu cầu, mới nhất trước." : "Các yêu cầu chưa hoàn tất, mới nhất trước."));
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
    generation++; screen = 1; status.setText("");
    work(() -> {
      VpsStore service = Enrollment.support(this);
      String myUid = service.uid();
      boolean isStaff = isSupportStaff(service);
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
          button("Quay lại Phản hồi & nhật ký", () -> home(allHistory, inboxPage));
        }
        String info = "Mã phản hồi: " + id
            + "\nTrạng thái: " + SupportProtocol.stateName(finalState.optString("status", "new"));
        if (!finalOwnerDisplay.isEmpty()) {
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
          }
        }
        if (ids.isEmpty()) text("Nội dung đang được đồng bộ.");
        if (isStaff) {
          EditText replyInput = new EditText(this);
          replyInput.setHint("Nhập nội dung trả lời người dùng...");
          replyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
          root.addView(replyInput);
          button("Gửi trả lời", () -> sendStaffReply(id, header, replyInput.getText().toString().trim()));
          button("Đánh dấu Đang xử lý", () -> updateStaffState(id, header, "working"));
          button("Đánh dấu Đã xong", () -> updateStaffState(id, header, "resolved"));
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
    page(ticket == null ? "Gửi góp ý, nhật ký hoặc báo lỗi" : "Trả lời hỗ trợ");
    editing = true; screen = 2; replyTicket = ticket; replyHeader = header;
    snapshotFile = saved == null ? "" : saved.getString("snapshotFile", ""); logReady = !snapshotFile.isEmpty(); preparing = false; submitting = false;
    name = field("Tên hiển thị", saved == null ? "" : saved.getString("name", ""), 80, false);
    TextView kindLabel = text("Loại phản hồi"); kindLabel.setTextIsSelectable(false);
    type = new AccessibleSpinner(this); type.setId(android.view.View.generateViewId()); kindLabel.setLabelFor(type.getId());
    type.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
        new String[]{"Góp ý", "Báo lỗi", "Nhật ký"})); root.addView(type);
    type.setSelection(saved != null ? saved.getInt("type", 0) : latestLog ? 2 : 0);
    subject = field("Tiêu đề", saved != null ? saved.getString("subject", "")
        : header != null ? header.optString("subject") : latestLog ? "Nhật ký mới nhất" : "", 160, false);
    subject.setEnabled(ticket == null); type.setEnabled(ticket == null);
    description = field("Nội dung hoặc mô tả lỗi", saved == null ? "" : saved.getString("description", ""), 6000, true);
    steps = ticket == null ? field("Các bước tái hiện lỗi, nếu biết", saved == null ? "" : saved.getString("steps", ""), 1800, true) : null;
    attach = new CheckBox(this); attach.setText("Đính kèm nhật ký chẩn đoán mới nhất"); root.addView(attach);
    text("Nhật ký được nén ZIP mức tối đa trước khi gửi (tối đa 50 MB). Tệp có thể chứa văn bản đã đọc, nội dung màn hình và thông tin cá nhân. Hãy xem trước và chỉ bấm Gửi nếu bạn đồng ý.");
    button("Xem trước nhật ký đính kèm", () -> { if (logReady) showLog(snapshotFile, false); else status.setText("Chọn đính kèm và chờ nhật ký được chuẩn bị."); });
    button("Chuẩn bị lại nhật ký", () -> {
      if (preparing || submitting) return;
      logReady = false; send.setEnabled(!attach.isChecked()); prepareLog();
    });
    send = button("Gửi", this::send);
    button("Hàng chờ gửi", this::queue); button("Về hộp thư", this::home);
    attach.setOnCheckedChangeListener((button, checked) -> {
      send.setEnabled(!checked || logReady);
      if (checked && !logReady) prepareLog();
    });
    attach.setChecked(latestLog);
    String accUser = AccountSession.username(this);
    if (!accUser.isEmpty()) {
      name.setText(accUser);
      name.setEnabled(false);
    } else {
      name.setText("");
      name.setEnabled(false);
      send.setEnabled(false);
      status.setText("Hãy đăng ký và đăng nhập tài khoản Meridian để gửi góp ý, báo lỗi hoặc nhật ký.");
    }
  }

  private void prepareLog() {
    if (preparing) return;
    preparing = true; status.setText("Đang chuẩn bị nhật ký mới nhất…");
    int expected = generation;
    SupportClient.WORKER.execute(() -> {
      try {
        String result = new SupportStore(this).logs().write(destination ->
            DiagnosticsExport.INSTANCE.writeExportZip(getApplicationContext(), destination,
                "meridian-diagnostics.txt", DiagnosticsExport.EXPORT_BYTES));
        runOnUiThread(() -> {
          if (isFinishing() || isDestroyed() || generation != expected) { discard(result); return; }
          discard(snapshotFile); snapshotFile = result; logReady = true; preparing = false; send.setEnabled(true);
          status.setText("Đã chuẩn bị nguyên bản nhật ký. Bạn có thể xem trước rồi bấm Gửi.");
        });
      } catch (Exception e) {
        runOnUiThread(() -> {
          if (isFinishing() || isDestroyed() || generation != expected) return;
          preparing = false; attach.setChecked(false); send.setEnabled(true);
          status.setText(e instanceof IllegalArgumentException ? e.getMessage() : "Chưa đọc được nhật ký. Chọn đính kèm để thử lại.");
        });
      }
    });
  }

  private void send() {
    try {
      String accUser = AccountSession.username(this);
      if (accUser.isEmpty()) {
        status.setText("Hãy đăng ký và đăng nhập tài khoản Meridian để gửi góp ý, báo lỗi hoặc nhật ký.");
        return;
      }
      String body = description.getText().toString().trim();
      if (steps != null && !steps.getText().toString().trim().isEmpty()) body += "\n\nCác bước tái hiện:\n" + steps.getText().toString().trim();
      String logFile = attach.isChecked() ? snapshotFile : "";
      SupportProtocol.text(body, SupportProtocol.TEXT_LIMIT, logFile.isEmpty());
      String title = SupportProtocol.text(subject.getText().toString(), 160, true);
      JSONObject draft = new JSONObject().put("ticket", replyTicket == null ? SupportProtocol.id() : replyTicket)
          .put("message", SupportProtocol.id()).put("name", accUser)
          .put("subject", title).put("type", replyHeader == null
              ? new String[]{"feedback", "bug", "log"}[type.getSelectedItemPosition()] : replyHeader.getString("type"))
          .put("request", DeviceLicenseManager.recoveryRequest(this)).put("appVersion", BuildConfig.MERIDIAN_VERSION)
          .put("androidVersion", Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")")
          .put("text", body).put("log", "").put("logFile", logFile);
      send.setEnabled(false); submitting = true;
      int expected = generation;
      SupportClient.enqueue(this, draft, (saved, message) -> ui(() -> {
        if (generation != expected) { if (!saved) discard(logFile); return; }
        submitting = false;
        if (saved) queue(); else send.setEnabled(true);
        status.setText(message);
      }));
    } catch (Exception e) { status.setText(SupportClient.error(e)); }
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
    if (entry.optInt("logBytes") == 0) {
      preview(entry.optString("log"), () -> downloadReceivedLog(ticket, message, entry));
      return;
    }
    status.setText("Đang tải nhật ký đính kèm...");
    int expected = generation;
    work(() -> {
      String file = new SupportStore(this).logs().write(destination ->
          SupportAttachment.download(Enrollment.support(this), ticket, message, entry, destination));
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed() || generation != expected) { discard(file); return; }
        status.setText("");
        showLog(file, true, () -> downloadReceivedLog(ticket, message, entry));
      });
    });
  }

  private static boolean isZipFile(File file) {
    byte[] magic = new byte[4];
    try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
      return in.read(magic) == 4
          && magic[0] == 0x50 && magic[1] == 0x4b && magic[2] == 0x03 && magic[3] == 0x04;
    } catch (Exception ignored) {
      return false;
    }
  }

  private static void copyFileToStream(File source, OutputStream out) throws Exception {
    byte[] buffer = new byte[64 * 1024];
    try (java.io.FileInputStream in = new java.io.FileInputStream(source)) {
      int n;
      while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
    }
  }

  private void downloadReceivedLog(String ticket, String message, JSONObject entry) {
    status.setText("Đang tải xuống nhật ký...");
    String safeTicket = ticket.replaceAll("[^A-Za-z0-9_-]", "");
    String safeMsg = message.replaceAll("[^A-Za-z0-9_-]", "");
    work(() -> {
      File tempFile = File.createTempFile("meridian-dl-", ".tmp", getCacheDir());
      String savedInfo;
      try {
        try (FileOutputStream tempOut = new FileOutputStream(tempFile)) {
          writeLogToStream(ticket, message, entry, tempOut);
        }
        boolean zip = isZipFile(tempFile);
        String fileName = "meridian-log-" + safeTicket + "-" + safeMsg + (zip ? ".zip" : ".txt");
        String mimeType = zip ? "application/zip" : "text/plain";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          ContentValues values = new ContentValues();
          values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
          values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
          values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
          Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
          if (uri == null) throw new IllegalStateException("Không tạo được tệp trong thư mục Tải xuống.");
          try (OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new IllegalStateException("Không mở được luồng ghi tệp.");
            copyFileToStream(tempFile, out);
          } catch (Exception e) {
            try { getContentResolver().delete(uri, null, null); } catch (Exception ignored) {}
            throw e;
          }
          savedInfo = "Đã lưu vào Tải xuống/" + fileName;
        } else {
          File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
          if (dir == null) dir = getFilesDir();
          if (!dir.exists()) dir.mkdirs();
          File outFile = new File(dir, fileName);
          try (FileOutputStream fos = new FileOutputStream(outFile)) {
            copyFileToStream(tempFile, fos);
          }
          savedInfo = "Đã lưu: " + outFile.getAbsolutePath();
        }
      } finally {
        tempFile.delete();
      }
      final String info = savedInfo;
      ui(() -> {
        status.setText(info);
        android.widget.Toast.makeText(this, info, android.widget.Toast.LENGTH_LONG).show();
      });
    });
  }

  private void writeLogToStream(String ticket, String message, JSONObject entry, OutputStream out)
      throws Exception {
    if (entry.optInt("logBytes") == 0) {
      String inlineLog = entry.optString("log", "");
      if (inlineLog.isEmpty()) throw new IllegalStateException("Nhật ký trống.");
      out.write(inlineLog.getBytes(StandardCharsets.UTF_8));
    } else {
      SupportAttachment.download(Enrollment.support(this), ticket, message, entry, out);
    }
  }

  private void showLog(String file, boolean temporary) {
    showLog(file, temporary, null);
  }

  private void showLog(String file, boolean temporary, Runnable onDownload) {
    LinearLayout column = new LinearLayout(this); column.setOrientation(LinearLayout.VERTICAL);
    TextView label = new TextView(this); column.addView(label);
    ScrollView scroll = new ScrollView(this); TextView content = new TextView(this);
    content.setTextIsSelectable(true); content.setTextSize(16); content.setPadding(16, 16, 16, 16); scroll.addView(content);
    column.addView(scroll, new LinearLayout.LayoutParams(-1, (int) (getResources().getDisplayMetrics().heightPixels * 0.45f)));
    Button previous = new Button(this), next = new Button(this);
    previous.setText("Trang nhật ký trước"); next.setText("Trang nhật ký tiếp theo"); column.addView(previous); column.addView(next);
    AlertDialog.Builder dialogBuilder = new AlertDialog.Builder(this)
        .setTitle("Nhật ký nguyên bản")
        .setView(column)
        .setPositiveButton("Đóng", null);
    if (onDownload != null) {
      dialogBuilder.setNeutralButton("Tải xuống", (d, w) -> onDownload.run());
    }
    AlertDialog dialog = dialogBuilder.create();
    int[] page = {0}; Runnable[] load = new Runnable[1];
    load[0] = () -> {
      previous.setEnabled(false); next.setEnabled(false); label.setText("Đang đọc trang nhật ký…");
      SupportClient.LOCAL.execute(() -> {
        try {
          String value = new SupportStore(this).logs().page(file, page[0]);
          runOnUiThread(() -> {
            if (!dialog.isShowing()) return;
            label.setText("Trang nhật ký " + (page[0] + 1));
            content.setText(value.substring(0, Math.min(value.length(), PrivateLogFiles.PAGE_CHARS)));
            scroll.scrollTo(0, 0); previous.setEnabled(page[0] > 0); next.setEnabled(value.length() > PrivateLogFiles.PAGE_CHARS);
          });
        } catch (Exception e) { runOnUiThread(() -> { if (dialog.isShowing()) label.setText("Không đọc được nhật ký. Hãy chuẩn bị hoặc tải lại tệp."); }); }
      });
    };
    previous.setOnClickListener(v -> { page[0]--; load[0].run(); }); next.setOnClickListener(v -> { page[0]++; load[0].run(); });
    if (temporary) dialog.setOnDismissListener(d -> discard(file));
    dialog.show(); load[0].run();
  }

  private void queue() {
    page("Hàng chờ gửi"); screen = 3;
    button("Về hộp thư", this::home);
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
          button("Xem nội dung chờ gửi", () -> preview(item.optString("text") + "\n\n" + item.optString("log")));
          if (!item.optString("logFile").isEmpty()) button("Xem nhật ký chờ gửi", () -> showLog(item.optString("logFile"), false));
          button("Hủy nội dung chờ gửi", () -> {
            int expected = generation;
            SupportClient.cancel(this, id, message -> ui(() -> {
              if (expected != generation) return;
              queue(); status.setText(message);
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
      status.setText("Hãy nhập nội dung trả lời.");
      return;
    }
    status.setText("Đang gửi trả lời...");
    work(() -> {
      VpsStore service = Enrollment.support(this);
      String msgId = SupportProtocol.id();
      String sender = AccountSession.username(this);
      if (sender.isEmpty()) sender = "Nhà phát triển";
      JSONObject msg = new JSONObject()
          .put("uid", service.uid())
          .put("kind", "staff")
          .put("name", sender)
          .put("text", body)
          .put("createdAt", VpsStore.timestamp());
      service.put("supportMessages/" + ticketId + "/" + msgId, msg);
      service.put("supportIndex/" + ticketId + "/lastAt", VpsStore.timestamp());
      String ownerUid = header.optString("owner");
      if (!ownerUid.isEmpty()) {
        try {
          service.patch("supportUsers/" + ownerUid + "/" + ticketId,
              new JSONObject().put("lastAt", VpsStore.timestamp()));
        } catch (Exception ignored) {}
      }
      ui(() -> thread(ticketId, null));
    });
  }

  private void updateStaffState(String ticketId, JSONObject header, String chosen) {
    status.setText("Đang cập nhật trạng thái...");
    work(() -> {
      VpsStore service = Enrollment.support(this);
      service.put("supportStates/" + ticketId,
          new JSONObject()
              .put("state", chosen)
              .put("by", service.uid())
              .put("updatedAt", VpsStore.timestamp()));
      String ownerUid = header.optString("owner");
      if (!ownerUid.isEmpty()) {
        try {
          service.patch("supportUsers/" + ownerUid + "/" + ticketId,
              new JSONObject().put("status", chosen).put("lastAt", VpsStore.timestamp()));
        } catch (Exception ignored) {}
      }
      ui(() -> thread(ticketId, null));
    });
  }
}
