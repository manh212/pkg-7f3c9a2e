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
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public final class ResellerPanelActivity extends Activity {
  static final String EXTRA_AUTO_ACTIVATE = "auto_activate";
  static final String EXTRA_TARGET_USERNAME = "target_username";
  private boolean autoActivatePending;
  private String prefillUsername = "";
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private LinearLayout body;
  private TextView status;
  private boolean destroyed;

  public static JSONObject fetchMyRole(Context context) throws Exception {
    return AccountCenterApi.get(context, "/api/v1/roles/me");
  }

  static JSONObject fetchResellerSummary(Context context) throws Exception {
    return AccountCenterApi.get(context, "/api/v1/reseller/summary");
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    setTitle("Kích hoạt tài khoản");

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Color.parseColor("#F5F7FA"));
    int pad = dp(12);
    root.setPadding(pad, pad, pad, pad);

    LinearLayout top = new LinearLayout(this);
    top.setOrientation(LinearLayout.HORIZONTAL);
    TextView title = new TextView(this);
    title.setText("Kích hoạt tài khoản");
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
    autoActivatePending = getIntent().getBooleanExtra(EXTRA_AUTO_ACTIVATE, false);
    String target = getIntent().getStringExtra(EXTRA_TARGET_USERNAME);
    prefillUsername = target != null ? target.trim() : "";
  }

  @Override
  protected void onResume() {
    super.onResume();
    loadPanel();
  }

  private void loadPanel() {
    setStatus("");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject summary = AccountCenterApi.get(app, "/api/v1/reseller/summary");
        JSONObject orders = AccountCenterApi.get(app, "/api/v1/reseller/orders");
        runOnUiThread(() -> {
          if (!destroyed) renderPanel(summary, orders);
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể kết nối máy chủ.";
        runOnUiThread(() -> {
          if (destroyed) return;
          body.removeAllViews();
          setStatus(msg);
          button("Thử lại", this::loadPanel);
        });
      }
    });
  }

  private void renderPanel(JSONObject summary, JSONObject ordersObj) {
    body.removeAllViews();
    boolean susp = summary.optBoolean("suspended", false);
    boolean isDev = summary.optBoolean("is_developer", false);
    if (susp && !isDev) {
      cardColored("Quyền quản trị đang tạm khóa", "#FEF3C7", "#FCD34D");
    }

    JSONArray plans = summary.optJSONArray("plans");
    button("Kích hoạt tài khoản mới", () -> promptActivate(plans, prefillUsername));
    if (autoActivatePending) {
      autoActivatePending = false;
      promptActivate(plans, prefillUsername);
    }

    heading("Lịch sử kích hoạt");
    JSONArray orders = ordersObj.optJSONArray("orders");
    if (orders == null || orders.length() == 0) {
      card("Chưa có đơn kích hoạt.");
      return;
    }
    for (int i = 0; i < orders.length(); i++) {
      JSONObject o = orders.optJSONObject(i);
      if (o == null) continue;
      String oid = o.optString("id", "");
      boolean voided = o.optBoolean("voided", false);
      String st = voided ? "Đã hủy" : "Đã kích hoạt";
      String txt = o.optString("customer_username") + " · " + o.optString("plan_label")
          + "\n" + AccountCenterApi.formatTime(o.optLong("created", 0L)) + " · " + st;
      if (voided) {
        cardColored(txt, "#F3F4F6", "#D1D5DB");
      } else {
        card(txt);
        button("Hủy đơn " + o.optString("customer_username"), () -> promptVoidOrder(oid, o.optString("customer_username")));
      }
    }
  }

  private void promptActivate(JSONArray plans, String initialUser) {
    if (plans == null || plans.length() == 0) {
      setStatus("Chưa có gói cước đang mở bán.");
      return;
    }
    ArrayList<String> codes = new ArrayList<>();
    ArrayList<String> labels = new ArrayList<>();
    for (int i = 0; i < plans.length(); i++) {
      JSONObject pl = plans.optJSONObject(i);
      if (pl == null) continue;
      codes.add(pl.optString("code"));
      labels.add(pl.optString("label"));
    }
    if (codes.isEmpty()) {
      setStatus("Chưa có gói cước đang mở bán.");
      return;
    }

    final int[] picked = {0};
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(dp(16), dp(8), dp(16), dp(8));

    EditText custEt = new EditText(this);
    custEt.setHint("Tên đăng nhập khách");
    custEt.setSingleLine(true);
    custEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    if (initialUser != null && !initialUser.isEmpty()) custEt.setText(initialUser);
    box.addView(custEt);

    Button pickPlan = new Button(this);
    pickPlan.setText("Gói: " + labels.get(0));
    pickPlan.setAllCaps(false);
    pickPlan.setOnClickListener(v -> new AlertDialog.Builder(this)
        .setTitle("Chọn gói")
        .setItems(labels.toArray(new String[0]), (d, which) -> {
          picked[0] = which;
          pickPlan.setText("Gói: " + labels.get(which));
        })
        .show());
    box.addView(pickPlan);

    EditText noteEt = new EditText(this);
    noteEt.setHint("Ghi chú");
    noteEt.setSingleLine(true);
    box.addView(noteEt);

    new AlertDialog.Builder(this)
        .setTitle("Kích hoạt tài khoản mới")
        .setView(box)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          String cust = custEt.getText().toString().trim().toLowerCase(Locale.ROOT);
          if (cust.length() < 3) {
            setStatus("Tên đăng nhập phải có ít nhất 3 ký tự.");
            return;
          }
          submitActivate(cust, codes.get(picked[0]), noteEt.getText().toString().trim());
        })
        .show();
  }

  private void submitActivate(String customer, String planCode, String note) {
    setStatus("Đang kích hoạt");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject payload = new JSONObject();
        payload.put("username", customer);
        payload.put("plan_code", planCode);
        if (!note.isEmpty()) payload.put("note", note);
        JSONObject res = AccountCenterApi.post(app, "/api/v1/reseller/activate", payload);
        String msg = "Đã kích hoạt " + res.optString("plan_label") + " cho " + res.optString("customer") + ".";
        runOnUiThread(() -> {
          if (destroyed) return;
          setStatus(msg);
          loadPanel();
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể kích hoạt.";
        runOnUiThread(() -> {
          if (!destroyed) setStatus(msg);
        });
      }
    });
  }

  private void promptVoidOrder(String orderId, String customer) {
    EditText reasonEt = new EditText(this);
    reasonEt.setHint("Lý do hủy đơn");
    reasonEt.setSingleLine(true);
    new AlertDialog.Builder(this)
        .setTitle("Hủy đơn của " + customer + "?")
        .setView(reasonEt)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          String reason = reasonEt.getText().toString().trim();
          if (reason.length() < 3) {
            setStatus("Nhập lý do tối thiểu 3 ký tự.");
            return;
          }
          Context app = getApplicationContext();
          worker.execute(() -> {
            try {
              JSONObject payload = new JSONObject();
              payload.put("order_id", orderId);
              payload.put("reason", reason);
              AccountCenterApi.postOp(app, "admin_order_void", payload);
              runOnUiThread(() -> {
                if (destroyed) return;
                setStatus("Đã hủy đơn.");
                loadPanel();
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
