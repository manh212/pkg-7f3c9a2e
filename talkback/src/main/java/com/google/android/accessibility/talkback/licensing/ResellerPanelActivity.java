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
import io.meridian.licensing.VpsConnection;
import io.meridian.licensing.VpsTlsPinning;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * In-app Reseller & Role Panel for Meridian.
 * All role and credit-limit checks are enforced strictly on the VPS; tampered APKs cannot bypass them.
 */
public final class ResellerPanelActivity extends Activity {
  static final String EXTRA_AUTO_ACTIVATE = "auto_activate";
  private boolean autoActivatePending;
  private static final SimpleDateFormat FMT =
      new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault());
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private LinearLayout body;
  private TextView status;
  private boolean destroyed;

  /** Fetches the authenticated account's server-verified role record (/api/v1/roles/me). */
  static JSONObject fetchMyRole(Context context) throws Exception {
    return requestJson(context.getApplicationContext(), "GET", "/api/v1/roles/me", null);
  }

  static JSONObject fetchResellerSummary(Context context) throws Exception {
    return requestJson(context.getApplicationContext(), "GET", "/api/v1/reseller/summary", null);
  }

  private static JSONObject requestJson(
      Context context, String method, String path, JSONObject payload) throws Exception {
    String origin = VpsConnection.resolveOrigin(context);
    String bearer = AccountSession.distributionBearer(context);
    HttpsURLConnection conn = (HttpsURLConnection) new URL(origin + path).openConnection();
    VpsTlsPinning.apply(conn);
    try {
      conn.setConnectTimeout(12000);
      conn.setReadTimeout(20000);
      conn.setUseCaches(false);
      conn.setInstanceFollowRedirects(false);
      conn.setRequestMethod(method);
      conn.setRequestProperty("Authorization", "Bearer " + bearer);
      if (payload != null) {
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setDoOutput(true);
        byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream out = conn.getOutputStream()) {
          out.write(bytes);
        }
      }
      int code = conn.getResponseCode();
      InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
      String raw = stream != null ? readBounded(stream, 262144) : "";
      if (code < 200 || code >= 300) {
        String detail = extractErrorDetail(raw, code);
        throw new IOException(detail);
      }
      return new JSONObject(raw);
    } finally {
      conn.disconnect();
    }
  }

  private static String readBounded(InputStream input, int limit) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[4096];
    for (int n; (n = input.read(buf)) != -1; ) {
      if (out.size() + n > limit) throw new IOException("Phản hồi quá lớn.");
      out.write(buf, 0, n);
    }
    return out.toString("UTF-8");
  }

  private static String extractErrorDetail(String raw, int code) {
    try {
      JSONObject obj = new JSONObject(raw);
      String detail = obj.optString("detail", "").trim();
      if (!detail.isEmpty()) return detail;
    } catch (Exception ignored) {
    }
    if (code == 401) return "Phiên đăng nhập đã hết hạn. Hãy kiểm tra lại kích hoạt.";
    if (code == 403) return "Tài khoản không có quyền thực hiện thao tác này.";
    if (code == 429) return "Quá nhiều yêu cầu. Hãy thử lại sau.";
    return "Máy chủ chưa xử lý được yêu cầu (mã " + code + ").";
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    setTitle("Bảng Cộng tác viên Meridian");

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Color.parseColor("#F5F7FA"));
    int pad = dp(12);
    root.setPadding(pad, pad, pad, pad);

    LinearLayout top = new LinearLayout(this);
    top.setOrientation(LinearLayout.HORIZONTAL);
    TextView title = new TextView(this);
    title.setText("Bảng Cộng tác viên");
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
    status.setText("Đang tải dữ liệu từ máy chủ…");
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

    loadPanel();
  }

  private void loadPanel() {
    setStatus("Đang đồng bộ sổ cộng tác viên…");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject summary = requestJson(app, "GET", "/api/v1/reseller/summary", null);
        JSONObject orders = requestJson(app, "GET", "/api/v1/reseller/orders", null);
        runOnUiThread(() -> {
          if (!destroyed) renderPanel(summary, orders);
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể kết nối máy chủ.";
        runOnUiThread(() -> {
          if (destroyed) return;
          body.removeAllViews();
          setStatus("Lỗi: " + msg);
          cardColored(msg, "#FEE2E2", "#FCA5A5");
          button("Thử tải lại", this::loadPanel);
        });
      }
    });
  }

  private void renderPanel(JSONObject summary, JSONObject ordersObj) {
    body.removeAllViews();
    String uname = summary.optString("username", "");
    String roleLabel = summary.optString("role_label", "Cộng tác viên");
    int comm = summary.optInt("commission_pct", 20);
    long uDue = summary.optLong("unsettled_due", 0L);
    long lim = summary.optLong("credit_limit", 3000000L);
    int uCount = summary.optInt("unsettled_count", 0);
    int dailyCount = summary.optInt("daily_count", 0);
    int dailyLim = summary.optInt("daily_limit", 20);
    long settledTotal = summary.optLong("settled_total", 0L);
    long totalComm = summary.optLong("total_commission", 0L);
    boolean susp = summary.optBoolean("suspended", false);

    setStatus("Đã cập nhật sổ CTV cho " + uname + ".");
    String info = "Tài khoản: " + uname + " [" + roleLabel + "]"
        + (susp ? "\n⚠ Quyền CTV đang tạm khóa bởi quản trị." : "")
        + "\nCông nợ chưa chốt: " + money(uDue) + " / " + money(lim)
        + "\nĐơn chờ xác nhận: " + uCount
        + "\nHoa hồng: " + comm + "% | Tổng hoa hồng: " + money(totalComm)
        + "\nĐã chốt sổ: " + money(settledTotal)
        + "\nĐơn trong 24h qua: " + dailyCount + " / " + dailyLim;
    if (susp || (lim > 0 && uDue * 100 >= lim * 80)) {
      cardColored(info, "#FEF3C7", "#FCD34D");
    } else {
      card(info);
    }

    JSONArray plans = summary.optJSONArray("plans");
    button("Kích hoạt gói mới cho khách", () -> promptActivate(plans, comm));
    if (autoActivatePending) {
      autoActivatePending = false;
      promptActivate(plans, comm);
    }
    button("Làm mới sổ đơn", this::loadPanel);

    heading("Đơn mình đã kích hoạt");
    JSONArray orders = ordersObj.optJSONArray("orders");
    if (orders == null || orders.length() == 0) {
      card("Bạn chưa kích hoạt đơn nào.");
      return;
    }
    for (int i = 0; i < orders.length(); i++) {
      JSONObject o = orders.optJSONObject(i);
      if (o == null) continue;
      boolean settled = o.optBoolean("settled", false);
      boolean voided = o.optBoolean("voided", false);
      String st = voided
          ? "Đã thu hồi (" + o.optString("void_reason") + ")"
          : (settled ? "Đã chốt sổ (" + o.optString("settled_ref") + ")" : "Chờ xác nhận");
      String txt = o.optString("customer_username") + " | " + o.optString("plan_label")
          + "\nGiá bán CTV: " + money(o.optLong("sale_price", 0L))
          + " | Hoa hồng: " + money(o.optLong("commission_amount", 0L))
          + "\nCần nộp lại: " + money(o.optLong("net_due", 0L))
          + "\nThời gian: " + fmtTime(o.optLong("created", 0L)) + " | " + st;
      if (voided) {
        cardColored(txt, "#F3F4F6", "#D1D5DB");
      } else if (settled) {
        cardColored(txt, "#ECFDF5", "#A7F3D0");
      } else {
        card(txt);
      }
    }
  }

  private void promptActivate(JSONArray plans, int commPct) {
    if (plans == null || plans.length() == 0) {
      setStatus("Hiện chưa có gói cước nào đang mở bán.");
      return;
    }
    ArrayList<String> codes = new ArrayList<>();
    ArrayList<String> labels = new ArrayList<>();
    for (int i = 0; i < plans.length(); i++) {
      JSONObject pl = plans.optJSONObject(i);
      if (pl == null) continue;
      codes.add(pl.optString("code"));
      long listP = pl.optLong("list_price", 0L);
      long saleP = pl.optLong("sale_price", 0L);
      long netP = pl.optLong("net_due", 0L);
      labels.add(pl.optString("label")
          + " — Giá CTV: " + money(saleP)
          + " (Niêm yết: " + money(listP) + ", nộp lại: " + money(netP) + ")");
    }
    if (codes.isEmpty()) {
      setStatus("Hiện chưa có gói cước nào đang mở bán.");
      return;
    }

    final int[] picked = {0};
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(dp(16), dp(8), dp(16), dp(8));

    EditText custEt = new EditText(this);
    custEt.setHint("Tên đăng nhập của khách");
    custEt.setSingleLine(true);
    custEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    box.addView(custEt);

    Button pickPlan = new Button(this);
    pickPlan.setText("Gói: " + labels.get(0));
    pickPlan.setAllCaps(false);
    pickPlan.setOnClickListener(v -> new AlertDialog.Builder(this)
        .setTitle("Chọn gói kích hoạt (hoa hồng " + commPct + "%)")
        .setItems(labels.toArray(new String[0]), (d, which) -> {
          picked[0] = which;
          pickPlan.setText("Gói: " + labels.get(which));
        }).show());
    box.addView(pickPlan);

    EditText noteEt = new EditText(this);
    noteEt.setHint("Ghi chú (tùy chọn)");
    noteEt.setSingleLine(true);
    box.addView(noteEt);

    new AlertDialog.Builder(this)
        .setTitle("Kích hoạt bản quyền cho khách")
        .setView(box)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Kích hoạt ngay", (d, w) -> {
          String cust = custEt.getText().toString().trim().toLowerCase(Locale.ROOT);
          if (cust.length() < 3) {
            setStatus("Tên đăng nhập của khách phải có ít nhất 3 ký tự.");
            return;
          }
          String code = codes.get(picked[0]);
          String note = noteEt.getText().toString().trim();
          submitActivate(cust, code, note);
        }).show();
  }

  private void submitActivate(String customer, String planCode, String note) {
    setStatus("Đang kích hoạt cho " + customer + "…");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject payload = new JSONObject();
        payload.put("username", customer);
        payload.put("plan_code", planCode);
        if (!note.isEmpty()) payload.put("note", note);
        JSONObject res = requestJson(app, "POST", "/api/v1/reseller/activate", payload);
        String msg = "Đã kích hoạt " + res.optString("plan_label")
            + " cho " + res.optString("customer")
            + ". Số tiền ghi công nợ: " + money(res.optLong("net_due", 0L)) + ".";
        runOnUiThread(() -> {
          if (destroyed) return;
          setStatus(msg);
          loadPanel();
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể kích hoạt.";
        runOnUiThread(() -> {
          if (!destroyed) setStatus("Lỗi: " + msg);
        });
      }
    });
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

  private static String fmtTime(long ts) {
    if (ts <= 0L) return "Chưa đặt";
    return FMT.format(new Date(ts * 1000L));
  }

  @Override
  protected void onDestroy() {
    destroyed = true;
    worker.shutdownNow();
    super.onDestroy();
  }
}
