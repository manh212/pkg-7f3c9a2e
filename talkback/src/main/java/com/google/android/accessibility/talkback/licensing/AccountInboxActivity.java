package com.google.android.accessibility.talkback.licensing;

import android.app.Activity;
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

public final class AccountInboxActivity extends Activity {
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private LinearLayout body;
  private TextView status;
  private boolean destroyed;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    setTitle("Hộp thư thông báo");

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Color.parseColor("#F5F7FA"));
    int pad = dp(12);
    root.setPadding(pad, pad, pad, pad);

    LinearLayout top = new LinearLayout(this);
    top.setOrientation(LinearLayout.HORIZONTAL);
    TextView title = new TextView(this);
    title.setText("Hộp thư thông báo");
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
    HelpCenterUnreadStore.clear(this, HelpCenterUnreadStore.BUCKET_ACCOUNT);
    loadInbox();
  }

  private void loadInbox() {
    setStatus("");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        JSONObject res = AccountCenterApi.postOp(app, "inbox_list", null);
        JSONArray items = res.optJSONArray("items");
        AccountCenterApi.cacheInbox(app, items);
        runOnUiThread(() -> {
          if (!destroyed) renderItems(items, false);
        });
      } catch (Exception e) {
        JSONArray cached = AccountCenterApi.cachedInbox(app);
        runOnUiThread(() -> {
          if (!destroyed) renderItems(cached, true);
        });
      }
    });
  }

  private void renderItems(JSONArray items, boolean fromCache) {
    body.removeAllViews();
    if (fromCache) {
      setStatus("Đang hiển thị thông báo đã lưu.");
    } else {
      setStatus("");
    }
    button("Tải lại", this::loadInbox);
    if (items == null || items.length() == 0) {
      card("Chưa có thông báo.");
      return;
    }
    for (int i = 0; i < items.length(); i++) {
      JSONObject it = items.optJSONObject(i);
      if (it == null) continue;
      String title = it.optString("title", "").trim();
      String text = it.optString("body", "").trim();
      long ts = it.optLong("ts", 0L);
      StringBuilder sb = new StringBuilder();
      if (!title.isEmpty()) sb.append(title);
      if (!text.isEmpty()) {
        if (sb.length() > 0) sb.append("\n");
        sb.append(text);
      }
      if (ts > 0L) {
        sb.append("\n").append(AccountCenterApi.formatTime(ts));
      }
      card(sb.toString());
    }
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
