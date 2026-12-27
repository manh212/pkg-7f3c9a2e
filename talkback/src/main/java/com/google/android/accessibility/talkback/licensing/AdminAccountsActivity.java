package com.google.android.accessibility.talkback.licensing;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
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
import java.util.ArrayList;
import java.util.List;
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
  private JSONArray plans = new JSONArray();
  private boolean devRolesMode;
  private boolean isDeveloper;
  private boolean destroyed;
  private String listQuery = "";
  private int listOffset;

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
        if (!devRolesMode) {
          try {
            JSONObject summary = AccountCenterApi.get(app, "/api/v1/reseller/summary");
            JSONArray p = summary.optJSONArray("plans");
            if (p != null) plans = p;
          } catch (Exception ignored) {
          }
        }
        JSONObject res = AccountCenterApi.postOp(app, "admin_account_lookup", new JSONObject().put("query", ""));
        runOnUiThread(() -> {
          if (!destroyed) renderList(res.optJSONArray("accounts"), "", 0, res.optInt("next_offset", -1));
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể tải danh sách tài khoản.";
        runOnUiThread(() -> {
          if (!destroyed) setStatus(msg);
        });
      }
    });
  }

  private void runSearch(String query) {
    loadPage(query, 0, true);
  }

  private void loadPage(String query, int offset, boolean openExact) {
    setStatus("");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject res = AccountCenterApi.postOp(app, "admin_account_lookup",
            new JSONObject().put("query", query).put("offset", offset));
        JSONObject detail = res.optJSONObject("detail");
        JSONArray list = res.optJSONArray("accounts");
        runOnUiThread(() -> {
          if (destroyed) return;
          listQuery = query;
          listOffset = offset;
          if (openExact && detail != null) {
            renderDetail(detail);
          } else {
            renderList(list, query, offset, res.optInt("next_offset", -1));
          }
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể tra cứu tài khoản.";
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
        JSONObject res = AccountCenterApi.postOp(app, "admin_account_lookup",
            new JSONObject().put("account_id", accountId));
        JSONObject detail = res.optJSONObject("detail");
        runOnUiThread(() -> {
          if (!destroyed && detail != null) renderDetail(detail);
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể mở chi tiết tài khoản.";
        runOnUiThread(() -> {
          if (!destroyed) setStatus(msg);
        });
      }
    });
  }

  private void renderList(JSONArray list, String query, int offset, int nextOffset) {
    listQuery = query;
    listOffset = offset;
    body.removeAllViews();
    if (!devRolesMode) {
      button("Kích hoạt tài khoản", () -> promptActivate("", null));
    }
    if (offset > 0) {
      button("Trang trước", () -> loadPage(query, Math.max(0, offset - 30), false));
    }
    if (list == null || list.length() == 0) {
      card("Không tìm thấy tài khoản.");
      return;
    }
    for (int i = 0; i < list.length(); i++) {
      JSONObject a = list.optJSONObject(i);
      if (a == null) continue;
      String id = a.optString("id");
      String label = a.optString("username") + " · " + a.optString("role_label", "Thành viên")
          + " · " + (a.optBoolean("can_manage", true) ? accountStateLabel(a) : "Chỉ xem");
      button(label, () -> openAccountDetail(id));
    }
    if (nextOffset > offset) {
      button("Trang sau", () -> loadPage(query, nextOffset, false));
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
    JSONArray orders = d.optJSONArray("orders");
    int boundCount = 0;
    if (devs != null) {
      for (int i = 0; i < devs.length(); i++) {
        JSONObject dev = devs.optJSONObject(i);
        if (dev != null && "bound".equals(dev.optString("binding"))) boundCount++;
      }
    }

    button("Quay lại danh sách", () -> loadPage(listQuery, listOffset, false));

    if (!canManage) {
      card("Tài khoản: " + uname + "\nVai trò: " + roleLabel);
      card("Không thể chỉnh sửa tài khoản cùng cấp hoặc cấp cao hơn.");
      return;
    }

    StringBuilder sb = new StringBuilder();
    sb.append("Tài khoản: ").append(uname);
    sb.append("\nVai trò: ").append(roleLabel);
    if (suspended && !"developer".equals(role)) sb.append(" (Tạm khóa quyền)");
    sb.append("\nTrạng thái: ").append(accountStateLabel(d));
    if (exp > 0L) sb.append("\nHết hạn: ").append(AccountCenterApi.formatTime(exp));
    sb.append("\nThiết bị: ").append(boundCount).append("/").append(slots);
    card(sb.toString());

    if (isDeveloper) {
      button("Phân quyền vai trò", () -> promptSetRole(id, uname, role, d.optInt("commission_pct", 20), suspended));
    }

    if (!devRolesMode) {
      button("Kích hoạt gói", () -> promptActivate(uname, id));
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
    if ((canManage || isDeveloper) && orders != null && orders.length() > 0) {
      for (int i = 0; i < orders.length(); i++) {
        JSONObject o = orders.optJSONObject(i);
        if (o == null) continue;
        String orderId = o.optString("id");
        boolean voided = o.optBoolean("voided", false);
        boolean canVoid = o.optBoolean("can_void", false);
        if (voided) continue;
        StringBuilder ob = new StringBuilder();
        int days = o.optInt("days", 0);
        String dur = days == 0 ? "Vĩnh viễn" : days + " ngày";
        ob.append("Đơn ").append(o.optString("plan_label", o.optString("plan_code")))
            .append(" (").append(dur).append(")");
        if (isDeveloper) {
          ob.append(o.optBoolean("settled", false) ? " · Đã đối soát" : " · Chưa đối soát");
        }
        ob.append("\nThời gian: ").append(AccountCenterApi.formatTime(o.optLong("created", 0L)));
        if (isDeveloper) {
          String reseller = o.optString("reseller_username", "");
          if (!reseller.isEmpty()) ob.append(" · Kích hoạt bởi ").append(reseller);
        }
        String note = o.optString("note", "");
        if (!note.isEmpty()) ob.append("\nGhi chú: ").append(note);
        card(ob.toString());
        if (canVoid) {
          button("Hủy đơn " + o.optString("plan_label", ""), () -> promptVoidOrder(orderId, id));
        }
      }
    }
  }

  private void promptActivate(String presetUsername, String refreshAccountId) {
    if (plans == null || plans.length() == 0) {
      setStatus("Chưa tải được danh sách gói cước.");
      return;
    }
    List<String> labels = new ArrayList<>();
    List<String> codes = new ArrayList<>();
    for (int i = 0; i < plans.length(); i++) {
      JSONObject p = plans.optJSONObject(i);
      if (p == null) continue;
      codes.add(p.optString("code"));
      labels.add(p.optString("label") + " (" + p.optInt("days", 0) + " ngày, "
          + p.optInt("slots", 1) + " thiết bị)");
    }
    if (codes.isEmpty()) {
      setStatus("Không có gói cước đang mở bán.");
      return;
    }
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(dp(16), dp(8), dp(16), dp(8));

    EditText userEt = new EditText(this);
    userEt.setHint("Tên đăng nhập khách hàng");
    userEt.setSingleLine(true);
    userEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    if (presetUsername != null && !presetUsername.isEmpty()) {
      userEt.setText(presetUsername);
    }
    box.addView(userEt);

    final int[] picked = {0};
    Button pickPlan = new Button(this);
    pickPlan.setAllCaps(false);
    pickPlan.setText("Gói: " + labels.get(0));
    pickPlan.setOnClickListener(v -> new AlertDialog.Builder(this)
        .setTitle("Chọn gói")
        .setSingleChoiceItems(labels.toArray(new String[0]), picked[0], (d, which) -> {
          picked[0] = which;
          pickPlan.setText("Gói: " + labels.get(which));
          d.dismiss();
        })
        .show());
    box.addView(pickPlan);

    EditText noteEt = new EditText(this);
    noteEt.setHint("Ghi chú (tùy chọn)");
    noteEt.setSingleLine(true);
    box.addView(noteEt);

    new AlertDialog.Builder(this)
        .setTitle("Kích hoạt tài khoản")
        .setView(box)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          String cust = userEt.getText().toString().trim();
          if (cust.length() < 3) {
            setStatus("Nhập tên đăng nhập hợp lệ.");
            return;
          }
          String code = codes.get(picked[0]);
          String note = noteEt.getText().toString().trim();
          confirmAction("Kích hoạt " + labels.get(picked[0]) + " cho " + cust + "?",
              () -> submitActivate(cust, code, note, refreshAccountId));
        })
        .show();
  }

  private void submitActivate(String username, String planCode, String note, String refreshAccountId) {
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject payload = new JSONObject()
            .put("username", username)
            .put("plan_code", planCode)
            .put("note", note);
        JSONObject res = AccountCenterApi.post(app, "/api/v1/reseller/activate", payload);
        String msg = "Đã kích hoạt " + res.optString("plan_label", planCode)
            + " cho " + res.optString("customer", username) + ".";
        runOnUiThread(() -> {
          if (destroyed) return;
          setStatus(msg);
          if (refreshAccountId != null && !refreshAccountId.isEmpty()) {
            openAccountDetail(refreshAccountId);
          } else {
            runSearch(searchInput.getText().toString().trim());
          }
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Kích hoạt thất bại.";
        runOnUiThread(() -> {
          if (!destroyed) setStatus(msg);
        });
      }
    });
  }

  private void promptVoidOrder(String orderId, String accountId) {
    EditText reasonEt = new EditText(this);
    reasonEt.setHint("Lý do hủy đơn (tùy chọn)");
    reasonEt.setSingleLine(true);
    new AlertDialog.Builder(this)
        .setTitle("Hủy đơn kích hoạt?")
        .setView(reasonEt)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          String reason = reasonEt.getText().toString().trim();
          Context app = getApplicationContext();
          worker.execute(() -> {
            try {
              JSONObject payload = new JSONObject()
                  .put("order_id", orderId)
                  .put("reason", reason);
              AccountCenterApi.postOp(app, "admin_order_void", payload);
              JSONObject detail = null;
              try {
                JSONObject res = AccountCenterApi.postOp(
                    app, "admin_account_lookup", new JSONObject().put("account_id", accountId));
                detail = res.optJSONObject("detail");
              } catch (Exception ignored) {
              }
              JSONObject finalDetail = detail;
              runOnUiThread(() -> {
                if (destroyed) return;
                setStatus("Đã hủy đơn và hoàn lại gói.");
                if (finalDetail != null) {
                  renderDetail(finalDetail);
                } else {
                  runSearch(searchInput.getText().toString().trim());
                }
              });
            } catch (Exception e) {
              String msg = e.getMessage() != null ? e.getMessage() : "Không thể hủy đơn.";
              runOnUiThread(() -> {
                if (!destroyed) setStatus(msg);
              });
            }
          });
        })
        .show();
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
              String msg = e.getMessage() != null ? e.getMessage() : "Không đặt lại được mật khẩu.";
              runOnUiThread(() -> {
                if (!destroyed) setStatus(msg);
              });
            }
          });
        })
        .show();
  }

  private void promptSlots(String accountId, String username, int currentSlots) {
    EditText et = new EditText(this);
    et.setInputType(InputType.TYPE_CLASS_NUMBER);
    et.setText(String.valueOf(currentSlots));
    et.setHint("Số thiết bị (1-10)");
    new AlertDialog.Builder(this)
        .setTitle("Giới hạn thiết bị cho " + username)
        .setView(et)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          int val;
          try {
            val = Integer.parseInt(et.getText().toString().trim());
          } catch (Exception ex) {
            setStatus("Số thiết bị không hợp lệ.");
            return;
          }
          if (val < 1 || val > 10) {
            setStatus("Giới hạn thiết bị phải từ 1 đến 10.");
            return;
          }
          Context app = getApplicationContext();
          worker.execute(() -> {
            try {
              JSONObject payload = new JSONObject()
                  .put("account_id", accountId)
                  .put("slots", val);
              JSONObject res = AccountCenterApi.postOp(app, "admin_account_slots", payload);
              JSONObject detail = res.optJSONObject("detail");
              runOnUiThread(() -> {
                if (destroyed) return;
                setStatus("Đã cập nhật giới hạn thiết bị.");
                if (detail != null) renderDetail(detail);
              });
            } catch (Exception e) {
              String msg = e.getMessage() != null ? e.getMessage() : "Không cập nhật được giới hạn.";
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

  private void promptSetRole(String accountId, String username, String currentRole,
      int currentComm, boolean currentSuspended) {
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(dp(16), dp(8), dp(16), dp(8));

    final String[] selectedRole = {"admin".equals(currentRole) ? "admin" : "member"};
    Button rolePick = new Button(this);
    rolePick.setAllCaps(false);
    rolePick.setText("Vai trò: " + ("admin".equals(selectedRole[0]) ? "Quản trị viên" : "Thành viên"));
    rolePick.setOnClickListener(v -> {
      String[] labels = {"Thành viên", "Quản trị viên"};
      int cur = "admin".equals(selectedRole[0]) ? 1 : 0;
      new AlertDialog.Builder(this)
          .setTitle("Chọn vai trò")
          .setSingleChoiceItems(labels, cur, (d, which) -> {
            selectedRole[0] = which == 1 ? "admin" : "member";
            rolePick.setText("Vai trò: " + labels[which]);
            d.dismiss();
          })
          .show();
    });
    box.addView(rolePick);

    EditText commEt = new EditText(this);
    commEt.setInputType(InputType.TYPE_CLASS_NUMBER);
    commEt.setHint("Chiết khấu % (0-50)");
    commEt.setText(String.valueOf(currentComm));
    box.addView(commEt);

    CheckBox suspCb = new CheckBox(this);
    suspCb.setText("Tạm khóa quyền quản trị");
    suspCb.setChecked(currentSuspended);
    box.addView(suspCb);

    new AlertDialog.Builder(this)
        .setTitle("Phân quyền " + username)
        .setView(box)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          int comm = currentComm;
          try {
            comm = Integer.parseInt(commEt.getText().toString().trim());
          } catch (Exception ignored) {
          }
          final int finalComm = Math.max(0, Math.min(50, comm));
          final boolean finalSusp = suspCb.isChecked();
          Context app = getApplicationContext();
          worker.execute(() -> {
            try {
              JSONObject payload = new JSONObject()
                  .put("account_id", accountId)
                  .put("role", selectedRole[0])
                  .put("commission_pct", finalComm)
                  .put("suspended", finalSusp);
              JSONObject res = AccountCenterApi.postOp(app, "dev_set_role", payload);
              JSONObject detail = res.optJSONObject("detail");
              runOnUiThread(() -> {
                if (destroyed) return;
                setStatus("Đã cập nhật vai trò.");
                if (detail != null) renderDetail(detail);
              });
            } catch (Exception e) {
              String msg = e.getMessage() != null ? e.getMessage() : "Không thể cập nhật vai trò.";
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
    String mode = a.optString("mode", "none").toLowerCase(Locale.US);
    if ("paid".equals(mode)) return "Đã kích hoạt";
    if ("trial".equals(mode)) return "Dùng thử";
    return "Chưa kích hoạt";
  }

  private void card(String s) {
    TextView v = new TextView(this);
    v.setText(s);
    v.setTextSize(15);
    v.setTextColor(Color.parseColor("#111827"));
    v.setPadding(dp(12), dp(10), dp(12), dp(10));
    v.setBackground(cardBg("#FFFFFF", "#E5E7EB"));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.bottomMargin = dp(8);
    body.addView(v, lp);
  }

  private void button(String label, Runnable action) {
    Button b = new Button(this);
    b.setText(label);
    b.setAllCaps(false);
    b.setTextSize(15);
    b.setOnClickListener(v -> action.run());
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.bottomMargin = dp(8);
    body.addView(b, lp);
  }

  private void setStatus(String s) {
    if (status == null) return;
    if (s == null || s.trim().isEmpty()) {
      status.setText("");
      status.setVisibility(View.GONE);
    } else {
      status.setText(s);
      status.setVisibility(View.VISIBLE);
    }
  }

  private GradientDrawable cardBg(String fill, String stroke) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(Color.parseColor(fill));
    d.setStroke(dp(1), Color.parseColor(stroke));
    d.setCornerRadius(dp(10));
    return d;
  }

  private int dp(int v) {
    return Math.round(v * getResources().getDisplayMetrics().density);
  }

  @Override
  protected void onDestroy() {
    destroyed = true;
    worker.shutdownNow();
    super.onDestroy();
  }
}
