package com.google.android.accessibility.talkback.licensing;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Trung tâm tài khoản: role-aware hub at the bottom of Meridian Settings.
 * - Signed out: shows login / registration entry only (no redundant Support button).
 * - Signed in: hides login completely, shows username, role badge, license countdown,
 *   server-verified role actions (activate/view only for resellers), server notification
 *   check, and logout with confirmation.
 */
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
      button("Đăng nhập",
          () -> startActivity(new Intent(this, ActivationActivity.class)));
      button("Gia hạn và thanh toán",
          () -> startActivity(new Intent(this, PaymentInfoActivity.class)));
      return;
    }

    setStatus(AccountSession.hasValidLicense(this) ? "" : "Đang kiểm tra tài khoản");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject me = ResellerPanelActivity.fetchMyRole(app);
        JSONObject caps = me.optJSONObject("capabilities");
        boolean canResell = caps != null && caps.optBoolean("reseller_activate", false);
        JSONObject resellerSum = null;
        if (canResell) {
          try {
            resellerSum = ResellerPanelActivity.fetchResellerSummary(app);
          } catch (Exception ignored) {
          }
        }
        RoleNotifications.checkAsync(app, false);
        final JSONObject finalSum = resellerSum;
        runOnUiThread(() -> {
          if (!destroyed) {
            if (AccountSession.hasValidLicense(this)) renderCenter(me, finalSum);
            else renderInactiveCenter();
          }
        });
      } catch (AccountSession.DownloadPermissionDenied e) {
        runOnUiThread(() -> {
          if (destroyed) return;
          renderInactiveCenter();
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
      cardColored(summary + "\nCần xác minh lại để sử dụng tiện ích trả phí", "#FEE2E2", "#FCA5A5");
    }
    button("Thử lại", this::loadCenter);
    button("Gia hạn và thanh toán", () -> startActivity(new Intent(this, PaymentInfoActivity.class)));
    button("Đăng xuất", this::confirmLogout);
  }

  private void renderInactiveCenter() {
    body.removeAllViews();
    String username = AccountSession.username(this);
    String summary = AccountSession.licenseSummary(this);
    setStatus("");
    cardColored(
        "Tài khoản: " + (username.isEmpty() ? "(chưa rõ)" : username)
            + "\n" + summary,
        "#FEF3C7", "#F59E0B");
    button("Gia hạn và thanh toán",
        () -> startActivity(new Intent(this, PaymentInfoActivity.class)));
    button("Kiểm tra lại", this::loadCenter);
    if (AccountSession.needsSignIn(this)) {
      button("Đăng nhập lại", () -> startActivity(new Intent(this, ActivationActivity.class)));
    }
    button("Đăng xuất", this::confirmLogout);
  }

  private void renderCenter(JSONObject me, JSONObject sum) {
    body.removeAllViews();
    String username = me.optString("username", AccountSession.username(this));
    String roleLabel = me.optString("role_label", "Thành viên");
    boolean suspended = me.optBoolean("suspended", false);
    JSONObject caps = me.optJSONObject("capabilities");
    boolean canSupport = caps != null && caps.optBoolean("support_reply", false);
    boolean canStoreDev = caps != null && caps.optBoolean("store_publish", false);
    boolean canResell = caps != null && caps.optBoolean("reseller_activate", false);
    boolean canModerate = caps != null && caps.optBoolean("forum_moderate", false);
    boolean isDev = caps != null && caps.optBoolean("developer_console", false);

    setStatus("");

    String summary = "Tài khoản: " + username
        + "\nVai trò: " + roleLabel + (suspended ? " (Tạm khóa)" : "")
        + "\n" + AccountSession.licenseSummary(this);
    card(summary);

    if (canResell) {
      heading("Kích hoạt tài khoản");
      button("Kích hoạt tài khoản mới", () -> {
        Intent i = new Intent(this, ResellerPanelActivity.class);
        i.putExtra(ResellerPanelActivity.EXTRA_AUTO_ACTIVATE, true);
        startActivity(i);
      });
      button("Lịch sử kích hoạt",
          () -> startActivity(new Intent(this, ResellerPanelActivity.class)));
    }

    heading("Tài khoản");
    button("Gia hạn và thanh toán",
        () -> startActivity(new Intent(this, PaymentInfoActivity.class)));
    button("Kiểm tra thông báo", () -> {
      setStatus("");
      RoleNotifications.checkAsync(getApplicationContext(), true);
      loadCenter();
    });
    button("Đăng xuất", this::confirmLogout);
  }

  private void confirmLogout() {
    new AlertDialog.Builder(this)
        .setTitle("Đăng xuất tài khoản?")
        .setMessage("Phiên làm việc hiện tại trên máy này sẽ được xóa.")
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Đăng xuất", (d, w) -> {
          AccountSession.logout(this);
          loadCenter();
        }).show();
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

  private static String money(long v) {
    return NumberFormat.getInstance(Locale.US).format(v) + " đ";
  }

  @Override
  protected void onDestroy() {
    destroyed = true;
    worker.shutdownNow();
    super.onDestroy();
  }
}
