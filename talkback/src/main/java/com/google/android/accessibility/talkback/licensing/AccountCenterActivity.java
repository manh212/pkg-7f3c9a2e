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
    status.setText("Đang kiểm tra tài khoản và thẻ vai trò…");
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
    loadCenter();
  }

  private void loadCenter() {
    body.removeAllViews();
    String deviceId = AccountSession.device(this);
    if (deviceId.isEmpty()) {
      setStatus("Bạn chưa đăng nhập tài khoản Meridian.");
      card("Hãy đăng nhập hoặc tạo tài khoản để xem thời hạn gói, thẻ vai trò và nhận thông báo từ máy chủ.");
      button("Đăng nhập / Tạo tài khoản",
          () -> startActivity(new Intent(this, ActivationActivity.class)));
      return;
    }

    setStatus("Đang đồng bộ quyền và hạn dùng từ máy chủ…");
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
          if (!destroyed) renderCenter(me, finalSum);
        });
      } catch (AccountSession.DownloadPermissionDenied e) {
        runOnUiThread(() -> {
          if (destroyed) return;
          renderInactiveCenter();
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null && !e.getMessage().trim().isEmpty()
            ? e.getMessage() : "Không thể tải thẻ vai trò từ máy chủ.";
        runOnUiThread(() -> {
          if (destroyed) return;
          body.removeAllViews();
          setStatus("Lỗi đồng bộ quyền: " + msg);
          cardColored("Tài khoản: " + AccountSession.username(this)
              + "\nTrạng thái gói: " + AccountSession.licenseSummary(this)
              + "\nKhông tải được thẻ vai trò: " + msg, "#FEE2E2", "#FCA5A5");
          button("Thử kiểm tra lại", this::loadCenter);
          button("Đăng xuất", this::confirmLogout);
        });
      }
    });
  }

  private void renderInactiveCenter() {
    body.removeAllViews();
    String username = AccountSession.username(this);
    String summary = AccountSession.licenseSummary(this);
    String reason = AccountSession.inactiveReason(this);
    String note;
    if ("device_trial_used".equals(reason)) {
      note = "Mỗi thiết bị chỉ được cấp 1 lượt dùng thử 15 ngày duy nhất. "
          + "Tài khoản mới tạo trên máy đã dùng thử sẽ ở trạng thái chưa kích hoạt cho đến khi được kích hoạt bản quyền.";
    } else if ("locked".equals(reason)) {
      note = "Tài khoản này đang bị khóa. Hãy liên hệ quản trị viên hoặc nhà phát triển để được kiểm tra.";
    } else if ("device_unlinked".equals(reason)) {
      note = "Thiết bị này đã bị gỡ liên kết khỏi tài khoản (có thể do đăng nhập vượt số máy cho phép). Hãy đăng xuất và đăng nhập lại.";
    } else if ("expired_trial".equals(reason) || "expired_paid".equals(reason)) {
      note = "Gói của tài khoản này đã hết hạn. Hãy gia hạn hoặc liên hệ quản trị viên để kích hoạt lại.";
    } else {
      note = "Tài khoản chưa có gói bản quyền đang hoạt động. Liên hệ quản trị viên hoặc nhà phát triển để kích hoạt gói.";
    }
    setStatus(summary);
    cardColored(
        "Tài khoản: " + (username.isEmpty() ? "(chưa rõ)" : username)
            + "\nThẻ vai trò: Thành viên (chưa kích hoạt)"
            + "\nTrạng thái gói: " + summary
            + "\n\n" + note,
        "#FEF3C7", "#F59E0B");
    button("Kiểm tra lại trạng thái", this::loadCenter);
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

    setStatus("Đã xác thực: " + username + " · " + roleLabel);

    String summary = "Tên đăng nhập: " + username
        + "\nThẻ vai trò: " + roleLabel + (suspended ? " (Đang tạm khóa quyền CTV)" : "")
        + "\nTrạng thái gói: " + AccountSession.licenseSummary(this);
    if (sum != null) {
      long due = sum.optLong("unsettled_due", 0L);
      int pending = sum.optInt("unsettled_count", 0);
      int comm = sum.optInt("commission_pct", 20);
      summary += "\nĐơn chờ xác nhận: " + pending
          + " | Đối soát: " + money(due)
          + "\nHoa hồng: " + comm + "%";
    }
    card(summary);

    if (canStoreDev && !canResell) {
      heading("Nhà phát triển kho");
      card("Quyền tải APK và chỉnh sửa ứng dụng trên kho sẽ được mở ở bản cập nhật tiếp theo.");
    }

    if (canResell) {
      heading("Kích hoạt & Đối soát");
      button("Kích hoạt thành viên mới", () -> {
        Intent i = new Intent(this, ResellerPanelActivity.class);
        i.putExtra(ResellerPanelActivity.EXTRA_AUTO_ACTIVATE, true);
        startActivity(i);
      });
      button("Xem sổ đơn & công nợ của tôi",
          () -> startActivity(new Intent(this, ResellerPanelActivity.class)));
    }

    if (canSupport || canModerate) {
      heading("Điều hành & Hỗ trợ");
      if (canSupport) {
        button("Hàng đợi hỗ trợ khách hàng",
            () -> startActivity(new Intent(this, SupportActivity.class)));
      }
      if (canModerate) {
        button("Quản lý diễn đàn cộng đồng",
            () -> startActivity(new Intent(this, ForumActivity.class)));
        button("Tin nhắn quản trị & nhà phát triển",
            () -> startActivity(new Intent(this, OwnerChatActivity.class)));
      }
    }

    if (isDev) {
      heading("Nhà phát triển");
      card("Để gán thẻ vai trò, chốt sổ (Xác nhận tất cả / riêng lẻ), thu hồi đơn hoặc cấu hình hệ thống, hãy mở ứng dụng Meridian Manager 1.4.0.");
    }

    heading("Tài khoản & Thông báo");
    button("Kiểm tra thông báo mới từ máy chủ", () -> {
      setStatus("Đang kiểm tra thông báo từ máy chủ…");
      RoleNotifications.checkAsync(getApplicationContext(), true);
      loadCenter();
    });
    button("Làm mới trạng thái & thẻ vai trò", this::loadCenter);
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
    if (status != null) status.setText(s);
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
