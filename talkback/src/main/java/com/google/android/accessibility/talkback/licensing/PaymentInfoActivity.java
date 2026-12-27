package com.google.android.accessibility.talkback.licensing;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.meridian.licensing.VpsConnection;
import io.meridian.licensing.VpsTlsPinning;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Displays VPS-managed pricing plans, anti-sharing & transfer rules, and payment QR code.
 * Pricing, rules, and QR image are fetched live from the VPS so they can be updated centrally.
 */
public final class PaymentInfoActivity extends Activity {
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private LinearLayout body;
  private TextView status;
  private volatile byte[] qrBytes;
  private boolean destroyed;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    setTitle("Gia hạn và thanh toán");

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Color.parseColor("#F5F7FA"));
    int pad = dp(12);
    root.setPadding(pad, pad, pad, pad);

    LinearLayout top = new LinearLayout(this);
    top.setOrientation(LinearLayout.HORIZONTAL);
    TextView title = new TextView(this);
    title.setText("Gia hạn và thanh toán");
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
    loadInfo();
  }

  private void loadInfo() {
    body.removeAllViews();
    qrBytes = null;
    setStatus("");
    Context app = getApplicationContext();
    worker.execute(() -> {
      try {
        String origin = VpsConnection.resolveOrigin(app);
        JSONObject info = new JSONObject(
            new String(fetchBytes(origin + "/api/v1/payment/info"), StandardCharsets.UTF_8));
        byte[] qr = null;
        if (info.optBoolean("has_qr", false)) {
          String qrPath = info.optString("qr_path", "/api/v1/payment/qr");
          if (qrPath.startsWith("/")) {
            try {
              qr = fetchBytes(origin + qrPath);
            } catch (Exception ignored) {
            }
          }
        }
        final byte[] finalQr = qr;
        runOnUiThread(() -> {
          if (!destroyed) renderInfo(info, finalQr);
        });
      } catch (Exception e) {
        runOnUiThread(() -> {
          if (destroyed) return;
          setStatus("Chưa tải được thông tin thanh toán từ máy chủ.");
          button("Thử lại", this::loadInfo);
        });
      }
    });
  }

  private void renderInfo(JSONObject info, byte[] qr) {
    body.removeAllViews();
    qrBytes = qr;
    setStatus("");

    String username = AccountSession.username(this);
    String transferNote = username == null ? "" : username.trim();
    if (!AccountSession.device(this).isEmpty()) {
      card(AccountSession.licenseSummary(this));
    }

    JSONArray plans = info.optJSONArray("plans");
    if (plans != null && plans.length() > 0) {
      heading("Bảng giá");
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < plans.length(); i++) {
        JSONObject p = plans.optJSONObject(i);
        if (p == null) continue;
        if (sb.length() > 0) sb.append("\n");
        sb.append(p.optString("label", p.optString("code")))
            .append(": ")
            .append(money(p.optLong("price", 0)));
      }
      card(sb.toString());
    }

    String bankName = info.optString("bank_name", "Techcombank").trim();
    String bankAcc = info.optString("bank_account", "8888 8803 72").trim();
    String bankRaw = info.optString("bank_account_raw", bankAcc.replace(" ", "")).trim();
    if (!bankAcc.isEmpty()) {
      heading("Chuyển khoản");
      card((bankName.isEmpty() ? "" : bankName + " ") + bankAcc);
      button("Sao chép số tài khoản", () -> {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
          cm.setPrimaryClip(ClipData.newPlainText("Số tài khoản", bankRaw));
          setStatus("Đã sao chép: " + bankRaw);
        }
      });
    }

    if (!transferNote.isEmpty()) {
      card("Nội dung: " + transferNote);
      button("Sao chép nội dung chuyển khoản", () -> {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
          cm.setPrimaryClip(ClipData.newPlainText("Nội dung chuyển khoản", transferNote));
          setStatus("Đã sao chép: " + transferNote);
        }
      });
    }

    if (qr != null && qr.length > 0) {
      Bitmap bmp = BitmapFactory.decodeByteArray(qr, 0, qr.length);
      if (bmp != null) {
        heading("Mã QR thanh toán");
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(bmp);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setContentDescription("Mã QR thanh toán");
        iv.setBackground(cardBg("#FFFFFF", "#D1D5DB"));
        iv.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(-1, -2);
        ilp.topMargin = dp(4);
        ilp.bottomMargin = dp(6);
        body.addView(iv, ilp);
        button("Lưu ảnh mã QR", this::saveQrToGallery);
      }
    }

    JSONArray rules = info.optJSONArray("rules");
    if (rules != null && rules.length() > 0) {
      heading("Lưu ý");
      StringBuilder rsb = new StringBuilder();
      for (int i = 0; i < rules.length(); i++) {
        String r = rules.optString(i, "").trim();
        if (r.isEmpty()) continue;
        if (rsb.length() > 0) rsb.append("\n\n");
        rsb.append("• ").append(r);
      }
      if (rsb.length() > 0) card(rsb.toString());
    }

    String help = info.optString("payment_help", "").trim();
    if (!help.isEmpty()) {
      card(help);
    }

    heading("Liên hệ hỗ trợ");
    JSONArray contacts = info.optJSONArray("contacts");
    if (contacts != null && contacts.length() > 0) {
      for (int i = 0; i < contacts.length(); i++) {
        JSONObject c = contacts.optJSONObject(i);
        if (c == null) continue;
        SupportContact contact = parseSupportContact(c);
        if (contact == null) continue;
        button(contact.label, () -> showContactChooser(contact));
      }
    } else {
      for (SupportContact contact : DEFAULT_CONTACTS) {
        button(contact.label, () -> showContactChooser(contact));
      }
    }
  }

  private void saveQrToGallery() {
    byte[] data = qrBytes;
    if (data == null || data.length == 0) {
      setStatus("Chưa có ảnh mã QR để lưu.");
      return;
    }
    worker.execute(() -> {
      try {
        String fileName = "Meridian_QR_ThanhToan.jpg";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          ContentValues cv = new ContentValues();
          cv.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
          cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
          cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Meridian");
          Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
          if (uri == null) throw new IllegalStateException("Không tạo được tệp ảnh.");
          try (OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new IllegalStateException("Không mở được luồng ghi ảnh.");
            out.write(data);
          }
        } else {
          File dir = new File(
              Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
              "Meridian");
          if (!dir.exists()) dir.mkdirs();
          File outFile = new File(dir, fileName);
          try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(data);
          }
        }
        runOnUiThread(() -> {
          if (!destroyed) setStatus("Đã lưu ảnh mã QR vào thư viện ảnh.");
        });
      } catch (Exception e) {
        runOnUiThread(() -> {
          if (!destroyed) setStatus("Không lưu được ảnh mã QR.");
        });
      }
    });
  }

  private static byte[] fetchBytes(String urlStr) throws Exception {
    HttpsURLConnection conn = (HttpsURLConnection) new URL(urlStr).openConnection();
    try {
      VpsTlsPinning.apply(conn);
      conn.setConnectTimeout(15000);
      conn.setReadTimeout(15000);
      conn.setUseCaches(false);
      conn.setInstanceFollowRedirects(false);
      conn.setRequestMethod("GET");
      int code = conn.getResponseCode();
      if (code < 200 || code >= 300) {
        throw new IllegalStateException("HTTP " + code);
      }
      try (InputStream in = conn.getInputStream();
           ByteArrayOutputStream out = new ByteArrayOutputStream()) {
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
          out.write(buf, 0, n);
        }
        return out.toByteArray();
      }
    } finally {
      conn.disconnect();
    }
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

  private static final class SupportContact {
    final String label;
    final String facebook;
    final String messenger;
    final String zalo;
    final String telegram;
    final String phone;
    final String legacyLabel;
    final String legacyUrl;

    SupportContact(
        String label,
        String facebook,
        String messenger,
        String zalo,
        String telegram,
        String phone,
        String legacyLabel,
        String legacyUrl) {
      this.label = label;
      this.facebook = facebook;
      this.messenger = messenger;
      this.zalo = zalo;
      this.telegram = telegram;
      this.phone = phone;
      this.legacyLabel = legacyLabel;
      this.legacyUrl = legacyUrl;
    }
  }

  private static final SupportContact[] DEFAULT_CONTACTS = {
    new SupportContact(
        "Liên hệ nhà phát triển",
        "https://www.facebook.com/share/1Bscgg2MPs/",
        "",
        "",
        "",
        "",
        "Liên hệ nhà phát triển",
        "https://www.facebook.com/share/1Bscgg2MPs/"),
    new SupportContact(
        "Quản trị viên 1 – Nguyễn Quyết Thắng",
        "https://www.facebook.com/share/155JQkRDEuS/",
        "",
        "",
        "",
        "0388912661",
        "Liên hệ quản trị viên 1",
        "https://www.facebook.com/share/155JQkRDEuS/"),
    new SupportContact(
        "Quản trị viên 2 – Huỳnh Ngọc Nhi",
        "https://www.facebook.com/share/1GpGSdLo3B/",
        "",
        "http://zaloapp.com/qr/p/ry65vuyrgktq",
        "",
        "0974939074",
        "Liên hệ quản trị viên 2",
        "https://www.facebook.com/share/1GpGSdLo3B/"),
    new SupportContact(
        "Quản trị viên 3 – Lê Phương",
        "https://www.facebook.com/share/1CfvFecjqy/",
        "",
        "",
        "",
        "0985083040",
        "Liên hệ quản trị viên 3",
        "https://www.facebook.com/share/1CfvFecjqy/"),
    new SupportContact(
        "Quản trị viên 4 – Nguyễn Trần Đức Vương",
        "https://www.facebook.com/share/1ESk7PAkxr/",
        "",
        "http://zaloapp.com/qr/p/d6axmvm0nbfh",
        "",
        "0396526546",
        "Liên hệ quản trị viên 4",
        "https://www.facebook.com/share/1CaqzchT8j/"),
    new SupportContact(
        "Quản trị viên 5 – Nguyễn Hữu Cường",
        "https://www.facebook.com/share/1JEQSNtXu8/",
        "",
        "",
        "",
        "0363116704",
        "Liên hệ quản trị viên 5",
        "https://www.facebook.com/share/1JEQSNtXu8/"),
    new SupportContact(
        "Quản trị viên 6 – Dương Thị Diễm Hương",
        "https://www.facebook.com/share/1FakdKHmcD/",
        "",
        "",
        "https://t.me/Huong_2008",
        "",
        "Liên hệ quản trị viên 6",
        "https://www.facebook.com/share/1FakdKHmcD/"),
  };

  private static SupportContact parseSupportContact(JSONObject c) {
    String label = c.optString("label", "").trim();
    String url = c.optString("url", "").trim();
    String facebook = c.optString("facebook", "").trim();
    if (facebook.isEmpty()) facebook = url;
    String messenger = c.optString("messenger", "").trim();
    String zalo = c.optString("zalo", "").trim();
    String telegram = c.optString("telegram", "").trim();
    String phone = c.optString("phone", "").trim();

    for (SupportContact def : DEFAULT_CONTACTS) {
      boolean matchesLegacy =
          (!label.isEmpty() && (label.equalsIgnoreCase(def.legacyLabel) || label.equalsIgnoreCase(def.label)))
              || (!url.isEmpty() && url.equalsIgnoreCase(def.legacyUrl));
      if (matchesLegacy) {
        if (label.isEmpty() || label.equalsIgnoreCase(def.legacyLabel)) {
          label = def.label;
        }
        if (facebook.isEmpty() || facebook.equalsIgnoreCase(def.legacyUrl)) {
          facebook = def.facebook;
        }
        if (messenger.isEmpty()) messenger = def.messenger;
        if (zalo.isEmpty()) zalo = def.zalo;
        if (telegram.isEmpty()) telegram = def.telegram;
        if (phone.isEmpty()) phone = def.phone;
        break;
      }
    }
    if (label.isEmpty()) return null;
    if (facebook.isEmpty()
        && messenger.isEmpty()
        && zalo.isEmpty()
        && telegram.isEmpty()
        && phone.isEmpty()) {
      return null;
    }
    return new SupportContact(label, facebook, messenger, zalo, telegram, phone, "", "");
  }

  private void showContactChooser(SupportContact contact) {
    List<String> labels = new ArrayList<>();
    List<Runnable> actions = new ArrayList<>();
    if (!contact.facebook.isEmpty()) {
      labels.add("Facebook");
      actions.add(() -> openExternalUrl(contact.facebook));
    }
    if (!contact.messenger.isEmpty()) {
      labels.add("Messenger");
      actions.add(() -> openExternalUrl(contact.messenger));
    }
    if (!contact.zalo.isEmpty()) {
      labels.add("Zalo");
      actions.add(() -> openExternalUrl(contact.zalo));
    }
    if (!contact.telegram.isEmpty()) {
      labels.add("Telegram");
      actions.add(() -> openExternalUrl(contact.telegram));
    }
    if (!contact.phone.isEmpty()) {
      labels.add("Gọi " + contact.phone);
      actions.add(() -> openPhoneDialer(contact.phone));
    }
    if (labels.isEmpty()) {
      setStatus("Chưa có phương thức liên hệ.");
      return;
    }
    new AlertDialog.Builder(this)
        .setTitle(contact.label)
        .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
        .setNegativeButton("Đóng", null)
        .show();
  }

  private void openPhoneDialer(String phone) {
    try {
      startActivity(new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(phone))));
    } catch (Exception e) {
      setStatus("Không mở được trình gọi điện.");
    }
  }

  private void openExternalUrl(String url) {
    try {
      startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
    } catch (Exception e) {
      setStatus("Không mở được liên kết.");
    }
  }

  private void setStatus(String s) {
    if (status != null) {
      String text = s == null ? "" : s;
      status.setText(text);
      status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }
  }

  private int dp(int n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  private static String money(long v) {
    return NumberFormat.getInstance(Locale.US).format(v).replace(',', '.') + " đ";
  }

  @Override
  protected void onDestroy() {
    destroyed = true;
    worker.shutdownNow();
    super.onDestroy();
  }
}
