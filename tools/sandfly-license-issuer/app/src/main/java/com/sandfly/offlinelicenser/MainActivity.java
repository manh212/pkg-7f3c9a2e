package com.sandfly.offlinelicenser;

import android.app.KeyguardManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.browser.customtabs.CustomTabsClient;
import androidx.browser.customtabs.CustomTabsIntent;
import androidx.core.view.ViewCompat;
import io.meridian.licensing.LicensePolicy;
import io.meridian.licensing.RecoveryProtocol;
import java.security.Signature;
import org.json.JSONObject;

public final class MainActivity extends ComponentActivity {
  private static final int BROWSER_REQUEST = 502;

  private TextView state;
  private Button loginButton;
  private SupportDesk support;
  private StoreManagerPanel storePanel;

  private LinearLayout ownerShell;
  private LinearLayout[] tabPages;
  private Button[] tabButtons;
  private int activeTab = 0;

  private volatile boolean ownerAuthorized;
  private boolean loginCompleting;


  @Override public void onCreate(Bundle bundle) {
    super.onCreate(bundle);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    int dp = Math.round(getResources().getDisplayMetrics().density);

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Color.parseColor("#F5F7FA"));
    setContentView(root);

    LinearLayout header = new LinearLayout(this);
    header.setOrientation(LinearLayout.VERTICAL);
    header.setBackgroundColor(Color.WHITE);
    header.setPadding(20 * dp, 16 * dp, 20 * dp, 12 * dp);
    header.setElevation(2 * dp);
    TextView appTitle = new TextView(this);
    appTitle.setText("Meridian Quản trị");
    appTitle.setTextSize(20);
    appTitle.setTypeface(Typeface.DEFAULT_BOLD);
    appTitle.setTextColor(Color.parseColor("#1F2937"));
    ViewCompat.setAccessibilityHeading(appTitle, true);
    header.addView(appTitle);

    state = new TextView(this);
    state.setTextSize(14);
    state.setTextColor(Color.parseColor("#5F6368"));
    state.setPadding(0, 4 * dp, 0, 0);
    header.addView(state);
    root.addView(header);

    if (!OfficialInstall.verified(this)) {
      state.setText("Công cụ chưa có chữ ký chính thức. Hãy cài APK Meridian Quản trị từ dự án.");
      return;
    }

    LinearLayout preAuthBox = new LinearLayout(this);
    preAuthBox.setOrientation(LinearLayout.VERTICAL);
    preAuthBox.setPadding(20 * dp, 12 * dp, 20 * dp, 0);
    support = new SupportDesk(this);
    support.attach(preAuthBox);
    root.addView(preAuthBox);

    ownerShell = new LinearLayout(this);
    ownerShell.setOrientation(LinearLayout.VERTICAL);
    ownerShell.setVisibility(View.GONE);
    root.addView(ownerShell, new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

    FrameLayout contentFrame = new FrameLayout(this);
    ownerShell.addView(contentFrame, new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

    LinearLayout storePage = createScrollPage(contentFrame, dp);
    LinearLayout licensePage = createScrollPage(contentFrame, dp);
    LinearLayout communityPage = createScrollPage(contentFrame, dp);
    LinearLayout systemPage = createScrollPage(contentFrame, dp);
    tabPages = new LinearLayout[] { storePage, licensePage, communityPage, systemPage };

    storePanel = new StoreManagerPanel(this);
    storePanel.attach(storePage);

    heading(licensePage, "Tài khoản");
    label(licensePage, "Mở Meridian VPS Manager để quản lý tài khoản, thiết bị và thời hạn sử dụng.");

    heading(communityPage, "Cộng đồng và thông báo");
    outlineButton(communityPage, "Quản lý diễn đàn", view -> new ForumAdministration(this).open());
    outlineButton(communityPage, "Nhắn tin riêng", view -> new ForumOwnerChat(this).open());
    outlineButton(communityPage, "Thông báo cho người dùng", view -> new AnnouncementPanel(this).open());

    heading(systemPage, "Kết nối GitHub");
    loginButton = primaryButton(systemPage, "Đăng nhập GitHub", view -> login());
    outlineButton(systemPage, "Tiếp tục từ liên kết đã sao chép", view -> continueFromClipboard());
    outlineButton(systemPage, "Hủy đăng nhập GitHub", view -> SyncCoordinator.WORKER.execute(() -> {
      try { BrowserConnection.cancel(getApplicationContext()); onUi(() -> loginButton.setEnabled(true)); refresh(); }
      catch (Exception e) { error(e); }
    }));
    outlineButton(systemPage, "Token kho ứng dụng", view -> storePanel.openTokenDialog());

    outlineButton(systemPage, "Quản lý dữ liệu VPS", view -> new DataCleanup(this).open());

    LinearLayout bottomBar = new LinearLayout(this);
    bottomBar.setOrientation(LinearLayout.HORIZONTAL);
    bottomBar.setBackgroundColor(Color.WHITE);
    bottomBar.setElevation(6 * dp);
    bottomBar.setPadding(6 * dp, 6 * dp, 6 * dp, 8 * dp);

    String[] tabNames = new String[] { "Kho ứng dụng", "Tài khoản", "Cộng đồng", "Hệ thống" };
    tabButtons = new Button[tabNames.length];
    for (int i = 0; i < tabNames.length; i++) {
      int index = i;
      Button tab = new Button(this);
      tab.setText(tabNames[i]);
      tab.setAllCaps(false);
      tab.setTextSize(12);
      tab.setGravity(Gravity.CENTER);
      tab.setPadding(4 * dp, 10 * dp, 4 * dp, 10 * dp);
      tab.setOnClickListener(v -> selectTab(index));
      bottomBar.addView(tab, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
      tabButtons[i] = tab;
    }
    ownerShell.addView(bottomBar);

    selectTab(0);
    BrowserConnection.observe(this);
  }

  private LinearLayout createScrollPage(FrameLayout parent, int dp) {
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    LinearLayout column = new LinearLayout(this);
    column.setOrientation(LinearLayout.VERTICAL);
    column.setPadding(16 * dp, 16 * dp, 16 * dp, 24 * dp);
    scroll.addView(column);
    parent.addView(scroll, new FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    return column;
  }

  private void selectTab(int index) {
    activeTab = index;
    int dp = Math.round(getResources().getDisplayMetrics().density);
    for (int i = 0; i < tabPages.length; i++) {
      View scrollParent = (View) tabPages[i].getParent();
      boolean selected = i == index;
      scrollParent.setVisibility(selected ? View.VISIBLE : View.GONE);
      Button tab = tabButtons[i];
      tab.setSelected(selected);
      GradientDrawable bg = new GradientDrawable();
      bg.setCornerRadius(16 * dp);
      if (selected) {
        bg.setColor(Color.parseColor("#E8F0FE"));
        tab.setTextColor(Color.parseColor("#1A73E8"));
        tab.setTypeface(Typeface.DEFAULT_BOLD);
      } else {
        bg.setColor(Color.TRANSPARENT);
        tab.setTextColor(Color.parseColor("#5F6368"));
        tab.setTypeface(Typeface.DEFAULT);
      }
      tab.setBackground(bg);
    }
    if (index == 0 && ownerAuthorized && storePanel != null) {
      storePanel.loadCatalog();
    }
  }

  @Override protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    if (intent.getData() != null && OfficialInstall.verified(this)) completeLogin(intent.getData());
  }

  private void login() {
    if (!ownerAuthorized) return;
    loginButton.setEnabled(false);
    state.setText("Đang mở đăng nhập GitHub…");
    SyncCoordinator.WORKER.execute(() -> {
      try {
        Uri start = BrowserConnection.begin(getApplicationContext());
        onUi(() -> launchBrowser(start));
      } catch (Exception e) {
        onUi(() -> {
          loginButton.setEnabled(true);
          state.setText("Chưa mở được phiên đăng nhập. Hãy đóng phiên cũ và thử lại.");
        });
      }
    });
  }

  private void launchBrowser(Uri start) {
    try {
      String provider = CustomTabsClient.getPackageName(this, null);
      if (provider == null) throw new IllegalStateException();
      CustomTabsIntent browser = new CustomTabsIntent.Builder().setShowTitle(true).build();
      browser.intent.setPackage(provider);
      browser.intent.setData(start);
      startActivityForResult(browser.intent, BROWSER_REQUEST);
      BrowserConnection.watch();
    } catch (RuntimeException e) {
      BrowserConnection.stop(getApplicationContext());
      loginButton.setEnabled(true);
      state.setText("Không mở được trình duyệt. Hãy cài hoặc bật trình duyệt rồi thử lại.");
    }
  }

  private void continueFromClipboard() {
    if (!ownerAuthorized) return;
    ClipboardManager clipboard = getSystemService(ClipboardManager.class);
    ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
    CharSequence value = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
    if (value == null || value.length() > 4096) {
      state.setText("Hãy sao chép liên kết thiết lập từ GitHub trước.");
      return;
    }
    String link = value.toString().trim();
    loginButton.setEnabled(false);
    state.setText("Đang xác minh liên kết trở về từ GitHub…");
    SyncCoordinator.WORKER.execute(() -> {
      try {
        Uri installation = BrowserConnection.continueFromLink(getApplicationContext(), link);
        onUi(() -> launchBrowser(installation));
      } catch (Exception e) { onUi(() -> loginButton.setEnabled(true)); error(e); }
    });
  }

  private void completeLogin(Uri uri) {
    if (!ownerAuthorized || loginCompleting) return;
    loginCompleting = true;
    getIntent().setData(null);
    SyncCoordinator.WORKER.execute(() -> {
      try {
        BrowserConnection.finish(getApplicationContext(), uri);
        onUi(() -> finishActivity(BROWSER_REQUEST));

      } catch (Exception e) { error(e); }
      finally { onUi(() -> { loginCompleting = false; loginButton.setEnabled(true); }); }
    });
  }

  void browserReady(Uri uri) {
    onUi(() -> completeLogin(uri));
  }

  private void resumeLogin() {
    SyncCoordinator.WORKER.execute(() -> {
      try { BrowserConnection.resume(getApplicationContext()); }
      catch (Exception ignored) {}
    });
  }

  @Override protected void onResume() {
    super.onResume();
    if (OfficialInstall.verified(this)) {
      BrowserConnection.observe(this);
      if (support != null) support.refreshRole();
      if (ownerAuthorized) {
        resumeLogin();

        if (activeTab == 0 && storePanel != null) storePanel.loadCatalog();
      }
    }
  }

  private void onUi(Runnable action) {
    runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) action.run(); });
  }

  private TextView label(LinearLayout root, String value) {
    int dp = Math.round(getResources().getDisplayMetrics().density);
    TextView text = new TextView(this);
    text.setText(value);
    text.setTextSize(15);
    text.setTextColor(Color.parseColor("#374151"));
    text.setPadding(0, 8 * dp, 0, 8 * dp);
    root.addView(text);
    return text;
  }

  private TextView heading(LinearLayout root, String value) {
    int dp = Math.round(getResources().getDisplayMetrics().density);
    TextView title = new TextView(this);
    title.setText(value);
    title.setTextSize(17);
    title.setTypeface(Typeface.DEFAULT_BOLD);
    title.setTextColor(Color.parseColor("#1F2937"));
    title.setPadding(0, 14 * dp, 0, 8 * dp);
    ViewCompat.setAccessibilityHeading(title, true);
    root.addView(title);
    return title;
  }

  private EditText input(LinearLayout root, String name) {
    int dp = Math.round(getResources().getDisplayMetrics().density);
    EditText input = new EditText(this);
    input.setHint(name);
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(Color.WHITE);
    bg.setCornerRadius(12 * dp);
    bg.setStroke(dp, Color.parseColor("#CBD5E1"));
    input.setBackground(bg);
    input.setPadding(14 * dp, 12 * dp, 14 * dp, 12 * dp);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = 10 * dp;
    root.addView(input, lp);
    return input;
  }

  private Button primaryButton(LinearLayout root, String name, View.OnClickListener listener) {
    return actionButton(root, name, true, listener);
  }

  private Button outlineButton(LinearLayout root, String name, View.OnClickListener listener) {
    return actionButton(root, name, false, listener);
  }

  private Button actionButton(LinearLayout root, String name, boolean primary, View.OnClickListener listener) {
    int dp = Math.round(getResources().getDisplayMetrics().density);
    Button button = new Button(this);
    button.setText(name);
    button.setAllCaps(false);
    button.setOnClickListener(listener);
    GradientDrawable bg = new GradientDrawable();
    bg.setCornerRadius(22 * dp);
    if (primary) {
      bg.setColor(Color.parseColor("#1A73E8"));
      button.setTextColor(Color.WHITE);
    } else {
      bg.setColor(Color.WHITE);
      bg.setStroke(dp, Color.parseColor("#CBD5E1"));
      button.setTextColor(Color.parseColor("#1F2937"));
    }
    button.setBackground(bg);
    button.setPadding(16 * dp, 12 * dp, 16 * dp, 12 * dp);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = 10 * dp;
    root.addView(button, lp);
    return button;
  }

  private void copy(String name, String value) {
    ClipboardManager clipboard = getSystemService(ClipboardManager.class);
    if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText(name, value));
    state.setText("Đã sao chép.");
  }

  private void error(Exception exception) {
    String message = exception instanceof IllegalArgumentException || exception instanceof IllegalStateException
        ? exception.getMessage() : "Không thực hiện được. Hãy kiểm tra khóa bảo mật và thử lại.";
    onUi(() -> state.setText(message));
  }

  private void refresh() {
    if (support != null) support.refreshRole();
  }

  @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    if (support != null && support.result(requestCode, resultCode, data)) return;
    if (!ownerAuthorized) return;
    if (storePanel != null && storePanel.onActivityResult(requestCode, resultCode, data)) return;
    if (requestCode == BROWSER_REQUEST) {
      loginButton.setEnabled(true);
      resumeLogin();
      refresh();
      return;
    }
  }

  void supportOwnerMode(boolean allowed) {
    boolean changed = ownerAuthorized != allowed;
    ownerAuthorized = allowed;
    ownerShell.setVisibility(allowed ? View.VISIBLE : View.GONE);
    if (!allowed) {
      state.setText("");
      
    }
    if (allowed) {
      if (changed) {
        refresh();

        resumeLogin();
        if (activeTab == 0 && storePanel != null) storePanel.loadCatalog();
      }
      if (getIntent().getData() != null) completeLogin(getIntent().getData());
    }
  }

  void message(String value) { onUi(() -> state.setText(value)); }
  void refreshPanel() { refresh(); }

}
