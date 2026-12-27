package com.google.android.accessibility.talkback.licensing;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public final class AdminAccountsActivity extends Activity {
  static final String EXTRA_DEV_ROLES_MODE = "dev_roles_mode";
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private LinearLayout body;
  private TextView status;
  private EditText searchInput;
  private boolean devRolesMode;
  private boolean isDeveloper;
  private boolean destroyed;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    devRolesMode = getIntent().getBooleanExtra(EXTRA_DEV_ROLES_MODE, false);
    String screenTitle = devRolesMode ? "Phân quyền vai trò" : "Quản lý tài khoản";
    setTitle(screenTitle);

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Color.parseColor("#F5F7FA"));
    int pad = dp(12);
    root.setPadding(pad, pad, pad, pad);

    LinearLayout top = new LinearLayout(this);
    top.setOrientation(LinearLayout.HORIZONTAL);
    TextView title = new TextView(this);
    title.setText(screenTitle);
    title.setTextSize(20);
    title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
    title.setTextColor(Color.parseColor("#111827"));
    title.setAccessibilityHeading(true);
    top.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
    Button close = new Button(this);
    close.setText("Đóng");
    close.setAllCaps(false);
    close.setOnClickListener(v -> finish());
    top.addView(close, new LinearLayout.LayoutParams(-2, -2));
    root.addView(top);

    LinearLayout searchRow = new LinearLayout(this);
    searchRow.setOrientation(LinearLayout.HORIZONTAL);
    searchInput = new EditText(this);
    searchInput.setHint("Tên đăng nhập");
    searchInput.setSingleLine(true);
    searchInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    searchRow.addView(searchInput, new LinearLayout.LayoutParams(0, -2, 1f));
    Button findBtn = new Button(this);
    findBtn.setText("Tìm");
    findBtn.setAllCaps(false);
    findBtn.setOnClickListener(v -> runSearch(searchInput.getText().toString().trim()));
    searchRow.addView(findBtn, new LinearLayout.LayoutParams(-2, -2));
    root.addView(searchRow);

    status = new TextView(this);
    status.setText("");
    status.setVisibility(View.GONE);
    status.setTextSize(14);
    status.setTextColor(Color.parseColor("#1F2937"));
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    status.setPadding(dp(10), dp(8), dp(10), dp(8));
    status.setBackground(cardBg("#FFFFFF", "#D1D5DB"));
    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
    slp.topMargin = dp(6);
    slp.bottomMargin = dp(6);
    root.addView(status, slp);

    ScrollView scroll = new ScrollView(this);
    body = new LinearLayout(this);
    body.setOrientation(LinearLayout.VERTICAL);
    scroll.addView(body);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
    setContentView(root);
  }

  @Override
  protected void onResume() {
    super.onResume();
    loadInitial();
  }

  private void loadInitial() {
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject me = ResellerPanelActivity.fetchMyRole(app);
        JSONObject caps = me.optJSONObject("capabilities");
        isDeveloper = caps != null && caps.optBoolean("developer_console", false);
        JSONObject res = AccountCenterApi.postOp(app, "admin_account_lookup", new JSONObject().put("query", ""));
        runOnUiThread(() -> {
          if (!destroyed) renderList(res.optJSONArray("accounts"));
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể tải danh sách tài khoản.";
        runOnUiThread(() -> {
          if (!destroyed) {
            body.removeAllViews();
            setStatus(msg);
            button("Thử lại", this::loadInitial);
          }
        });
      }
    });
  }

  private void runSearch(String query) {
    setStatus("");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject payload = new JSONObject();
        payload.put("query", query.toLowerCase(Locale.ROOT));
        JSONObject res = AccountCenterApi.postOp(app, "admin_account_lookup", payload);
        JSONObject detail = res.optJSONObject("detail");
        runOnUiThread(() -> {
          if (destroyed) return;
          if (detail != null) {
            renderDetail(detail);
          } else {
            renderList(res.optJSONArray("accounts"));
          }
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể tìm tài khoản.";
        runOnUiThread(() -> {
          if (!destroyed) setStatus(msg);
        });
      }
    });
  }

  private void openAccountDetail(String accountId) {
    setStatus("");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject payload = new JSONObject().put("account_id", accountId);
        JSONObject res = AccountCenterApi.postOp(app, "admin_account_lookup", payload);
        JSONObject detail = res.optJSONObject("detail");
        runOnUiThread(() -> {
          if (!destroyed && detail != null) renderDetail(detail);
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể tải hồ sơ tài khoản.";
        runOnUiThread(() -> {
          if (!destroyed) setStatus(msg);
        });
      }
    });
  }

  private void renderList(JSONArray list) {
    body.removeAllViews();
    if (list == null || list.length() == 0) {
      card("Không tìm thấy tài khoản.");
      return;
    }
    for (int i = 0; i < list.length(); i++) {
      JSONObject a = list.optJSONObject(i);
      if (a == null) continue;
      String id = a.optString("id");
      String label = a.optString("username") + " · " + a.optString("role_label", "Thành viên")
          + " · " + accountStateLabel(a);
      button(label, () -> openAccountDetail(id));
    }
  }

  private void renderDetail(JSONObject d) {
    body.removeAllViews();
    String id = d.optString("id");
    String uname = d.optString("username");
    String role = d.optString("role", "member");
    String roleLabel = d.optString("role_label", "Thành viên");
    boolean locked = d.optBoolean("locked", false);
    boolean suspended = d.optBoolean("suspended", false);
    boolean canManage = d.optBoolean("can_manage", false);
    int slots = d.optInt("slots", 1);
    long exp = d.optLong("expires", -1L);
    JSONArray devs = d.optJSONArray("devices");
    int boundCount = 0;
    if (devs != null) {
      for (int i = 0; i < devs.length(); i++) {
        JSONObject dev = devs.optJSONObject(i);
        if (dev != null && "bound".equals(dev.optString("binding"))) boundCount++;
      }
    }

    button("Quay lại danh sách", () -> runSearch(searchInput.getText().toString().trim()));

    StringBuilder sb = new StringBuilder();
    sb.append("Tài khoản: ").append(uname);
    sb.append("\nVai trò: ").append(roleLabel);
    if (suspended && !"developer".equals(role)) sb.append(" (Tạm khóa quyền)");
    sb.append("\nTrạng thái: ").append(accountStateLabel(d));
    if (exp > 0L) sb.append("\nHết hạn: ").append(AccountCenterApi.formatTime(exp));
    sb.append("\nThiết bị: ").append(boundCount).append("/").append(slots);
    card(sb.toString());

    if (!canManage) {
      card("Không thể chỉnh sửa tài khoản cùng cấp hoặc cấp cao hơn.");
      return;
    }

    if (isDeveloper) {
      button("Phân quyền vai trò", () -> promptSetRole(id, uname, role, d.optInt("commission_pct", 20), suspended));
    }

    if (!devRolesMode) {
      button("Kích hoạt gói", () -> {
        Intent i = new Intent(this, ResellerPanelActivity.class);
        i.putExtra(ResellerPanelActivity.EXTRA_AUTO_ACTIVATE, true);
        i.putExtra(ResellerPanelActivity.EXTRA_TARGET_USERNAME, uname);
        startActivity(i);
      });
      if (locked) {
        button("Mở khóa tài khoản", () -> confirmAction("Mở khóa " + uname + "?",
            () -> callAccountAction(id, "unlock", "")));
      } else {
        button("Khóa tài khoản", () -> confirmAction("Khóa " + uname + "?",
            () -> callAccountAction(id, "lock", "")));
      }
      button("Thu hồi bản quyền", () -> confirmAction("Thu hồi bản quyền " + uname + "?",
          () -> callAccountAction(id, "revoke", "")));
      button("Đặt lại mật khẩu", () -> promptResetPassword(id, uname));
      button("Đổi giới hạn thiết bị", () -> promptSlots(id, uname, slots));

      if (devs != null && devs.length() > 0) {
        heading("Thiết bị");
        for (int i = 0; i < devs.length(); i++) {
          JSONObject dev = devs.optJSONObject(i);
          if (dev == null) continue;
          String devId = dev.optString("id");
          String devLabel = dev.optString("label", "Thiết bị");
          String binding = dev.optString("binding", "");
          String st = "bound".equals(binding) ? "Đang liên kết"
              : "blocked".equals(binding) ? "Đang chặn" : "Đã gỡ";
          card(devLabel + " · " + st + "\nHoạt động: " + AccountCenterApi.formatTime(dev.optLong("last_seen", 0L)));
          if ("bound".equals(binding)) {
            button("Gỡ " + devLabel, () -> confirmAction("Gỡ thiết bị " + devLabel + "?",
                () -> callDeviceAction(id, devId, "evict")));
          }
          if ("blocked".equals(binding)) {
            button("Bỏ chặn " + devLabel, () -> confirmAction("Bỏ chặn " + devLabel + "?",
                () -> callDeviceAction(id, devId, "unblock")));
          } else {
            button("Chặn " + devLabel, () -> confirmAction("Chặn thiết bị " + devLabel + "?",
                () -> callDeviceAction(id, devId, "block")));
          }
        }
      }
    }
  }

  private void callAccountAction(String accountId, String action, String reason) {
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject payload = new JSONObject()
            .put("account_id", accountId)
            .put("action", action)
            .put("reason", reason);
        JSONObject res = AccountCenterApi.postOp(app, "admin_account_action", payload);
        JSONObject detail = res.optJSONObject("detail");
        runOnUiThread(() -> {
          if (destroyed) return;
          setStatus("Đã cập nhật tài khoản.");
          if (detail != null) renderDetail(detail);
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Thao tác thất bại.";
        runOnUiThread(() -> {
          if (!destroyed) setStatus(msg);
        });
      }
    });
  }

  private void promptResetPassword(String accountId, String username) {
    EditText pwEt = new EditText(this);
    pwEt.setHint("Mật khẩu mới (8-64 ký tự)");
    pwEt.setSingleLine(true);
    pwEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    new AlertDialog.Builder(this)
        .setTitle("Đặt lại mật khẩu " + username + "?")
        .setView(pwEt)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          String pw = pwEt.getText().toString();
          if (pw.length() < 8 || pw.length() > 64) {
            setStatus("Mật khẩu cần từ 8 đến 64 ký tự.");
            return;
          }
          Context app = getApplicationContext();
          worker.execute(() -> {
            try {
              JSONObject payload = new JSONObject()
                  .put("account_id", accountId)
                  .put("new_password", pw);
              JSONObject res = AccountCenterApi.postOp(app, "admin_account_password", payload);
              JSONObject detail = res.optJSONObject("detail");
              runOnUiThread(() -> {
                if (destroyed) return;
                setStatus("Đã đặt lại mật khẩu.");
                if (detail != null) renderDetail(detail);
              });
            } catch (Exception e) {
              String msg = e.getMessage() != null ? e.getMessage() : "Không thể đặt lại mật khẩu.";
              runOnUiThread(() -> {
                if (!destroyed) setStatus(msg);
              });
            }
          });
        })
        .show();
  }

  private void promptSlots(String accountId, String username, int currentSlots) {
    String[] items = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "10"};
    int checked = Math.max(0, Math.min(9, currentSlots - 1));
    final int[] picked = {checked};
    new AlertDialog.Builder(this)
        .setTitle("Giới hạn thiết bị của " + username)
        .setSingleChoiceItems(items, checked, (d, which) -> picked[0] = which)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          int slots = picked[0] + 1;
          Context app = getApplicationContext();
          worker.execute(() -> {
            try {
              JSONObject payload = new JSONObject()
                  .put("account_id", accountId)
                  .put("slots", slots);
              JSONObject res = AccountCenterApi.postOp(app, "admin_account_slots", payload);
              JSONObject detail = res.optJSONObject("detail");
              runOnUiThread(() -> {
                if (destroyed) return;
                setStatus("Đã đổi giới hạn thành " + slots + " thiết bị.");
                if (detail != null) renderDetail(detail);
              });
            } catch (Exception e) {
              String msg = e.getMessage() != null ? e.getMessage() : "Không thể đổi giới hạn.";
              runOnUiThread(() -> {
                if (!destroyed) setStatus(msg);
              });
            }
          });
        })
        .show();
  }

  private void callDeviceAction(String accountId, String deviceId, String action) {
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject payload = new JSONObject()
            .put("account_id", accountId)
            .put("device_id", deviceId)
            .put("action", action);
        JSONObject res = AccountCenterApi.postOp(app, "admin_account_device", payload);
        JSONObject detail = res.optJSONObject("detail");
        runOnUiThread(() -> {
          if (destroyed) return;
          setStatus("Đã cập nhật thiết bị.");
          if (detail != null) renderDetail(detail);
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể cập nhật thiết bị.";
        runOnUiThread(() -> {
          if (!destroyed) setStatus(msg);
        });
      }
    });
  }

  private void promptSetRole(String accountId, String username, String currentRole, int commPct, boolean suspended) {
    final String[] codes = {"member", "admin"};
    final String[] labels = {"Thành viên", "Quản trị viên"};
    final int[] picked = {"admin".equals(currentRole) ? 1 : 0};

    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(dp(16), dp(8), dp(16), dp(8));

    Button roleBtn = new Button(this);
    roleBtn.setText("Vai trò: " + labels[picked[0]]);
    roleBtn.setAllCaps(false);
    roleBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
        .setTitle("Chọn vai trò")
        .setItems(labels, (d, which) -> {
          picked[0] = which;
          roleBtn.setText("Vai trò: " + labels[which]);
        })
        .show());
    box.addView(roleBtn);

    EditText commEt = new EditText(this);
    commEt.setHint("Hoa hồng đối soát (%)");
    commEt.setInputType(InputType.TYPE_CLASS_NUMBER);
    commEt.setText(String.valueOf(commPct));
    box.addView(commEt);

    CheckBox suspCb = new CheckBox(this);
    suspCb.setText("Tạm khóa quyền quản trị");
    suspCb.setChecked(suspended);
    box.addView(suspCb);

    new AlertDialog.Builder(this)
        .setTitle("Phân quyền " + username)
        .setView(box)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          int pct = commPct;
          try {
            pct = Integer.parseInt(commEt.getText().toString().trim());
          } catch (Exception ignored) {
          }
          final int finalPct = pct;
          final String nextRole = codes[picked[0]];
          final boolean nextSusp = suspCb.isChecked();
          Context app = getApplicationContext();
          worker.execute(() -> {
            try {
              JSONObject payload = new JSONObject()
                  .put("account_id", accountId)
                  .put("role", nextRole)
                  .put("commission_pct", finalPct)
                  .put("suspended", nextSusp);
              JSONObject res = AccountCenterApi.postOp(app, "dev_set_role", payload);
              JSONObject detail = res.optJSONObject("detail");
              runOnUiThread(() -> {
                if (destroyed) return;
                setStatus("Đã cập nhật phân quyền.");
                if (detail != null) renderDetail(detail);
              });
            } catch (Exception e) {
              String msg = e.getMessage() != null ? e.getMessage() : "Không thể cập nhật phân quyền.";
              runOnUiThread(() -> {
                if (!destroyed) setStatus(msg);
              });
            }
          });
        })
        .show();
  }

  private void confirmAction(String title, Runnable action) {
    new AlertDialog.Builder(this)
        .setTitle(title)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> action.run())
        .show();
  }

  private static String accountStateLabel(JSONObject a) {
    if (a.optBoolean("locked", false)) return "Đang khóa";
    String mode = a.optString("mode", "none");
    long exp = a.optLong("expires", -1L);
    long now = System.currentTimeMillis() / 1000L;
    if ("paid".equals(mode)) {
      if (exp <= 0L) return "Trả phí vĩnh viễn";
      return exp > now ? "Trả phí" : "Hết hạn";
    }
    if ("trial".equals(mode)) {
      return exp > now ? "Dùng thử" : "Hết dùng thử";
    }
    return "Chưa kích hoạt";
  }

  private void heading(String s) {
    TextView v = new TextView(this);
    v.setText(s);
    v.setTextSize(17);
    v.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
    v.setTextColor(Color.parseColor("#1E3A8A"));
    v.setAccessibilityHeading(true);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.topMargin = dp(10);
    lp.bottomMargin = dp(4);
    body.addView(v, lp);
  }

  private void card(String s) {
    TextView v = new TextView(this);
    v.setText(s);
    v.setTextSize(15);
    v.setTextColor(Color.parseColor("#1F2937"));
    v.setTextIsSelectable(true);
    v.setPadding(dp(12), dp(10), dp(12), dp(10));
    v.setBackground(cardBg("#FFFFFF", "#D1D5DB"));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.topMargin = dp(3);
    lp.bottomMargin = dp(3);
    body.addView(v, lp);
  }

  private GradientDrawable cardBg(String fill, String stroke) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(Color.parseColor(fill));
    d.setCornerRadius(dp(8));
    d.setStroke(dp(1), Color.parseColor(stroke));
    return d;
  }

  private void button(String label, Runnable action) {
    Button b = new Button(this);
    b.setText(label);
    b.setAllCaps(false);
    b.setTextSize(15);
    b.setMinHeight(dp(48));
    b.setOnClickListener(v -> action.run());
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.topMargin = dp(3);
    lp.bottomMargin = dp(3);
    body.addView(b, lp);
  }

  private void setStatus(String s) {
    if (status == null) return;
    status.setText(s);
    status.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
  }

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  @Override
  protected void onDestroy() {
    destroyed = true;
    worker.shutdownNow();
    super.onDestroy();
  }
}
