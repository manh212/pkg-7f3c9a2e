package com.google.android.accessibility.talkback.licensing;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public final class DeveloperFinanceActivity extends Activity {
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private LinearLayout body;
  private TextView status;
  private boolean destroyed;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    setTitle("Đối soát và tài chính");

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Color.parseColor("#F5F7FA"));
    int pad = dp(12);
    root.setPadding(pad, pad, pad, pad);

    LinearLayout top = new LinearLayout(this);
    top.setOrientation(LinearLayout.HORIZONTAL);
    TextView title = new TextView(this);
    title.setText("Đối soát và tài chính");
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
    loadOverview();
  }

  private void loadOverview() {
    setStatus("");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject res = AccountCenterApi.postOp(app, "dev_resellers_overview", null);
        runOnUiThread(() -> {
          if (!destroyed) renderOverview(res);
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể tải đối soát.";
        runOnUiThread(() -> {
          if (!destroyed) {
            body.removeAllViews();
            setStatus(msg);
            button("Thử lại", this::loadOverview);
          }
        });
      }
    });
  }

  private void renderOverview(JSONObject res) {
    body.removeAllViews();
    JSONObject totals = res.optJSONObject("totals");
    if (totals != null) {
      card("Chưa đối soát: " + totals.optInt("unsettled_count") + " đơn · "
          + AccountCenterApi.formatMoney(totals.optLong("unsettled_due"))
          + "\nHoa hồng: " + AccountCenterApi.formatMoney(totals.optLong("total_commission"))
          + "\nĐã đối soát: " + AccountCenterApi.formatMoney(totals.optLong("settled_total")));
    }

    JSONArray staff = res.optJSONArray("staff");
    if (staff == null || staff.length() == 0) {
      card("Chưa có dữ liệu quản trị viên.");
      return;
    }
    for (int i = 0; i < staff.length(); i++) {
      JSONObject s = staff.optJSONObject(i);
      if (s == null) continue;
      String accId = s.optString("account_id");
      String uname = s.optString("username");
      int uCount = s.optInt("unsettled_count");
      card(uname + " · " + s.optString("role_label") + " (" + s.optInt("commission_pct") + "%)"
          + "\nChưa đối soát: " + uCount + " đơn · " + AccountCenterApi.formatMoney(s.optLong("unsettled_due"))
          + "\nĐã đối soát: " + AccountCenterApi.formatMoney(s.optLong("settled_total")));
      button("Xem đơn " + uname, () -> loadOrders(accId, uname));
      if (uCount > 0) {
        button("Chốt toàn bộ " + uname, () -> confirmSettleAll(accId, uname));
      }
    }
  }

  private void loadOrders(String accountId, String username) {
    setStatus("");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject res = AccountCenterApi.postOp(app, "dev_reseller_orders",
            new JSONObject().put("account_id", accountId));
        runOnUiThread(() -> {
          if (!destroyed) renderOrders(accountId, username, res.optJSONArray("orders"));
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể tải danh sách đơn.";
        runOnUiThread(() -> {
          if (!destroyed) setStatus(msg);
        });
      }
    });
  }

  private void renderOrders(String accountId, String username, JSONArray orders) {
    body.removeAllViews();
    button("Quay lại tổng quan", this::loadOverview);
    if (orders == null || orders.length() == 0) {
      card("Chưa có đơn của " + username + ".");
      return;
    }
    for (int i = 0; i < orders.length(); i++) {
      JSONObject o = orders.optJSONObject(i);
      if (o == null) continue;
      String oid = o.optString("id");
      boolean settled = o.optBoolean("settled", false);
      boolean voided = o.optBoolean("voided", false);
      String st = voided ? "Đã hủy" : settled ? "Đã đối soát" : "Chưa đối soát";
      card(o.optString("customer_username") + " · " + o.optString("plan_label")
          + "\nThu về: " + AccountCenterApi.formatMoney(o.optLong("net_due"))
          + " · Hoa hồng: " + AccountCenterApi.formatMoney(o.optLong("commission_amount"))
          + "\n" + AccountCenterApi.formatTime(o.optLong("created", 0L)) + " · " + st);
      if (!settled && !voided) {
        button("Chốt đơn " + o.optString("customer_username"), () -> confirmSettleOrder(oid, accountId, username));
      }
    }
  }

  private void confirmSettleAll(String accountId, String username) {
    new AlertDialog.Builder(this)
        .setTitle("Chốt toàn bộ đơn của " + username + "?")
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          Context app = getApplicationContext();
          worker.execute(() -> {
            try {
              AccountCenterApi.postOp(app, "dev_settle_all", new JSONObject().put("account_id", accountId));
              runOnUiThread(() -> {
                if (destroyed) return;
                setStatus("Đã chốt toàn bộ đơn.");
                loadOverview();
              });
            } catch (Exception e) {
              String msg = e.getMessage() != null ? e.getMessage() : "Không thể chốt đơn.";
              runOnUiThread(() -> {
                if (!destroyed) setStatus(msg);
              });
            }
          });
        })
        .show();
  }

  private void confirmSettleOrder(String orderId, String accountId, String username) {
    new AlertDialog.Builder(this)
        .setTitle("Chốt đối soát đơn này?")
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          Context app = getApplicationContext();
          worker.execute(() -> {
            try {
              AccountCenterApi.postOp(app, "dev_settle_order", new JSONObject().put("order_id", orderId));
              runOnUiThread(() -> {
                if (destroyed) return;
                setStatus("Đã chốt đơn.");
                loadOrders(accountId, username);
              });
            } catch (Exception e) {
              String msg = e.getMessage() != null ? e.getMessage() : "Không thể chốt đơn.";
              runOnUiThread(() -> {
                if (!destroyed) setStatus(msg);
              });
            }
          });
        })
        .show();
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
