package com.sandfly.offlinelicenser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class StoreManagerPanel {
  static final int PICK_PACKAGE_REQUEST = 601;
  static final int PICK_SOURCE_REQUEST = 602;
  static final int PICK_AUTO_ADD_REQUEST = 603;

  private static final long BUILD_POLL_INTERVAL_MS = 15_000L;

  private final MainActivity activity;
  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private TextView statusText;
  private TextView buildBanner;
  private LinearLayout listContainer;
  private List<StoreCatalogClient.AppEntry> entries = new ArrayList<>();
  private List<StoreCatalogClient.BuildRun> recentBuilds = new ArrayList<>();
  private final Map<Long, String> lastKnownRunState = new HashMap<>();
  private StoreCatalogClient.AppEntry pendingEntry;
  private boolean pollingBuilds;

  private final Runnable buildPollRunnable =
      new Runnable() {
        @Override
        public void run() {
          if (!pollingBuilds) return;
          refreshBuilds(true);
        }
      };

  StoreManagerPanel(MainActivity activity) {
    this.activity = activity;
  }

  void attach(LinearLayout parent) {
    int dp = Math.round(activity.getResources().getDisplayMetrics().density);

    LinearLayout actionRow = new LinearLayout(activity);
    actionRow.setOrientation(LinearLayout.HORIZONTAL);
    actionRow.setPadding(0, 0, 0, 10 * dp);

    Button addButton = styledButton("Thêm ứng dụng", true);
    addButton.setOnClickListener(v -> startAutoAddFlow());
    LinearLayout.LayoutParams addLp =
        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    addLp.setMarginEnd(8 * dp);
    actionRow.addView(addButton, addLp);

    Button monitorButton = styledButton("Theo dõi xây dựng", false);
    monitorButton.setOnClickListener(v -> openBuildMonitorDialog());
    LinearLayout.LayoutParams monLp =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    monLp.bottomMargin = 10 * dp;

    Button refreshButton = styledButton("Làm mới", false);
    refreshButton.setOnClickListener(
        v -> {
          loadCatalog();
          refreshBuilds(false);
        });
    LinearLayout.LayoutParams refLp =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    actionRow.addView(refreshButton, refLp);

    parent.addView(actionRow);
    parent.addView(monitorButton, monLp);

    buildBanner = new TextView(activity);
    buildBanner.setTextSize(14);
    buildBanner.setPadding(14 * dp, 10 * dp, 14 * dp, 10 * dp);
    buildBanner.setVisibility(View.GONE);
    buildBanner.setClickable(true);
    buildBanner.setFocusable(true);
    ViewCompat.setScreenReaderFocusable(buildBanner, true);
    buildBanner.setOnClickListener(v -> openBuildMonitorDialog());
    LinearLayout.LayoutParams bannerLp =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    bannerLp.bottomMargin = 10 * dp;
    parent.addView(buildBanner, bannerLp);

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
    SyncCoordinator.READS.execute(
        () -> {
          try {
            String token = resolveDataToken(false);
            List<StoreCatalogClient.AppEntry> loaded = StoreCatalogClient.fetchCatalog(token);
            activity.runOnUiThread(
                () -> {
                  entries = loaded;
                  renderList();
                });
          } catch (Exception e) {
            showError(e);
          }
        });
    refreshBuilds(false);
  }

  void openTokenDialog() {
    SyncCoordinator.READS.execute(
        () -> {
          String current = "";
          try {
            current = new IssuerStore(activity).storeToken();
          } catch (Exception ignored) {
          }
          String initial = current;
          activity.runOnUiThread(
              () -> {
                EditText input = new EditText(activity);
                input.setHint("GitHub token cho kho dữ liệu");
                input.setInputType(
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                input.setText(initial);
                new AlertDialog.Builder(activity)
                    .setTitle("Token kho ứng dụng")
                    .setView(input)
                    .setPositiveButton(
                        "Lưu",
                        (d, w) -> {
                          String value = input.getText().toString().trim();
                          SyncCoordinator.WORKER.execute(
                              () -> {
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
    if (requestCode != PICK_PACKAGE_REQUEST
        && requestCode != PICK_SOURCE_REQUEST
        && requestCode != PICK_AUTO_ADD_REQUEST) {
      return false;
    }
    if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
      pendingEntry = null;
      return true;
    }
    Uri uri = data.getData();
    StoreCatalogClient.AppEntry target = pendingEntry;
    pendingEntry = null;
    if (requestCode == PICK_AUTO_ADD_REQUEST) {
      inspectAndOpenPrefilledDialog(uri);
    } else if (requestCode == PICK_PACKAGE_REQUEST && target != null) {
      handleSelectedPackage(uri, target);
    } else if (requestCode == PICK_SOURCE_REQUEST && target != null) {
      handleSelectedSource(uri, target);
    }
    return true;
  }

  private void startAutoAddFlow() {
    pendingEntry = null;
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.setType("*/*");
    activity.startActivityForResult(intent, PICK_AUTO_ADD_REQUEST);
  }

  private void inspectAndOpenPrefilledDialog(Uri uri) {
    setStatus("Đang đọc thông tin từ tệp đã chọn…");
    SyncCoordinator.WORKER.execute(
        () -> {
          File tempIn = null;
          try {
            String originalName = queryDisplayName(uri);
            tempIn = copyUriToTemp(uri, originalName);
            PluginPackager.InspectedMetadata inspected =
                PluginPackager.inspectFile(tempIn, originalName);
            if (originalName.toLowerCase(Locale.ROOT).endsWith(".apk")) {
              enrichFromApkPackageManager(tempIn, inspected);
            }
            StoreCatalogClient.AppEntry existing = findEntryById(inspected.id);
            StoreCatalogClient.AppEntry prefilled = new StoreCatalogClient.AppEntry(inspected.id);
            prefilled.type = inspected.type;
            prefilled.name = inspected.name;
            prefilled.author =
                !inspected.author.isEmpty()
                    ? inspected.author
                    : (existing != null ? existing.author : "");
            prefilled.versionCode =
                existing != null
                    ? Math.max(inspected.versionCode, existing.versionCode + 1)
                    : Math.max(1, inspected.versionCode);
            prefilled.versionName =
                !inspected.versionName.isEmpty()
                    ? inspected.versionName
                    : ("1.0." + prefilled.versionCode);
            prefilled.minHostApi = Math.max(1, inspected.minHostApi);
            prefilled.summary =
                !inspected.summary.isEmpty()
                    ? inspected.summary
                    : (existing != null ? existing.summary : "");
            prefilled.description =
                !inspected.description.isEmpty()
                    ? inspected.description
                    : (existing != null ? existing.description : "");
            prefilled.highlights =
                !inspected.highlights.isEmpty()
                    ? inspected.highlights
                    : (existing != null ? existing.highlights : "");
            prefilled.changelog = inspected.changelog;

            File readyFile = tempIn;
            tempIn = null;
            activity.runOnUiThread(
                () -> {
                  setStatus("Đã tự động điền thông tin từ " + originalName + ".");
                  openPrefilledPublishDialog(prefilled, readyFile, originalName, inspected.isSourceZip);
                });
          } catch (Exception e) {
            if (tempIn != null) tempIn.delete();
            showError(e);
          }
        });
  }

  private void enrichFromApkPackageManager(File apkFile, PluginPackager.InspectedMetadata meta) {
    try {
      PackageManager pm = activity.getPackageManager();
      PackageInfo info = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
      if (info == null) return;
      if (info.packageName != null && !info.packageName.isEmpty()) {
        meta.id = PluginPackager.sanitizePluginId(info.packageName);
      }
      long vc = info.getLongVersionCode();
      if (vc > 0 && vc <= Integer.MAX_VALUE) {
        meta.versionCode = (int) vc;
      }
      if (info.versionName != null && !info.versionName.trim().isEmpty()) {
        meta.versionName = info.versionName.trim();
      }
      ApplicationInfo appInfo = info.applicationInfo;
      if (appInfo != null) {
        appInfo.sourceDir = apkFile.getAbsolutePath();
        appInfo.publicSourceDir = apkFile.getAbsolutePath();
        CharSequence label = appInfo.loadLabel(pm);
        if (label != null && label.length() > 0) {
          meta.name = label.toString().trim();
        }
      }
    } catch (Exception ignored) {
    }
  }

  private StoreCatalogClient.AppEntry findEntryById(String id) {
    for (StoreCatalogClient.AppEntry item : entries) {
      if (item.id.equals(id)) return item;
    }
    return null;
  }

  private void openPrefilledPublishDialog(
      StoreCatalogClient.AppEntry entry, File stagedFile, String originalName, boolean isSourceZip) {
    int dp = Math.round(activity.getResources().getDisplayMetrics().density);
    ScrollView scroll = new ScrollView(activity);
    LinearLayout form = new LinearLayout(activity);
    form.setOrientation(LinearLayout.VERTICAL);
    form.setPadding(20 * dp, 12 * dp, 20 * dp, 12 * dp);
    scroll.addView(form);

    TextView fileNote = new TextView(activity);
    fileNote.setText(
        "Tệp đã chọn: "
            + originalName
            + " ("
            + Formatter.formatShortFileSize(activity, stagedFile.length())
            + ")");
    fileNote.setTextSize(13);
    fileNote.setTextColor(Color.parseColor("#1A73E8"));
    fileNote.setPadding(0, 0, 0, 8 * dp);
    form.addView(fileNote);

    EditText idInput = field(form, "Mã gói", entry.id, 1);
    EditText nameInput = field(form, "Tên ứng dụng", entry.name, 1);
    EditText authorInput = field(form, "Tác giả", entry.author, 1);
    EditText versionCodeInput =
        field(form, "Mã phiên bản (số nguyên)", String.valueOf(entry.versionCode), 1);
    versionCodeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
    EditText versionNameInput = field(form, "Tên phiên bản", entry.versionName, 1);
    EditText summaryInput = field(form, "Tóm tắt ngắn", entry.summary, 2);
    EditText descriptionInput = field(form, "Mô tả chi tiết", entry.description, 3);
    EditText highlightsInput = field(form, "Tính năng nổi bật", entry.highlights, 2);
    EditText changelogInput = field(form, "Có gì mới", entry.changelog, 2);

    String actionLabel = isSourceZip ? "Tải lên và tự xây dựng" : "Đăng ứng dụng ngay";
    new AlertDialog.Builder(activity)
        .setTitle("Xác nhận thông tin tự điền")
        .setView(scroll)
        .setPositiveButton(
            actionLabel,
            (d, w) -> {
              StoreCatalogClient.AppEntry next =
                  collectEntry(
                      idInput,
                      nameInput,
                      authorInput,
                      versionCodeInput,
                      versionNameInput,
                      summaryInput,
                      descriptionInput,
                      highlightsInput,
                      changelogInput,
                      entry);
              if (next == null) {
                stagedFile.delete();
                return;
              }
              if (isSourceZip) {
                publishStagedSource(stagedFile, next);
              } else {
                publishStagedPackage(stagedFile, originalName, next);
              }
            })
        .setNeutralButton(
            "Chọn tệp khác",
            (d, w) -> {
              stagedFile.delete();
              startAutoAddFlow();
            })
        .setNegativeButton("Hủy", (d, w) -> stagedFile.delete())
        .setOnCancelListener(d -> stagedFile.delete())
        .show();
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

    LinearLayout.LayoutParams cardLp =
        new LinearLayout.LayoutParams(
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
    ViewCompat.addAccessibilityAction(
        card,
        "Đăng tệp APK hoặc MPK",
        (v, args) -> {
          pickFileFor(entry, PICK_PACKAGE_REQUEST);
          return true;
        });
    ViewCompat.addAccessibilityAction(
        card,
        "Tải mã nguồn ZIP và tự xây dựng",
        (v, args) -> {
          pickFileFor(entry, PICK_SOURCE_REQUEST);
          return true;
        });
    ViewCompat.addAccessibilityAction(
        card,
        "Xóa ứng dụng",
        (v, args) -> {
          confirmDelete(entry);
          return true;
        });
    return card;
  }

  private void openEditDialog(StoreCatalogClient.AppEntry entry) {
    int dp = Math.round(activity.getResources().getDisplayMetrics().density);
    ScrollView scroll = new ScrollView(activity);
    LinearLayout form = new LinearLayout(activity);
    form.setOrientation(LinearLayout.VERTICAL);
    form.setPadding(20 * dp, 12 * dp, 20 * dp, 12 * dp);
    scroll.addView(form);

    EditText idInput = field(form, "Mã gói", entry.id, 1);
    idInput.setEnabled(false);
    EditText nameInput = field(form, "Tên ứng dụng", entry.name, 1);
    EditText authorInput = field(form, "Tác giả", entry.author, 1);
    EditText versionCodeInput =
        field(form, "Mã phiên bản (số nguyên)", String.valueOf(entry.versionCode), 1);
    versionCodeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
    EditText versionNameInput = field(form, "Tên phiên bản", entry.versionName, 1);
    EditText summaryInput = field(form, "Tóm tắt ngắn", entry.summary, 2);
    EditText descriptionInput = field(form, "Mô tả chi tiết", entry.description, 4);
    EditText highlightsInput = field(form, "Tính năng nổi bật", entry.highlights, 3);
    EditText changelogInput = field(form, "Có gì mới", entry.changelog, 2);

    new AlertDialog.Builder(activity)
        .setTitle(entry.name)
        .setView(scroll)
        .setNegativeButton("Hủy", null)
        .setPositiveButton(
            "Lưu thông tin",
            (d, w) -> {
              StoreCatalogClient.AppEntry next =
                  collectEntry(
                      idInput,
                      nameInput,
                      authorInput,
                      versionCodeInput,
                      versionNameInput,
                      summaryInput,
                      descriptionInput,
                      highlightsInput,
                      changelogInput,
                      entry);
              if (next != null) saveMetadata(next);
            })
        .setNeutralButton(
            "Cập nhật gói",
            (d, w) -> {
              StoreCatalogClient.AppEntry next =
                  collectEntry(
                      idInput,
                      nameInput,
                      authorInput,
                      versionCodeInput,
                      versionNameInput,
                      summaryInput,
                      descriptionInput,
                      highlightsInput,
                      changelogInput,
                      entry);
              if (next != null) openPackageSourceChooser(next);
            })
        .show();
  }

  private void openPackageSourceChooser(StoreCatalogClient.AppEntry entry) {
    String[] choices =
        new String[] {
          "Chọn tệp APK hoặc MPK trên máy",
          "Tải tệp mã nguồn ZIP để tự xây dựng",
          "Xóa ứng dụng này"
        };
    new AlertDialog.Builder(activity)
        .setTitle(entry.name)
        .setItems(
            choices,
            (d, which) -> {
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
    result.type = base.type;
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
    SyncCoordinator.WORKER.execute(
        () -> {
          try {
            String token = resolveDataToken(true);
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
    SyncCoordinator.WORKER.execute(
        () -> {
          File tempIn = null;
          try {
            String originalName = queryDisplayName(uri);
            tempIn = copyUriToTemp(uri, originalName);
            PluginPackager.InspectedMetadata inspected =
                PluginPackager.inspectFile(tempIn, originalName);
            if (originalName.toLowerCase(Locale.ROOT).endsWith(".apk")) {
              enrichFromApkPackageManager(tempIn, inspected);
            }
            if (inspected.versionCode > entry.versionCode) {
              entry.versionCode = inspected.versionCode;
              entry.versionName = inspected.versionName;
            }
            publishStagedPackageInternal(tempIn, originalName, entry);
          } catch (Exception e) {
            showError(e);
          } finally {
            if (tempIn != null) tempIn.delete();
          }
        });
  }

  private void publishStagedPackage(
      File stagedFile, String originalName, StoreCatalogClient.AppEntry entry) {
    setStatus("Đang đóng gói và đăng " + entry.name + "…");
    SyncCoordinator.WORKER.execute(
        () -> {
          try {
            publishStagedPackageInternal(stagedFile, originalName, entry);
          } catch (Exception e) {
            showError(e);
          } finally {
            stagedFile.delete();
          }
        });
  }

  private void publishStagedPackageInternal(
      File inputFile, String originalName, StoreCatalogClient.AppEntry entry) throws Exception {
    File outDir = new File(activity.getCacheDir(), "store-publish");
    String token = resolveDataToken(true);
    PluginPackager.PackagedPlugin packaged =
        PluginPackager.packageFromFile(
            inputFile,
            originalName,
            entry.id,
            entry.versionCode,
            entry.versionName,
            entry.minHostApi,
            outDir);
    StoreCatalogClient.publishPackage(token, packaged, entry);
    packaged.file.delete();
    setStatus("Đã đăng xong " + entry.name + " (v" + packaged.versionName + ").");
    loadCatalog();
  }

  private void handleSelectedSource(Uri uri, StoreCatalogClient.AppEntry entry) {
    setStatus("Đang tải mã nguồn " + entry.name + " và kích hoạt xây dựng…");
    SyncCoordinator.WORKER.execute(
        () -> {
          File tempIn = null;
          try {
            String originalName = queryDisplayName(uri);
            if (!originalName.toLowerCase(Locale.ROOT).endsWith(".zip")) {
              throw new IllegalArgumentException("Hãy chọn tệp mã nguồn nén định dạng .zip.");
            }
            tempIn = copyUriToTemp(uri, originalName);
            publishStagedSourceInternal(tempIn, entry);
          } catch (Exception e) {
            showError(e);
          } finally {
            if (tempIn != null) tempIn.delete();
          }
        });
  }

  private void publishStagedSource(File stagedFile, StoreCatalogClient.AppEntry entry) {
    setStatus("Đang tải mã nguồn " + entry.name + " và kích hoạt xây dựng…");
    SyncCoordinator.WORKER.execute(
        () -> {
          try {
            publishStagedSourceInternal(stagedFile, entry);
          } catch (Exception e) {
            showError(e);
          } finally {
            stagedFile.delete();
          }
        });
  }

  private void publishStagedSourceInternal(File zipFile, StoreCatalogClient.AppEntry entry)
      throws Exception {
    String token = resolveDataToken(true);
    StoreCatalogClient.uploadSourceAndBuild(token, zipFile, entry);
    setStatus(
        "Đã tải mã nguồn và bắt đầu tự xây dựng "
            + entry.name
            + ". Đang theo dõi tiến trình…");
    startBuildPolling();
  }

  private void startBuildPolling() {
    activity.runOnUiThread(
        () -> {
          pollingBuilds = true;
          mainHandler.removeCallbacks(buildPollRunnable);
          mainHandler.postDelayed(buildPollRunnable, 4_000L);
        });
  }

  private void refreshBuilds(boolean fromPoll) {
    SyncCoordinator.READS.execute(
        () -> {
          try {
            String dataToken = resolveDataToken(false);
            String mainToken = resolveMainToken();
            List<StoreCatalogClient.BuildRun> runs =
                StoreCatalogClient.fetchRecentBuilds(mainToken, dataToken);
            activity.runOnUiThread(() -> handleBuildsLoaded(runs, fromPoll));
          } catch (Exception ignored) {
            if (fromPoll) {
              activity.runOnUiThread(
                  () -> mainHandler.postDelayed(buildPollRunnable, BUILD_POLL_INTERVAL_MS));
            }
          }
        });
  }

  private void handleBuildsLoaded(List<StoreCatalogClient.BuildRun> runs, boolean fromPoll) {
    recentBuilds = runs;
    boolean anyRunning = false;
    StoreCatalogClient.BuildRun newlyFailed = null;
    boolean newlySucceeded = false;

    for (StoreCatalogClient.BuildRun run : runs) {
      if (run.isRunning()) anyRunning = true;
      String stateKey = run.status + ":" + run.conclusion;
      String previous = lastKnownRunState.put(run.id, stateKey);
      if (previous != null && !previous.equals(stateKey)) {
        if (run.isFailure() && newlyFailed == null) newlyFailed = run;
        if (run.isSuccess()) newlySucceeded = true;
      }
    }

    updateBuildBanner(runs);

    if (newlyFailed != null) {
      StoreCatalogClient.BuildRun failedRun = newlyFailed;
      String msg =
          "Xây dựng thất bại: " + failedRun.workflowName + " (" + failedRun.repoLabel + ")";
      setStatus(msg);
      if (buildBanner != null) buildBanner.announceForAccessibility(msg);
      new AlertDialog.Builder(activity)
          .setTitle("Quy trình xây dựng thất bại")
          .setMessage(
              failedRun.repoLabel
                  + "\n"
                  + failedRun.workflowName
                  + (failedRun.displayTitle.isEmpty() ? "" : "\n" + failedRun.displayTitle))
          .setPositiveButton("Sao chép nhật ký lỗi", (d, w) -> fetchAndCopyRunLog(failedRun, true))
          .setNeutralButton("Xem chi tiết", (d, w) -> openBuildRunDetail(failedRun))
          .setNegativeButton("Đóng", null)
          .show();
    } else if (newlySucceeded && fromPoll) {
      setStatus("Quy trình xây dựng đã hoàn tất thành công.");
      loadCatalog();
    }

    if (anyRunning) {
      pollingBuilds = true;
      mainHandler.removeCallbacks(buildPollRunnable);
      mainHandler.postDelayed(buildPollRunnable, BUILD_POLL_INTERVAL_MS);
    } else {
      pollingBuilds = false;
      mainHandler.removeCallbacks(buildPollRunnable);
    }
  }

  private void updateBuildBanner(List<StoreCatalogClient.BuildRun> runs) {
    if (buildBanner == null) return;
    if (runs.isEmpty()) {
      buildBanner.setVisibility(View.GONE);
      return;
    }
    int runningCount = 0;
    StoreCatalogClient.BuildRun latestFailure = null;
    for (StoreCatalogClient.BuildRun run : runs) {
      if (run.isRunning()) runningCount++;
      if (run.isFailure() && latestFailure == null) latestFailure = run;
    }
    int dp = Math.round(activity.getResources().getDisplayMetrics().density);
    GradientDrawable bg = new GradientDrawable();
    bg.setCornerRadius(12 * dp);

    if (runningCount > 0) {
      bg.setColor(Color.parseColor("#E8F0FE"));
      bg.setStroke(dp, Color.parseColor("#1A73E8"));
      buildBanner.setTextColor(Color.parseColor("#174EA6"));
      buildBanner.setText(
          "Đang có "
              + runningCount
              + " tiến trình xây dựng đang chạy (chạm để theo dõi và xem nhật ký).");
      buildBanner.setBackground(bg);
      buildBanner.setVisibility(View.VISIBLE);
    } else if (latestFailure != null && runs.get(0).id == latestFailure.id) {
      bg.setColor(Color.parseColor("#FCE8E6"));
      bg.setStroke(dp, Color.parseColor("#D93025"));
      buildBanner.setTextColor(Color.parseColor("#A50E0E"));
      buildBanner.setText(
          "Xây dựng gần nhất thất bại: "
              + latestFailure.workflowName
              + " • "
              + latestFailure.repoLabel
              + " (chạm để xem và sao chép lỗi).");
      buildBanner.setBackground(bg);
      buildBanner.setVisibility(View.VISIBLE);
    } else {
      buildBanner.setVisibility(View.GONE);
    }
  }

  private void openBuildMonitorDialog() {
    setStatus("Đang tải trạng thái xây dựng của kho chính và kho dữ liệu…");
    SyncCoordinator.READS.execute(
        () -> {
          try {
            String dataToken = resolveDataToken(false);
            String mainToken = resolveMainToken();
            List<StoreCatalogClient.BuildRun> runs =
                StoreCatalogClient.fetchRecentBuilds(mainToken, dataToken);
            activity.runOnUiThread(
                () -> {
                  recentBuilds = runs;
                  updateBuildBanner(runs);
                  showBuildMonitorList(runs);
                });
          } catch (Exception e) {
            showError(e);
          }
        });
  }

  private void showBuildMonitorList(List<StoreCatalogClient.BuildRun> runs) {
    if (runs.isEmpty()) {
      new AlertDialog.Builder(activity)
          .setTitle("Theo dõi xây dựng")
          .setMessage("Chưa có lượt xây dựng nào trên kho chính và kho dữ liệu.")
          .setPositiveButton("Đóng", null)
          .show();
      return;
    }
    String[] labels = new String[runs.size()];
    for (int i = 0; i < runs.size(); i++) {
      StoreCatalogClient.BuildRun r = runs.get(i);
      labels[i] =
          "["
              + r.statusLabel()
              + "] "
              + r.workflowName
              + "\n"
              + r.repoLabel
              + (r.displayTitle.isEmpty() ? "" : " • " + r.displayTitle);
    }
    new AlertDialog.Builder(activity)
        .setTitle("Theo dõi xây dựng (2 kho)")
        .setItems(labels, (d, which) -> openBuildRunDetail(runs.get(which)))
        .setPositiveButton("Làm mới", (d, w) -> openBuildMonitorDialog())
        .setNegativeButton("Đóng", null)
        .show();
  }

  private void openBuildRunDetail(StoreCatalogClient.BuildRun run) {
    setStatus("Đang tải chi tiết các bước xây dựng…");
    SyncCoordinator.READS.execute(
        () -> {
          try {
            String token = tokenForRun(run);
            List<StoreCatalogClient.BuildJob> jobs = StoreCatalogClient.fetchRunJobs(token, run);
            StringBuilder summary = new StringBuilder();
            summary.append(run.repoLabel).append("\n");
            summary.append("Quy trình: ").append(run.workflowName).append("\n");
            summary.append("Trạng thái: ").append(run.statusLabel()).append("\n");
            if (!run.displayTitle.isEmpty()) {
              summary.append("Nội dung: ").append(run.displayTitle).append("\n");
            }
            if (!jobs.isEmpty()) {
              summary.append("\nCác tác vụ:\n");
              for (StoreCatalogClient.BuildJob job : jobs) {
                summary
                    .append("• ")
                    .append(job.name)
                    .append(" (")
                    .append(job.conclusion.isEmpty() ? job.status : job.conclusion)
                    .append(")\n");
                for (String step : job.failedSteps) {
                  summary.append("   - Lỗi bước: ").append(step).append("\n");
                }
              }
            }
            activity.runOnUiThread(
                () ->
                    new AlertDialog.Builder(activity)
                        .setTitle(run.workflowName)
                        .setMessage(summary.toString().trim())
                        .setPositiveButton(
                            "Sao chép nhật ký", (d, w) -> fetchAndCopyRunLog(run, true))
                        .setNeutralButton(
                            "Xem nhật ký lỗi", (d, w) -> fetchAndCopyRunLog(run, false))
                        .setNegativeButton("Đóng", null)
                        .show());
          } catch (Exception e) {
            showError(e);
          }
        });
  }

  private void fetchAndCopyRunLog(StoreCatalogClient.BuildRun run, boolean copyImmediately) {
    setStatus("Đang tải nhật ký xây dựng…");
    SyncCoordinator.READS.execute(
        () -> {
          try {
            String token = tokenForRun(run);
            List<StoreCatalogClient.BuildJob> jobs = StoreCatalogClient.fetchRunJobs(token, run);
            if (jobs.isEmpty()) {
              throw new IllegalStateException("Chưa có nhật ký tác vụ nào cho lượt xây dựng này.");
            }
            StoreCatalogClient.BuildJob targetJob = jobs.get(0);
            for (StoreCatalogClient.BuildJob job : jobs) {
              if (job.isFailure()) {
                targetJob = job;
                break;
              }
            }
            String logText = StoreCatalogClient.fetchJobLog(token, run, targetJob.id);
            String finalLog =
                "[" + run.repoLabel + " / " + run.workflowName + " / " + targetJob.name + "]\n"
                    + logText;
            activity.runOnUiThread(
                () -> {
                  if (copyImmediately) {
                    copyToClipboard("Nhật ký xây dựng", finalLog);
                    setStatus("Đã sao chép nhật ký xây dựng vào bộ nhớ tạm.");
                  } else {
                    showLogPreviewDialog(run.workflowName, finalLog);
                  }
                });
          } catch (Exception e) {
            showError(e);
          }
        });
  }

  private void showLogPreviewDialog(String title, String logText) {
    int dp = Math.round(activity.getResources().getDisplayMetrics().density);
    String tail =
        logText.length() > 12000 ? logText.substring(logText.length() - 12000) : logText;
    ScrollView scroll = new ScrollView(activity);
    TextView tv = new TextView(activity);
    tv.setText(tail);
    tv.setTextSize(12);
    tv.setTypeface(Typeface.MONOSPACE);
    tv.setTextIsSelectable(true);
    tv.setPadding(16 * dp, 12 * dp, 16 * dp, 12 * dp);
    scroll.addView(tv);
    new AlertDialog.Builder(activity)
        .setTitle("Nhật ký: " + title)
        .setView(scroll)
        .setPositiveButton(
            "Sao chép toàn bộ",
            (d, w) -> {
              copyToClipboard("Nhật ký xây dựng", logText);
              setStatus("Đã sao chép nhật ký xây dựng vào bộ nhớ tạm.");
            })
        .setNegativeButton("Đóng", null)
        .show();
  }

  private void copyToClipboard(String label, String text) {
    ClipboardManager cm = activity.getSystemService(ClipboardManager.class);
    if (cm != null) {
      cm.setPrimaryClip(ClipData.newPlainText(label, text));
    }
  }

  private String tokenForRun(StoreCatalogClient.BuildRun run) throws Exception {
    if (run.repoApiRoot.equals(io.meridian.licensing.DistributionEndpoints.apiDataRepository())) {
      return resolveDataToken(false);
    }
    return resolveMainToken();
  }

  private void confirmDelete(StoreCatalogClient.AppEntry entry) {
    new AlertDialog.Builder(activity)
        .setTitle("Xóa " + entry.name)
        .setMessage("Xóa ứng dụng này khỏi Kho ứng dụng và gỡ tệp gói trên kho?")
        .setPositiveButton(
            "Xóa",
            (d, w) -> {
              setStatus("Đang xóa " + entry.name + "…");
              SyncCoordinator.WORKER.execute(
                  () -> {
                    try {
                      String token = resolveDataToken(true);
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

  private String resolveMainToken() {
    try {
      IssuerStore store = new IssuerStore(activity);
      if (store.connected()) {
        String token = GitHubConnection.token(store);
        if (token != null && !token.isEmpty()) return token;
      }
      String dedicated = store.storeToken();
      if (!dedicated.isEmpty()) return dedicated;
    } catch (Exception ignored) {
    }
    return "";
  }

  private String resolveDataToken(boolean required) throws Exception {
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
      throw new IllegalStateException(
          "Chưa có quyền ghi kho dữ liệu. Hãy đăng nhập GitHub hoặc nhập Token kho ứng dụng trong tab Hệ thống.");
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
    File out =
        new File(
            dir, System.currentTimeMillis() + "-" + name.replaceAll("[^a-zA-Z0-9._-]", "_"));
    try (InputStream in = activity.getContentResolver().openInputStream(uri);
        FileOutputStream fos = new FileOutputStream(out)) {
      if (in == null) throw new IllegalStateException("Không đọc được tệp đã chọn.");
      byte[] buf = new byte[16384];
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
    Button button = new Button(activity);
    button.setText(label);
    button.setAllCaps(false);
    button.setTextSize(14);
    button.setPadding(12 * dp, 10 * dp, 12 * dp, 10 * dp);
    GradientDrawable bg = new GradientDrawable();
    bg.setCornerRadius(12 * dp);
    if (primary) {
      bg.setColor(Color.parseColor("#1A73E8"));
      button.setTextColor(Color.WHITE);
    } else {
      bg.setColor(Color.WHITE);
      bg.setStroke(dp, Color.parseColor("#CBD5E1"));
      button.setTextColor(Color.parseColor("#1F2937"));
    }
    button.setBackground(bg);
    return button;
  }

  private void setStatus(String message) {
    activity.runOnUiThread(
        () -> {
          if (statusText != null) statusText.setText(message);
        });
  }

  private void showError(Exception e) {
    String msg = e.getMessage();
    if (msg == null || msg.trim().isEmpty()) msg = "Đã xảy ra lỗi khi kết nối kho ứng dụng.";
    setStatus(msg);
  }
}
