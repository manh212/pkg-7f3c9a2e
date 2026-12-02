package com.sandfly.offlinelicenser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

final class StoreManagerPanel {
  static final int PICK_PACKAGE_REQUEST = 601;
  static final int PICK_SOURCE_REQUEST = 602;

  private final MainActivity activity;
  private TextView statusText;
  private LinearLayout listContainer;
  private List<StoreCatalogClient.AppEntry> entries = new ArrayList<>();
  private StoreCatalogClient.AppEntry pendingEntry;

  StoreManagerPanel(MainActivity activity) {
    this.activity = activity;
  }

  void attach(LinearLayout parent) {
    int dp = Math.round(activity.getResources().getDisplayMetrics().density);

    LinearLayout actionRow = new LinearLayout(activity);
    actionRow.setOrientation(LinearLayout.HORIZONTAL);
    actionRow.setPadding(0, 0, 0, 12 * dp);

    Button addButton = styledButton("Thêm ứng dụng", true);
    addButton.setOnClickListener(v -> openCreateDialog());
    LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    addLp.setMarginEnd(8 * dp);
    actionRow.addView(addButton, addLp);

    Button refreshButton = styledButton("Làm mới", false);
    refreshButton.setOnClickListener(v -> loadCatalog());
    LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    actionRow.addView(refreshButton, refLp);

    parent.addView(actionRow);

    statusText = new TextView(activity);
    statusText.setTextSize(14);
    statusText.setTextColor(Color.parseColor("#5F6368"));
    statusText.setPadding(0, 0, 0, 10 * dp);
    parent.addView(statusText);

    listContainer = new LinearLayout(activity);
    listContainer.setOrientation(LinearLayout.VERTICAL);
    parent.addView(listContainer);
  }

  void loadCatalog() {
    setStatus("Đang tải danh sách ứng dụng…");
    SyncCoordinator.READS.execute(() -> {
      try {
        String token = resolveToken(false);
        List<StoreCatalogClient.AppEntry> loaded = StoreCatalogClient.fetchCatalog(token);
        activity.runOnUiThread(() -> {
          entries = loaded;
          renderList();
        });
      } catch (Exception e) {
        showError(e);
      }
    });
  }

  void openTokenDialog() {
    SyncCoordinator.READS.execute(() -> {
      String current = "";
      try {
        current = new IssuerStore(activity).storeToken();
      } catch (Exception ignored) {
      }
      String initial = current;
      activity.runOnUiThread(() -> {
        EditText input = new EditText(activity);
        input.setHint("GitHub token cho kho dữ liệu");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setText(initial);
        new AlertDialog.Builder(activity)
            .setTitle("Token kho ứng dụng")
            .setView(input)
            .setPositiveButton("Lưu", (d, w) -> {
              String value = input.getText().toString().trim();
              SyncCoordinator.WORKER.execute(() -> {
                try {
                  new IssuerStore(activity).storeToken(value);
                  setStatus("Đã lưu token kho ứng dụng.");
                  loadCatalog();
                } catch (Exception e) {
                  showError(e);
                }
              });
            })
            .setNegativeButton("Hủy", null)
            .show();
      });
    });
  }

  boolean onActivityResult(int requestCode, int resultCode, Intent data) {
    if (requestCode != PICK_PACKAGE_REQUEST && requestCode != PICK_SOURCE_REQUEST) return false;
    if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null || pendingEntry == null) {
      pendingEntry = null;
      return true;
    }
    Uri uri = data.getData();
    StoreCatalogClient.AppEntry target = pendingEntry;
    pendingEntry = null;
    if (requestCode == PICK_PACKAGE_REQUEST) {
      handleSelectedPackage(uri, target);
    } else {
      handleSelectedSource(uri, target);
    }
    return true;
  }

  private void renderList() {
    listContainer.removeAllViews();
    if (entries.isEmpty()) {
      setStatus("Chưa có ứng dụng nào trên kho.");
      return;
    }
    setStatus(entries.size() + " ứng dụng trên kho.");
    for (StoreCatalogClient.AppEntry entry : entries) {
      listContainer.addView(buildAppCard(entry));
    }
  }

  private View buildAppCard(StoreCatalogClient.AppEntry entry) {
    int dp = Math.round(activity.getResources().getDisplayMetrics().density);
    LinearLayout card = new LinearLayout(activity);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setPadding(16 * dp, 14 * dp, 16 * dp, 14 * dp);
    card.setClickable(true);
    card.setFocusable(true);
    ViewCompat.setScreenReaderFocusable(card, true);

    GradientDrawable bg = new GradientDrawable();
    bg.setColor(Color.WHITE);
    bg.setCornerRadius(14 * dp);
    bg.setStroke(dp, Color.parseColor("#DCE3EC"));
    card.setBackground(bg);

    LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    cardLp.bottomMargin = 10 * dp;
    card.setLayoutParams(cardLp);

    LinearLayout content = new LinearLayout(activity);
    content.setOrientation(LinearLayout.VERTICAL);
    content.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);

    TextView title = new TextView(activity);
    title.setText(entry.name);
    title.setTextSize(16);
    title.setTypeface(Typeface.DEFAULT_BOLD);
    title.setTextColor(Color.parseColor("#1F2937"));
    content.addView(title);

    String sizeText = entry.bytes > 0 ? Formatter.formatShortFileSize(activity, entry.bytes) : "";
    StringBuilder meta = new StringBuilder();
    if (!entry.author.isEmpty()) meta.append(entry.author).append(" • ");
    meta.append("v").append(entry.versionName);
    if (!sizeText.isEmpty()) meta.append(" • ").append(sizeText);
    TextView metaView = new TextView(activity);
    metaView.setText(meta.toString());
    metaView.setTextSize(13);
    metaView.setTextColor(Color.parseColor("#5F6368"));
    metaView.setPadding(0, 3 * dp, 0, 0);
    content.addView(metaView);

    if (!entry.summary.isEmpty()) {
      TextView summaryView = new TextView(activity);
      summaryView.setText(entry.summary);
      summaryView.setTextSize(14);
      summaryView.setMaxLines(2);
      summaryView.setTextColor(Color.parseColor("#374151"));
      summaryView.setPadding(0, 6 * dp, 0, 0);
      content.addView(summaryView);
    }

    card.addView(content);

    StringBuilder desc = new StringBuilder(entry.name);
    if (!entry.author.isEmpty()) desc.append(", ").append(entry.author);
    desc.append(", v").append(entry.versionName);
    if (!sizeText.isEmpty()) desc.append(", ").append(sizeText);
    if (!entry.summary.isEmpty()) desc.append(". ").append(entry.summary);
    card.setContentDescription(desc.toString());

    card.setOnClickListener(v -> openEditDialog(entry));
    ViewCompat.replaceAccessibilityAction(
        card,
        AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
        "Sửa thông tin",
        null);
    ViewCompat.addAccessibilityAction(card, "Đăng tệp APK hoặc MPK", (v, args) -> {
      pickFileFor(entry, PICK_PACKAGE_REQUEST);
      return true;
    });
    ViewCompat.addAccessibilityAction(card, "Tải mã nguồn ZIP và biên dịch", (v, args) -> {
      pickFileFor(entry, PICK_SOURCE_REQUEST);
      return true;
    });
    ViewCompat.addAccessibilityAction(card, "Xóa ứng dụng", (v, args) -> {
      confirmDelete(entry);
      return true;
    });
    return card;
  }

  private void openCreateDialog() {
    openMetadataDialog(new StoreCatalogClient.AppEntry(""), true);
  }

  private void openEditDialog(StoreCatalogClient.AppEntry entry) {
    openMetadataDialog(entry, false);
  }

  private void openMetadataDialog(StoreCatalogClient.AppEntry entry, boolean isNew) {
    int dp = Math.round(activity.getResources().getDisplayMetrics().density);
    ScrollView scroll = new ScrollView(activity);
    LinearLayout form = new LinearLayout(activity);
    form.setOrientation(LinearLayout.VERTICAL);
    form.setPadding(20 * dp, 12 * dp, 20 * dp, 12 * dp);
    scroll.addView(form);

    EditText idInput = field(form, "Mã gói (ví dụ: vietnamese_keyboard)", entry.id, 1);
    idInput.setEnabled(isNew);
    EditText nameInput = field(form, "Tên ứng dụng", isNew ? "" : entry.name, 1);
    EditText authorInput = field(form, "Tác giả", entry.author, 1);
    EditText versionCodeInput = field(form, "Mã phiên bản (số nguyên)", String.valueOf(entry.versionCode), 1);
    versionCodeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
    EditText versionNameInput = field(form, "Tên phiên bản (ví dụ: 1.0.8)", entry.versionName, 1);
    EditText summaryInput = field(form, "Tóm tắt ngắn (1–2 câu ngoài danh sách)", entry.summary, 2);
    EditText descriptionInput = field(form, "Mô tả chi tiết (hiển thị trong trang chi tiết)", entry.description, 4);
    EditText highlightsInput = field(form, "Tính năng nổi bật", entry.highlights, 3);
    EditText changelogInput = field(form, "Có gì mới", entry.changelog, 2);

    AlertDialog.Builder builder = new AlertDialog.Builder(activity)
        .setTitle(isNew ? "Thêm ứng dụng mới" : entry.name)
        .setView(scroll)
        .setNegativeButton("Hủy", null);

    if (isNew) {
      builder.setPositiveButton("Chọn APK / MPK", (d, w) -> {
        StoreCatalogClient.AppEntry next = collectEntry(
            idInput, nameInput, authorInput, versionCodeInput, versionNameInput,
            summaryInput, descriptionInput, highlightsInput, changelogInput, entry);
        if (next != null) pickFileFor(next, PICK_PACKAGE_REQUEST);
      });
      builder.setNeutralButton("Chọn mã nguồn ZIP", (d, w) -> {
        StoreCatalogClient.AppEntry next = collectEntry(
            idInput, nameInput, authorInput, versionCodeInput, versionNameInput,
            summaryInput, descriptionInput, highlightsInput, changelogInput, entry);
        if (next != null) pickFileFor(next, PICK_SOURCE_REQUEST);
      });
    } else {
      builder.setPositiveButton("Lưu thông tin", (d, w) -> {
        StoreCatalogClient.AppEntry next = collectEntry(
            idInput, nameInput, authorInput, versionCodeInput, versionNameInput,
            summaryInput, descriptionInput, highlightsInput, changelogInput, entry);
        if (next != null) saveMetadata(next);
      });
      builder.setNeutralButton("Cập nhật gói", (d, w) -> {
        StoreCatalogClient.AppEntry next = collectEntry(
            idInput, nameInput, authorInput, versionCodeInput, versionNameInput,
            summaryInput, descriptionInput, highlightsInput, changelogInput, entry);
        if (next != null) openPackageSourceChooser(next);
      });
    }
    builder.show();
  }

  private void openPackageSourceChooser(StoreCatalogClient.AppEntry entry) {
    String[] choices = new String[] {
      "Chọn tệp APK hoặc MPK trên máy",
      "Tải tệp mã nguồn ZIP để tự biên dịch",
      "Xóa ứng dụng này"
    };
    new AlertDialog.Builder(activity)
        .setTitle(entry.name)
        .setItems(choices, (d, which) -> {
          if (which == 0) pickFileFor(entry, PICK_PACKAGE_REQUEST);
          else if (which == 1) pickFileFor(entry, PICK_SOURCE_REQUEST);
          else confirmDelete(entry);
        })
        .setNegativeButton("Hủy", null)
        .show();
  }

  private StoreCatalogClient.AppEntry collectEntry(
      EditText idInput,
      EditText nameInput,
      EditText authorInput,
      EditText versionCodeInput,
      EditText versionNameInput,
      EditText summaryInput,
      EditText descriptionInput,
      EditText highlightsInput,
      EditText changelogInput,
      StoreCatalogClient.AppEntry base) {
    String id = idInput.getText().toString().trim();
    if (!PluginPackager.isValidPluginId(id)) {
      setStatus("Mã gói chỉ gồm chữ thường, số, gạch dưới hoặc gạch ngang, dài 2–64 ký tự.");
      return null;
    }
    int code = base.versionCode;
    try {
      code = Integer.parseInt(versionCodeInput.getText().toString().trim());
    } catch (NumberFormatException ignored) {
    }
    StoreCatalogClient.AppEntry result = new StoreCatalogClient.AppEntry(id);
    result.versionCode = Math.max(1, code);
    String vName = versionNameInput.getText().toString().trim();
    result.versionName = vName.isEmpty() ? "1.0." + result.versionCode : vName;
    result.minHostApi = base.minHostApi;
    result.fileName = base.fileName;
    result.bytes = base.bytes;
    result.sha256 = base.sha256;
    String name = nameInput.getText().toString().trim();
    result.name = name.isEmpty() ? id : name;
    result.author = authorInput.getText().toString().trim();
    result.summary = summaryInput.getText().toString().trim();
    result.description = descriptionInput.getText().toString().trim();
    result.highlights = highlightsInput.getText().toString().trim();
    result.changelog = changelogInput.getText().toString().trim();
    return result;
  }

  private void pickFileFor(StoreCatalogClient.AppEntry entry, int requestCode) {
    pendingEntry = entry;
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.setType("*/*");
    activity.startActivityForResult(intent, requestCode);
  }

  private void saveMetadata(StoreCatalogClient.AppEntry entry) {
    setStatus("Đang lưu thông tin " + entry.name + "…");
    SyncCoordinator.WORKER.execute(() -> {
      try {
        String token = resolveToken(true);
        StoreCatalogClient.saveMetadata(token, entry);
        setStatus("Đã cập nhật thông tin " + entry.name + ".");
        loadCatalog();
      } catch (Exception e) {
        showError(e);
      }
    });
  }

  private void handleSelectedPackage(Uri uri, StoreCatalogClient.AppEntry entry) {
    setStatus("Đang đóng gói và đăng " + entry.name + "…");
    SyncCoordinator.WORKER.execute(() -> {
      File tempIn = null;
      File outDir = new File(activity.getCacheDir(), "store-publish");
      try {
        String token = resolveToken(true);
        String originalName = queryDisplayName(uri);
        tempIn = copyUriToTemp(uri, originalName);
        PluginPackager.PackagedPlugin packaged = PluginPackager.packageFromFile(
            tempIn, originalName, entry.id, entry.versionCode, entry.versionName, entry.minHostApi, outDir);
        StoreCatalogClient.publishPackage(token, packaged, entry);
        packaged.file.delete();
        setStatus("Đã đăng xong " + entry.name + " (v" + packaged.versionName + ").");
        loadCatalog();
      } catch (Exception e) {
        showError(e);
      } finally {
        if (tempIn != null) tempIn.delete();
      }
    });
  }

  private void handleSelectedSource(Uri uri, StoreCatalogClient.AppEntry entry) {
    setStatus("Đang tải mã nguồn " + entry.name + " và kích hoạt biên dịch…");
    SyncCoordinator.WORKER.execute(() -> {
      File tempIn = null;
      try {
        String token = resolveToken(true);
        String originalName = queryDisplayName(uri);
        if (!originalName.toLowerCase().endsWith(".zip")) {
          throw new IllegalArgumentException("Hãy chọn tệp mã nguồn nén định dạng .zip.");
        }
        tempIn = copyUriToTemp(uri, originalName);
        StoreCatalogClient.uploadSourceAndBuild(token, tempIn, entry);
        setStatus("Đã tải mã nguồn và kích hoạt GitHub Actions biên dịch " + entry.name + ".");
      } catch (Exception e) {
        showError(e);
      } finally {
        if (tempIn != null) tempIn.delete();
      }
    });
  }

  private void confirmDelete(StoreCatalogClient.AppEntry entry) {
    new AlertDialog.Builder(activity)
        .setTitle("Xóa " + entry.name)
        .setMessage("Xóa ứng dụng này khỏi Kho ứng dụng và gỡ tệp gói trên kho?")
        .setPositiveButton("Xóa", (d, w) -> {
          setStatus("Đang xóa " + entry.name + "…");
          SyncCoordinator.WORKER.execute(() -> {
            try {
              String token = resolveToken(true);
              StoreCatalogClient.deleteApp(token, entry.id, entry.fileName);
              setStatus("Đã xóa " + entry.name + ".");
              loadCatalog();
            } catch (Exception e) {
              showError(e);
            }
          });
        })
        .setNegativeButton("Hủy", null)
        .show();
  }

  private String resolveToken(boolean required) throws Exception {
    IssuerStore store = new IssuerStore(activity);
    String dedicated = store.storeToken();
    if (!dedicated.isEmpty()) return dedicated;
    if (store.connected()) {
      try {
        String token = GitHubConnection.token(store);
        if (token != null && !token.isEmpty()) return token;
      } catch (Exception ignored) {
      }
    }
    if (required) {
      throw new IllegalStateException("Chưa có quyền ghi kho dữ liệu. Hãy đăng nhập GitHub hoặc nhập Token kho ứng dụng trong tab Hệ thống.");
    }
    return "";
  }

  private String queryDisplayName(Uri uri) {
    try (Cursor cursor = activity.getContentResolver().query(uri, null, null, null, null)) {
      if (cursor != null && cursor.moveToFirst()) {
        int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
        if (idx >= 0) {
          String name = cursor.getString(idx);
          if (name != null && !name.isEmpty()) return name;
        }
      }
    } catch (Exception ignored) {
    }
    return "upload.apk";
  }

  private File copyUriToTemp(Uri uri, String name) throws Exception {
    File dir = new File(activity.getCacheDir(), "store-upload");
    dir.mkdirs();
    File out = new File(dir, System.currentTimeMillis() + "-" + name.replaceAll("[^a-zA-Z0-9._-]", "_"));
    try (InputStream in = activity.getContentResolver().openInputStream(uri);
         FileOutputStream fos = new FileOutputStream(out)) {
      if (in == null) throw new IllegalStateException("Không đọc được tệp đã chọn.");
      byte[] buf = new byte[8192];
      int read;
      while ((read = in.read(buf)) != -1) fos.write(buf, 0, read);
    }
    return out;
  }

  private EditText field(LinearLayout parent, String hint, String value, int minLines) {
    EditText edit = new EditText(activity);
    edit.setHint(hint);
    edit.setText(value);
    if (minLines > 1) {
      edit.setMinLines(minLines);
      edit.setGravity(Gravity.TOP | Gravity.START);
    }
    parent.addView(edit);
    return edit;
  }

  private Button styledButton(String label, boolean primary) {
    int dp = Math.round(activity.getResources().getDisplayMetrics().density);
    Button btn = new Button(activity);
    btn.setText(label);
    btn.setAllCaps(false);
    GradientDrawable bg = new GradientDrawable();
    bg.setCornerRadius(22 * dp);
    if (primary) {
      bg.setColor(Color.parseColor("#1A73E8"));
      btn.setTextColor(Color.WHITE);
    } else {
      bg.setColor(Color.WHITE);
      bg.setStroke(dp, Color.parseColor("#CBD5E1"));
      btn.setTextColor(Color.parseColor("#1F2937"));
    }
    btn.setBackground(bg);
    btn.setPadding(16 * dp, 10 * dp, 16 * dp, 10 * dp);
    return btn;
  }

  private void setStatus(String message) {
    activity.runOnUiThread(() -> {
      if (statusText != null) statusText.setText(message);
    });
  }

  private void showError(Exception e) {
    String msg = e.getMessage() != null && !e.getMessage().isEmpty()
        ? e.getMessage() : "Thao tác với Kho ứng dụng thất bại.";
    setStatus(msg);
  }
}
