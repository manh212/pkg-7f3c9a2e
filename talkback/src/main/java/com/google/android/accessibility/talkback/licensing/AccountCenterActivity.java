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
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public final class AccountCenterActivity extends Activity {
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private LinearLayout body;
  private TextView status;
  private boolean destroyed;
  private final java.util.function.Consumer<Boolean> licenseListener = valid -> {
    if (!valid && !destroyed && !AccountSession.device(this).isEmpty()) renderInactiveCenter();
  };

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    setTitle("Trung tâm tài khoản");

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Color.parseColor("#F5F7FA"));
    int pad = dp(12);
    root.setPadding(pad, pad, pad, pad);

    LinearLayout top = new LinearLayout(this);
    top.setOrientation(LinearLayout.HORIZONTAL);
    TextView title = new TextView(this);
    title.setText("Trung tâm tài khoản");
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
    AccountSession.addLicenseListener(licenseListener);
    loadCenter();
  }

  @Override
  protected void onPause() {
    AccountSession.removeLicenseListener(licenseListener);
    super.onPause();
  }

  private void loadCenter() {
    body.removeAllViews();
    String deviceId = AccountSession.device(this);
    if (deviceId.isEmpty()) {
      setStatus("Chưa đăng nhập");
      button("Đăng nhập", () -> startActivity(new Intent(this, ActivationActivity.class)));
      button("Gia hạn và thanh toán", () -> startActivity(new Intent(this, PaymentInfoActivity.class)));
      return;
    }

    setStatus(AccountSession.hasValidLicense(this) ? "" : "Đang kiểm tra tài khoản");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject me = ResellerPanelActivity.fetchMyRole(app);
        RoleNotifications.checkAsync(app, false);
        runOnUiThread(() -> {
          if (!destroyed) {
            if (AccountSession.hasValidLicense(this)) renderCenter(me, null);
            else renderInactiveCenter();
          }
        });
      } catch (AccountSession.DownloadPermissionDenied e) {
        runOnUiThread(() -> {
          if (!destroyed) renderInactiveCenter();
        });
      } catch (Exception e) {
        String msg = e instanceof java.net.SocketException || e instanceof java.net.UnknownHostException
                || e instanceof java.net.SocketTimeoutException || e instanceof javax.net.ssl.SSLException
            ? AccountSession.connectionFailure(e) : e.getClass() == java.io.IOException.class && e.getMessage() != null
                ? e.getMessage() : "Không thể tải thông tin tài khoản.";
        boolean validLicense = AccountSession.hasValidLicense(app);
        runOnUiThread(() -> {
          if (!destroyed) {
            if (AccountSession.backgroundSuppressed(this)) renderInactiveCenter();
            else renderConnectionFailure(msg, validLicense);
          }
        });
      }
    });
  }

  private void renderConnectionFailure(String message, boolean validLicense) {
    body.removeAllViews();
    String summary = "Tài khoản: " + AccountSession.username(this)
        + "\n" + AccountSession.licenseSummary(this);
    if (validLicense) {
      setStatus("");
      card(summary);
    } else {
      setStatus(message);
      cardColored(summary, "#FEE2E2", "#FCA5A5");
    }
    button("Thử lại", this::loadCenter);
    button("Hộp thư thông báo", () -> startActivity(new Intent(this, AccountInboxActivity.class)));
    button("Gia hạn và thanh toán", () -> startActivity(new Intent(this, PaymentInfoActivity.class)));
    button("Đăng xuất", this::confirmLogout);
  }

  private void renderInactiveCenter() {
    body.removeAllViews();
    String username = AccountSession.username(this);
    String summary = AccountSession.licenseSummary(this);
    setStatus("");
    cardColored(
        "Tài khoản: " + (username.isEmpty() ? "(chưa rõ)" : username) + "\n" + summary,
        "#FEF3C7", "#F59E0B");
    button("Hộp thư thông báo", () -> startActivity(new Intent(this, AccountInboxActivity.class)));
    button("Gia hạn và thanh toán", () -> startActivity(new Intent(this, PaymentInfoActivity.class)));
    button("Kiểm tra lại", this::loadCenter);
    if (AccountSession.needsSignIn(this)) {
      button("Đăng nhập lại", () -> startActivity(new Intent(this, ActivationActivity.class)));
    }
    button("Đăng xuất", this::confirmLogout);
  }

  private void renderCenter(JSONObject me, JSONObject ignored) {
    body.removeAllViews();
    String username = me.optString("username", AccountSession.username(this));
    String role = me.optString("role", "member");
    String roleLabel = me.optString("role_label", defaultRoleLabel(role));
    boolean suspended = me.optBoolean("suspended", false);
    JSONObject caps = me.optJSONObject("capabilities");
    boolean canAdmin = caps != null && (caps.optBoolean("admin_manage_accounts", false)
        || caps.optBoolean("reseller_activate", false));
    boolean isDev = caps != null && caps.optBoolean("developer_console", false);
    int devCount = me.optInt("device_count", -1);
    int devLimit = me.optInt("device_limit", -1);
    long expSec = me.optLong("expires_at", -1L);
    int inboxCount = me.optInt("inbox_count", 0);

    setStatus("");

    StringBuilder sb = new StringBuilder();
    sb.append("Tài khoản: ").append(username);
    sb.append("\nVai trò: ").append(roleLabel);
    if (suspended && !isDev) sb.append(" (Tạm khóa)");
    sb.append("\n").append(AccountSession.licenseSummary(this));
    if (expSec > 0L) {
      sb.append("\nHết hạn: ").append(AccountCenterApi.formatTime(expSec));
    }
    if (devCount >= 0 && devLimit > 0) {
      sb.append("\nThiết bị: ").append(devCount).append("/").append(devLimit);
    }
    card(sb.toString());

    if (canAdmin) {
      heading("Quản trị");
      button("Quản lý tài khoản", () -> startActivity(new Intent(this, AdminAccountsActivity.class)));
      button("Kích hoạt tài khoản", () -> startActivity(new Intent(this, ResellerPanelActivity.class)));
      button("Thông báo hệ thống", () -> startActivity(new Intent(this, AdminAnnouncementsActivity.class)));
    }

    if (isDev) {
      heading("Nhà phát triển");
      button("Đối soát và tài chính", () -> startActivity(new Intent(this, DeveloperFinanceActivity.class)));
      button("Phân quyền vai trò", () -> {
        Intent i = new Intent(this, AdminAccountsActivity.class);
        i.putExtra(AdminAccountsActivity.EXTRA_DEV_ROLES_MODE, true);
        startActivity(i);
      });
      button("Nhật ký và chẩn đoán", () -> startActivity(new Intent(this, DeveloperAuditActivity.class)));
    }

    heading("Tài khoản");
    button(inboxCount > 0 ? "Hộp thư thông báo (" + inboxCount + ")" : "Hộp thư thông báo",
        () -> startActivity(new Intent(this, AccountInboxActivity.class)));
    button("Gia hạn và thanh toán", () -> startActivity(new Intent(this, PaymentInfoActivity.class)));
    button("Đổi mật khẩu", this::promptChangePassword);
    button("Đăng xuất", this::confirmLogout);
  }

  private static String defaultRoleLabel(String role) {
    if ("developer".equals(role)) return "Nhà phát triển";
    if ("admin".equals(role)) return "Quản trị viên";
    return "Thành viên";
  }

  private void promptChangePassword() {
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(dp(16), dp(8), dp(16), dp(8));

    EditText curEt = new EditText(this);
    curEt.setHint("Mật khẩu hiện tại");
    curEt.setSingleLine(true);
    curEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    box.addView(curEt);

    EditText newEt = new EditText(this);
    newEt.setHint("Mật khẩu mới");
    newEt.setSingleLine(true);
    newEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    box.addView(newEt);

    EditText confirmEt = new EditText(this);
    confirmEt.setHint("Nhập lại mật khẩu mới");
    confirmEt.setSingleLine(true);
    confirmEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    box.addView(confirmEt);

    new AlertDialog.Builder(this)
        .setTitle("Đổi mật khẩu")
        .setView(box)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          String cur = curEt.getText().toString();
          String next = newEt.getText().toString();
          String rep = confirmEt.getText().toString();
          if (cur.isEmpty()) {
            setStatus("Nhập mật khẩu hiện tại.");
            return;
          }
          if (next.length() < 8 || next.length() > 64) {
            setStatus("Mật khẩu mới cần từ 8 đến 64 ký tự.");
            return;
          }
          if (!next.equals(rep)) {
            setStatus("Mật khẩu nhập lại không khớp.");
            return;
          }
          submitChangePassword(cur, next);
        })
        .show();
  }

  private void submitChangePassword(String currentPw, String newPw) {
    setStatus("Đang đổi mật khẩu");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject payload = new JSONObject();
        payload.put("current_password", currentPw);
        payload.put("new_password", newPw);
        AccountCenterApi.postOp(app, "change_password", payload);
        runOnUiThread(() -> {
          if (!destroyed) setStatus("Đã đổi mật khẩu.");
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể đổi mật khẩu.";
        runOnUiThread(() -> {
          if (!destroyed) setStatus(msg);
        });
      }
    });
  }

  private void confirmLogout() {
    new AlertDialog.Builder(this)
        .setTitle("Đăng xuất tài khoản?")
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          AccountSession.logout(this);
          loadCenter();
        })
        .show();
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
    cardColored(s, "#FFFFFF", "#D1D5DB");
  }

  private void cardColored(String s, String bgHex, String borderHex) {
    TextView v = new TextView(this);
    v.setText(s);
    v.setTextSize(15);
    v.setTextColor(Color.parseColor("#1F2937"));
    v.setTextIsSelectable(true);
    v.setPadding(dp(12), dp(10), dp(12), dp(10));
    v.setBackground(cardBg(bgHex, borderHex));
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
