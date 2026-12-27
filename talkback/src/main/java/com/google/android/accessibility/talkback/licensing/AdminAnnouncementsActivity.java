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
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public final class AdminAnnouncementsActivity extends Activity {
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private LinearLayout body;
  private TextView status;
  private boolean destroyed;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    setTitle("Thông báo hệ thống");

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Color.parseColor("#F5F7FA"));
    int pad = dp(12);
    root.setPadding(pad, pad, pad, pad);

    LinearLayout top = new LinearLayout(this);
    top.setOrientation(LinearLayout.HORIZONTAL);
    TextView title = new TextView(this);
    title.setText("Thông báo hệ thống");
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
    loadAnnouncements();
  }

  private void loadAnnouncements() {
    setStatus("");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject res = AccountCenterApi.postOp(app, "admin_announce_list", null);
        runOnUiThread(() -> {
          if (!destroyed) renderList(res.optJSONArray("announcements"));
        });
      } catch (Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "Không thể tải thông báo.";
        runOnUiThread(() -> {
          if (!destroyed) {
            body.removeAllViews();
            setStatus(msg);
            button("Thử lại", this::loadAnnouncements);
          }
        });
      }
    });
  }

  private void renderList(JSONArray list) {
    body.removeAllViews();
    button("Gửi thông báo mới", this::promptCreate);
    if (list == null || list.length() == 0) {
      card("Chưa có thông báo đang phát.");
      return;
    }
    for (int i = 0; i < list.length(); i++) {
      JSONObject n = list.optJSONObject(i);
      if (n == null) continue;
      String id = n.optString("id");
      String text = n.optString("text");
      long ts = n.optLong("updated_at", 0L);
      card(text + "\n" + AccountCenterApi.formatTime(ts));
      if (n.optBoolean("can_withdraw", false)) {
        button("Thu hồi thông báo", () -> confirmWithdraw(id));
      }
    }
  }

  private void promptCreate() {
    EditText msgEt = new EditText(this);
    msgEt.setHint("Nội dung thông báo");
    msgEt.setMinLines(3);
    new AlertDialog.Builder(this)
        .setTitle("Gửi thông báo mới")
        .setView(msgEt)
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          String msg = msgEt.getText().toString().trim();
          if (msg.isEmpty()) {
            setStatus("Nhập nội dung thông báo.");
            return;
          }
          Context app = getApplicationContext();
          worker.execute(() -> {
            try {
              AccountCenterApi.postOp(app, "admin_announce_create", new JSONObject().put("message", msg));
              runOnUiThread(() -> {
                if (destroyed) return;
                setStatus("Đã gửi thông báo.");
                loadAnnouncements();
              });
            } catch (Exception e) {
              String err = e.getMessage() != null ? e.getMessage() : "Không thể gửi thông báo.";
              runOnUiThread(() -> {
                if (!destroyed) setStatus(err);
              });
            }
          });
        })
        .show();
  }

  private void confirmWithdraw(String id) {
    new AlertDialog.Builder(this)
        .setTitle("Thu hồi thông báo này?")
        .setNegativeButton("Hủy", null)
        .setPositiveButton("Xác nhận", (d, w) -> {
          Context app = getApplicationContext();
          worker.execute(() -> {
            try {
              AccountCenterApi.postOp(app, "admin_announce_withdraw", new JSONObject().put("id", id));
              runOnUiThread(() -> {
                if (destroyed) return;
                setStatus("Đã thu hồi thông báo.");
                loadAnnouncements();
              });
            } catch (Exception e) {
              String err = e.getMessage() != null ? e.getMessage() : "Không thể thu hồi thông báo.";
              runOnUiThread(() -> {
                if (!destroyed) setStatus(err);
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
