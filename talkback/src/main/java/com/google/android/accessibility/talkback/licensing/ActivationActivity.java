package com.google.android.accessibility.talkback.licensing;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Locale;

public final class ActivationActivity extends Activity {
  private LinearLayout layout;
  private TextView status, roleBadge;
  private EditText username, password;
  private Button login, register, check, resellerBtn;
  private boolean busy;

  @Override public void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    setTitle("Tài khoản Meridian");
    ScrollView page = new ScrollView(this);
    layout = new LinearLayout(this);
    layout.setOrientation(LinearLayout.VERTICAL);
    int pad = Math.round(16 * getResources().getDisplayMetrics().density);
    layout.setPadding(pad, pad, pad, pad);
    page.addView(layout);
    setContentView(page);
    status = new TextView(this);
    status.setText(AccountSession.status());
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    layout.addView(status);
    username = field("Tên đăng nhập", InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    username.setText(AccountSession.username(this));
    password = field("Mật khẩu", InputType.TYPE_TEXT_VARIATION_PASSWORD);
    login = button("Đăng nhập", v -> submit("login"));
    register = button("Tạo tài khoản", v -> submit("register"));
    check = button("Kiểm tra kích hoạt", v -> submit("session"));
    button("Hỗ trợ", v -> startActivity(new Intent(this, SupportActivity.class)));
    username.requestFocus();
    if (!AccountSession.device(this).isEmpty()) submit("session");
  }

  private EditText field(String title, int flags) {
    EditText input = new EditText(this);
    input.setHint(title);
    input.setSingleLine(true);
    input.setInputType(InputType.TYPE_CLASS_TEXT | flags);
    input.setSaveEnabled(false);
    layout.addView(input);
    return input;
  }

  private Button button(String title, View.OnClickListener listener) {
    Button item = new Button(this);
    item.setText(title);
    item.setAllCaps(false);
    item.setOnClickListener(listener);
    layout.addView(item);
    return item;
  }

  private void pending(boolean value) {
    busy = value;
    login.setEnabled(!busy);
    register.setEnabled(!busy);
    check.setEnabled(!busy);
  }

  static boolean validUsername(String name, boolean registering) {
    return name.length() >= 3 && name.length() <= (registering ? 30 : 32)
        && name.matches("[a-z0-9._-]+");
  }

  static boolean validPassword(String secret, boolean registering) {
    int length = secret.codePointCount(0, secret.length());
    return length >= (registering ? 8 : 3) && length <= (registering ? 64 : 128) && !secret.trim().isEmpty()
        && secret.indexOf(0) < 0 && secret.indexOf('\r') < 0 && secret.indexOf('\n') < 0;
  }

  private void submit(String action) {
    if (busy) return;
    String name = username.getText().toString().trim().toLowerCase(Locale.ROOT);
    String secret = password.getText().toString();
    if (!action.equals("session")) {
      boolean registering = action.equals("register");
      if (!validUsername(name, registering)) {
        username.setError(registering ? "Tên đăng nhập cần từ 3 đến 30 ký tự. Dùng chữ không dấu, số, dấu chấm, gạch ngang hoặc gạch dưới." : "Tên đăng nhập không hợp lệ.");
        username.requestFocus();
        return;
      }
      if (!validPassword(secret, registering)) {
        password.setError(registering ? "Mật khẩu cần từ 8 đến 64 ký tự." : "Mật khẩu không hợp lệ.");
        password.requestFocus();
        return;
      }
      password.setText("");
    } else if (AccountSession.device(this).isEmpty()) {
      status.setText("Hãy đăng nhập hoặc tạo tài khoản.");
      return;
    }
    pending(true);
    status.setText("Đang xác thực…");
    AccountSession.submit(this, action, name, action.equals("session") ? "" : secret, message -> {
      if (isDestroyed() || isFinishing()) return;
      pending(false);
      status.setText(message);
      refreshRoleUi();
    });
  }

  private void refreshRoleUi() {
    if (!AccountSession.active()) {
      if (roleBadge != null) roleBadge.setVisibility(View.GONE);
      if (resellerBtn != null) resellerBtn.setVisibility(View.GONE);
      return;
    }
    AccountSession.WORKER.execute(() -> {
      try {
        org.json.JSONObject me = ResellerPanelActivity.fetchMyRole(getApplicationContext());
        String label = me.optString("role_label", "Thành viên");
        org.json.JSONObject caps = me.optJSONObject("capabilities");
        boolean canResell = caps != null && caps.optBoolean("reseller_activate", false);
        runOnUiThread(() -> {
          if (isDestroyed() || isFinishing()) return;
          if (roleBadge == null) {
            roleBadge = new TextView(this);
            layout.addView(roleBadge);
          }
          roleBadge.setText("Thẻ vai trò: " + label);
          roleBadge.setVisibility(View.VISIBLE);
          if (canResell) {
            if (resellerBtn == null) {
              resellerBtn = button("Bảng Cộng tác viên", v -> startActivity(new Intent(this, ResellerPanelActivity.class)));
            }
            resellerBtn.setVisibility(View.VISIBLE);
          } else if (resellerBtn != null) {
            resellerBtn.setVisibility(View.GONE);
          }
        });
      } catch (Exception ignored) {
      }
    });
  }
}
