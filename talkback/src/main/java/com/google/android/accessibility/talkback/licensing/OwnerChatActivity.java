package com.google.android.accessibility.talkback.licensing;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.meridian.licensing.VpsStore;
import io.meridian.licensing.ForumProtocol;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public final class OwnerChatActivity extends Activity {
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private LinearLayout root, chatLines;
  private TextView status, messageLabel;
  private EditText message;
  private Button send, inboxButton, backButton;
  private volatile String currentChatUid;
  private volatile String lastChatSignature = "";
  private boolean foreground;
  private final Handler autoRefresh = new Handler(Looper.getMainLooper());
  private final Runnable autoRefreshTask = new Runnable() {
    @Override public void run() {
      if (!foreground || isFinishing() || isDestroyed()) return;
      if (currentChatUid != null || (send != null && send.getVisibility() == View.VISIBLE)) {
        refresh(null, true);
      }
      autoRefresh.postDelayed(this, 10000);
    }
  };

  @Override public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ScrollView scroll = new ScrollView(this);
    root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    int padding = (int) (16 * getResources().getDisplayMetrics().density);
    root.setPadding(padding, padding, padding, padding);
    scroll.addView(root);
    setContentView(scroll);
    setTitle("Nhắn tin");
    status = text("");
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    messageLabel = text("Nội dung tin nhắn");
    message = new EditText(this);
    message.setId(View.generateViewId());
    message.setInputType(android.text.InputType.TYPE_CLASS_TEXT
        | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
    message.setMinLines(2);
    message.setMaxLines(5);
    message.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3000)});
    messageLabel.setLabelFor(message.getId());
    root.addView(message);
    send = button("Gửi tin nhắn", this::sendMessage);
    inboxButton = button("Hộp thư thành viên", () -> openInbox(null));
    inboxButton.setVisibility(View.GONE);
    backButton = button("Về danh sách tin nhắn", () -> {
      currentChatUid = null;
      backButton.setVisibility(View.GONE);
      setComposeVisible(false);
      setTitle("Tin nhắn người dùng");
      chatLines.removeAllViews();
      openInbox(null);
    });
    backButton.setVisibility(View.GONE);
    chatLines = new LinearLayout(this);
    chatLines.setOrientation(LinearLayout.VERTICAL);
    root.addView(chatLines);
    setComposeVisible(false);
    if (AccountSession.isCachedDeveloper(this)) {
      setTitle("Tin nhắn người dùng");
      status.setText("Đang tải danh sách tin nhắn…");
    } else if (AccountSession.username(this).isEmpty()) {
      status.setText("Hãy đăng ký và đăng nhập tài khoản Meridian trước khi nhắn tin với nhà phát triển.");
    } else {
      status.setText("Đang tải tin nhắn…");
    }
    checkOwnerAccess();
  }

  private TextView text(String value) {
    return text(root, value);
  }

  private TextView text(LinearLayout target, String value) {
    TextView item = new TextView(this);
    item.setTextSize(16);
    item.setText(value);
    item.setPadding(0, 8, 0, 8);
    target.addView(item);
    return item;
  }

  private Button button(String label, Runnable action) {
    return button(root, label, action);
  }

  private Button button(LinearLayout target, String label, Runnable action) {
    Button result = new Button(this);
    result.setText(label);
    result.setAllCaps(false);
    result.setOnClickListener(view -> action.run());
    target.addView(result);
    return result;
  }

  private void setComposeVisible(boolean visible) {
    int vis = visible ? View.VISIBLE : View.GONE;
    if (messageLabel != null) messageLabel.setVisibility(vis);
    if (message != null) message.setVisibility(vis);
    if (send != null) send.setVisibility(vis);
  }

  private void status(String value) {
    runOnUiThread(() -> {
      if (!isFinishing() && !isDestroyed()) status.setText(value);
    });
  }


  private void checkOwnerAccess() {
    worker.execute(() -> {
      boolean owner = AccountSession.isCachedDeveloper(this);
      try {
        owner = new ForumCommunityService(this).isOwner();
        AccountSession.setCachedDeveloper(this, owner);
      } catch (Exception ignored) {
        // Do not expose the forum-wide inbox to ordinary members.
      }
      boolean finalOwner = owner;
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        inboxButton.setVisibility(View.GONE);
        if (finalOwner) {
          if (currentChatUid == null) {
            setComposeVisible(false);
            backButton.setVisibility(View.GONE);
            setTitle("Tin nhắn người dùng");
            chatLines.removeAllViews();
            openInbox(null);
          }
        } else {
          setTitle("Nhắn tin với nhà phát triển");
          if (AccountSession.username(this).isEmpty()) {
            setComposeVisible(false);
            status.setText("Hãy đăng ký và đăng nhập tài khoản Meridian trước khi nhắn tin với nhà phát triển.");
          } else {
            setComposeVisible(true);
            refresh(null);
          }
        }
      });
    });
  }

  private void openInbox(Long before) {
    status("");
    worker.execute(() -> {
      try {
        if (!new ForumCommunityService(this).isOwner()) {
          throw new SecurityException("Không có quyền xem hộp thư diễn đàn.");
        }
        VpsStore service = Enrollment.service(this);
        JSONObject records = service.activity("forumChatIndex", 50, before);
        List<String> uids = new ArrayList<>();
        for (java.util.Iterator<String> it = records.keys(); it.hasNext();) {
          String uid = it.next();
          if (ForumProtocol.validUid(uid)) uids.add(uid);
        }
        uids.sort((left, right) -> Long.compare(
            records.optJSONObject(right).optLong("lastAt"),
            records.optJSONObject(left).optLong("lastAt")));
        List<String> labels = new ArrayList<>();
        List<String> buttonLabels = new ArrayList<>();
        long oldest = Long.MAX_VALUE;
        for (String uid : uids) {
          JSONObject index = records.optJSONObject(uid);
          long lastAt = index.optLong("lastAt", 0L);
          if (lastAt > 0) oldest = Math.min(oldest, lastAt);
          String name = "";
          try { name = service.get("forumProfiles/" + uid).optString("name", "").trim(); } catch (Exception ignored) {}
          String displayName = name.isEmpty() ? ("Thành viên · " + uid) : name;
          labels.add(displayName);
          String when = lastAt > 0 ? (" · " + DateFormat.getDateTimeInstance().format(new Date(lastAt))) : "";
          buttonLabels.add(displayName + when);
        }
        boolean more = records.length() >= 50 && oldest > 1;
        Long next = more ? oldest - 1 : null;
        runOnUiThread(() -> {
          if (isFinishing() || isDestroyed() || currentChatUid != null) return;
          setComposeVisible(false);
          backButton.setVisibility(View.GONE);
          setTitle("Tin nhắn người dùng");
          chatLines.removeAllViews();
          button(chatLines, "Làm mới danh sách tin nhắn", () -> openInbox(null));
          if (uids.isEmpty()) {
            status.setText("Chưa có tin nhắn nào từ người dùng.");
            return;
          }
          status.setText("Có " + uids.size() + " cuộc trò chuyện từ người dùng.");
          for (int i = 0; i < uids.size(); i++) {
            final String targetUid = uids.get(i);
            final String targetLabel = labels.get(i);
            button(chatLines, buttonLabels.get(i), () -> {
              currentChatUid = targetUid;
              backButton.setVisibility(View.VISIBLE);
              setComposeVisible(true);
              setTitle("Nhắn tin với " + targetLabel);
              chatLines.removeAllViews();
              refresh(null);
            });
          }
          if (more) {
            button(chatLines, "Xem cuộc trò chuyện cũ hơn", () -> openInbox(next));
          }
        });
      } catch (Exception error) {
        status(error instanceof VpsStore.PermissionDenied
            ? "VPS chưa cho phép tài khoản xem hộp thư diễn đàn."
            : "Không tải được hộp thư. Kiểm tra quyền và kết nối.");
      }
    });
  }

  private void refresh(String before) {
    refresh(before, false);
  }

  private void refresh(String before, boolean silent) {
    String selectedUid = currentChatUid;
    if (!silent) status("");
    worker.execute(() -> {
      try {
        VpsStore service = Enrollment.service(this);
        String uid = service.uid();
        String recipient = selectedUid == null ? uid : selectedUid;
        if (!uid.equals(recipient) && !new ForumCommunityService(this).isOwner()) {
          throw new SecurityException("Không có quyền xem cuộc trò chuyện.");
        }
        JSONObject records = service.recent("forumChats/" + recipient + "/messages",
            "$key", 30, before);
        List<String> ids = new ArrayList<>();
        for (java.util.Iterator<String> keys = records.keys(); keys.hasNext();) {
          String id = keys.next();
          if (ForumProtocol.validId(id)) ids.add(id);
        }
        Collections.sort(ids);
        String signature = recipient + "|" + String.valueOf(before) + "|" + ids + "|" + records.toString();
        if (silent && before == null && signature.equals(lastChatSignature)) {
          return;
        }
        String oldest = ids.isEmpty() ? null : ids.get(0);
        List<String> lines = new ArrayList<>();
        java.util.Map<String, String> names = new java.util.HashMap<>();
        String myAccountName = AccountSession.username(this);
        for (String id : ids) {
          JSONObject entry = records.optJSONObject(id);
          if (entry == null) continue;
          String from = entry.optString("from");
          String who;
          if (uid.equals(from)) {
            who = myAccountName.isEmpty() ? "Bạn" : (myAccountName + " (Bạn)");
          } else {
            who = names.get(from);
            if (who == null) {
              String name = entry.optString("name", "").trim();
              if (name.isEmpty()) {
                try { name = service.get("forumProfiles/" + from).optString("name", "").trim(); }
                catch (Exception ignored) {}
              }
              if (name.isEmpty()) name = "owner".equals(from) ? "Nhà phát triển" : "Tài khoản";
              String badge = "owner".equals(from) ? " · Nhà phát triển" : ForumCommunityService.publicBadge(service, from);
              who = name + badge;
              names.put(from, who);
            }
          }
          String when = DateFormat.getDateTimeInstance().format(new Date(entry.optLong("createdAt")));
          lines.add(who + ", " + when + ": " + entry.optString("text"));
        }
        runOnUiThread(() -> {
          if (isFinishing() || isDestroyed()
              || !Objects.equals(selectedUid, currentChatUid)) return;
          if (before == null) lastChatSignature = signature;
          chatLines.removeAllViews();
          if (lines.isEmpty()) text(chatLines, "Chưa có tin nhắn.");
          for (String line : lines) text(chatLines, line);
          if (oldest != null && ids.size() == 30) {
            button(chatLines, "Xem tin nhắn cũ hơn", () -> refresh(oldest));
          }
          status.setText("");
        });
      } catch (Exception error) {
        if (!silent) {
          status(error instanceof VpsStore.PermissionDenied
              ? "Chưa tải được tin nhắn. Thử lại."
              : "Chưa tải được tin nhắn. Kiểm tra Internet rồi thử lại.");
        }
      }
    });
  }

  private void sendMessage() {
    String accUser = AccountSession.username(this);
    if (accUser.isEmpty()) {
      status("Hãy đăng ký và đăng nhập tài khoản Meridian trước khi nhắn tin với nhà phát triển.");
      return;
    }
    String value;
    try { value = ForumProtocol.text(message.getText().toString(), 1, 3000, "Tin nhắn"); }
    catch (IllegalArgumentException error) { message.setError(error.getMessage()); return; }
    String selectedUid = currentChatUid;
    send.setEnabled(false);
    status("Đang gửi tin nhắn…");
    worker.execute(() -> {
      try {
        ForumCommunityService forum = new ForumCommunityService(this);
        forum.ensureCanWrite();
        VpsStore service = Enrollment.service(this);
        String uid = service.uid();
        String recipient = selectedUid == null ? uid : selectedUid;
        if (!uid.equals(recipient) && !forum.isOwner()) {
          throw new SecurityException("Không có quyền gửi tin nhắn đến thành viên này.");
        }
        String id = ForumProtocol.id();
        JSONObject payload = new JSONObject().put("from", uid).put("name", accUser).put("text", value)
            .put("createdAt", VpsStore.timestamp());
        service.put("forumChats/" + recipient + "/messages/" + id, payload);
        boolean indexed = true;
        try {
          JSONObject saved = service.get("forumChats/" + recipient + "/messages/" + id);
          service.put("forumChatIndex/" + recipient,
              new JSONObject().put("lastAt", saved.getLong("createdAt"))
                  .put("lastMessage", id).put("from", uid));
        } catch (Exception indexError) { indexed = false; }
        boolean finalIndexed = indexed;
        runOnUiThread(() -> {
          if (isFinishing() || isDestroyed()) return;
          send.setEnabled(true);
          message.setText("");
          status.setText(finalIndexed ? "Đã gửi tin nhắn."
              : "Đã gửi tin nhắn nhưng chưa cập nhật hộp thư.");
          if (Objects.equals(selectedUid, currentChatUid)) refresh(null);
        });
      } catch (Exception error) {
        runOnUiThread(() -> {
          if (isFinishing() || isDestroyed()) return;
          send.setEnabled(true);
          status.setText(error instanceof VpsStore.PermissionDenied
              ? "Không gửi được tin nhắn. Thử lại."
              : "Chưa gửi được tin nhắn. Kiểm tra Internet rồi thử lại.");
        });
      }
    });
  }

  @Override protected void onResume() {
    super.onResume();
    HelpCenterUnreadStore.clear(this, HelpCenterUnreadStore.BUCKET_CHAT);
    foreground = true;
    autoRefresh.removeCallbacks(autoRefreshTask);
    if (currentChatUid != null || (send != null && send.getVisibility() == View.VISIBLE)) {
      refresh(null, true);
    }
    autoRefresh.postDelayed(autoRefreshTask, 10000);
  }

  @Override protected void onPause() {
    foreground = false;
    autoRefresh.removeCallbacks(autoRefreshTask);
    super.onPause();
  }

  @Override protected void onDestroy() {
    foreground = false;
    autoRefresh.removeCallbacks(autoRefreshTask);
    worker.shutdownNow();
    super.onDestroy();
  }
}
