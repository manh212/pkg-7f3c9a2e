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
  private Button login, register, check, resellerBtn, logoutBtn;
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
    check = button("Kiểm tra kích hoạt", v -> submit("session", true));
    button("Hỗ trợ", v -> startActivity(new Intent(this, SupportActivity.class)));
    username.requestFocus();
    syncAuthButtons();
    if (!AccountSession.device(this).isEmpty() && !AccountSession.needsSignIn(this)) submit("session");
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
    submit(action, false);
  }

  private void submit(String action, boolean explicitEnrollmentCheck) {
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
    AccountSession.submit(this, action, name, action.equals("session") ? "" : secret, explicitEnrollmentCheck, message -> {
      if (isDestroyed() || isFinishing()) return;
      pending(false);
      status.setText(message);
      syncAuthButtons();
      refreshRoleUi();
      maybePromptAiScreenReaderVoice();
    });
  }

  private void maybePromptAiScreenReaderVoice() {
    if (!DeviceLicenseManager.isLicensed(this)) return;
    android.content.SharedPreferences prefs =
        com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(this);
    if (prefs.getBoolean(
        com.google.android.accessibility.talkback.aitts.AiVoiceModels.PREF_AI_VOICE_ACTIVATION_PROMPTED,
        false)) {
      return;
    }
    String currentEngine =
        com.google.android.accessibility.utils.output.FailoverTextToSpeech.getSelectedEngine(this);
    if (com.google.android.accessibility.utils.output.InternalAiTts.isAiEngine(currentEngine)) {
      prefs.edit()
          .putBoolean(
              com.google.android.accessibility.talkback.aitts.AiVoiceModels.PREF_AI_VOICE_ACTIVATION_PROMPTED,
              true)
          .apply();
      return;
    }
    prefs.edit()
        .putBoolean(
            com.google.android.accessibility.talkback.aitts.AiVoiceModels.PREF_AI_VOICE_ACTIVATION_PROMPTED,
            true)
        .apply();
    new android.app.AlertDialog.Builder(this)
        .setTitle("Tải giọng nói AI cho trình đọc màn hình")
        .setMessage("Tài khoản đã được kích hoạt. Bạn có muốn tải giọng nói AI dành cho trình đọc màn hình (khoảng 313 MB) và đặt làm giọng đọc mặc định không?")
        .setNegativeButton("Để sau", null)
        .setPositiveButton("Tải và đặt mặc định", (d, w) -> {
          com.google.android.accessibility.talkback.aitts.AiVoiceModels.INSTANCE
              .requestDefaultAiVoiceActivation(this);
          status.setText("Đang tải giọng nói AI cho trình đọc màn hình…");
        })
        .show();
  }

  private void syncAuthButtons() {
    boolean signedIn = !AccountSession.device(this).isEmpty() && !AccountSession.needsSignIn(this);
    login.setVisibility(signedIn ? View.GONE : View.VISIBLE);
    register.setVisibility(signedIn ? View.GONE : View.VISIBLE);
    username.setEnabled(!signedIn);
    password.setVisibility(signedIn ? View.GONE : View.VISIBLE);
    if (signedIn) {
      if (logoutBtn == null) {
        logoutBtn = button("Đăng xuất", v -> new android.app.AlertDialog.Builder(this)
            .setTitle("Đăng xuất tài khoản?")
            .setMessage("Phiên làm việc hiện tại trên máy này sẽ được xóa.")
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Đăng xuất", (d, w) -> {
              AccountSession.logout(this);
              username.setText("");
              status.setText("Đã đăng xuất.");
              if (roleBadge != null) roleBadge.setVisibility(View.GONE);
              if (resellerBtn != null) resellerBtn.setVisibility(View.GONE);
              syncAuthButtons();
            }).show());
      }
      logoutBtn.setVisibility(View.VISIBLE);
    } else if (logoutBtn != null) {
      logoutBtn.setVisibility(View.GONE);
    }
  }

  private void refreshRoleUi() {
    if (!AccountSession.active()) {
      if (roleBadge != null) roleBadge.setVisibility(View.GONE);
      if (resellerBtn != null) resellerBtn.setVisibility(View.GONE);
      return;
    }
    new Thread(() -> {
      try {
        org.json.JSONObject me = ResellerPanelActivity.fetchMyRole(getApplicationContext());
        String label = me.optString("role_label", "Thành viên");
        RoleNotifications.checkAsync(getApplicationContext(), false);
        runOnUiThread(() -> {
          if (isDestroyed() || isFinishing()) return;
          if (roleBadge == null) {
            roleBadge = new TextView(this);
            layout.addView(roleBadge);
          }
          roleBadge.setText("Thẻ vai trò: " + label);
          roleBadge.setVisibility(View.VISIBLE);
          if (resellerBtn == null) {
            resellerBtn = button("Trung tâm tài khoản", v -> startActivity(new Intent(this, AccountCenterActivity.class)));
          }
          resellerBtn.setVisibility(View.VISIBLE);
        });
      } catch (Exception e) {
        String err = e.getMessage() != null && !e.getMessage().isEmpty() ? e.getMessage() : "Lỗi kết nối máy chủ.";
        runOnUiThread(() -> {
          if (isDestroyed() || isFinishing()) return;
          if (roleBadge == null) {
            roleBadge = new TextView(this);
            layout.addView(roleBadge);
          }
          roleBadge.setText("Không tải được thẻ vai trò: " + err);
          roleBadge.setVisibility(View.VISIBLE);
          if (resellerBtn == null) {
            resellerBtn = button("Trung tâm tài khoản", v -> startActivity(new Intent(this, AccountCenterActivity.class)));
          }
          resellerBtn.setVisibility(View.VISIBLE);
        });
      }
    }, "meridian-role-ui").start();
  }
}
