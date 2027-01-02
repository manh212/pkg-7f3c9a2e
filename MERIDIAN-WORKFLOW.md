# Quy trình làm việc chuẩn — Hệ sinh thái Meridian (`manh212`)

Tài liệu này mô tả đầy đủ kiến trúc, nhánh phát triển, quy trình kiểm thử/phát hành và các quy tắc bắt buộc của dự án Meridian để mọi AI (hoặc cuộc trò chuyện mới) có thể tiếp tục làm việc ngay mà không cần giải thích lại.

---

## 1. Hệ sinh thái 3 kho GitHub (thuộc Dự án "Meridian")

| Kho GitHub | Vai trò | Đường dẫn cục bộ |
| :--- | :--- | :--- |
| `manh212/pkg-7f3c9a2e` | Ứng dụng trình đọc màn hình chính Meridian (TalkBack fork) | `/home/antigravity/manh212/pkg-7f3c9a2e` |
| `manh212/pkg-3b9e6f20` | Kho plugin, tính năng & dữ liệu Store (`.mpk`, trợ lý, radio, launcher...) | `/home/antigravity/manh212/pkg-3b9e6f20` |
| `manh212/probable-funicular` | Máy chủ VPS (`meridian-server`, FastAPI + Nginx) & ứng dụng quản lý `Meridian-Manager` (`meridian-unified`) | `/home/antigravity/manh212/probable-funicular` |

---

## 2. Chiến lược nhánh (`main` và `beta`) & Tự động đồng bộ

- Cả 3 kho đều làm việc trên 2 nhánh:
  - **`main`**: kênh phát hành chính thức, ổn định cho toàn bộ người dùng.
  - **`beta`**: kênh thử nghiệm dành riêng cho tài khoản có thẻ **`developer`** (ứng dụng/kho) hoặc quản trị viên (máy chủ/Manager).
- **Không** dùng nhánh `kich-hoat` để phát triển hay phát hành thường ngày.
- **Tự động đồng bộ `main` → `beta`**: cả 3 kho đều có `.github/workflows/sync-beta.yml` tự đồng bộ mọi thay đổi từ `main` sang `beta`.
- **Số phiên bản (`versionCode`) trên `pkg-7f3c9a2e`:**
  - `version.gradle` khóa `versionCode` của `beta` bằng đúng số commit của `origin/main` (không tự tăng số phiên bản trên `beta`).
  - Khi cùng `versionCode`, ứng dụng so sánh thêm SHA-256 của APK để nhận biết bản beta mới và cài đè trực tiếp.
  - `versionName` chính thức bắt đầu từ `2027.1` (chỉ chủ dự án đổi `meridianVersion`); beta hiển thị `2027.1-dev.0`, `2027.1-dev.1`… Bộ đếm dựa trên lịch sử Git, đặt lại khi đổi phiên bản nền hoặc đồng bộ bản chính thức mới; không đặt lại `versionCode`.

---

## 3. Quy trình CI, Kiểm thử & Ràng buộc phát hành

> **Nguyên tắc bắt buộc:** Nếu bất kỳ bài kiểm thử (`tests`) nào thất bại thì **TUYỆT ĐỐI KHÔNG ĐƯỢC PHÁT HÀNH** lên VPS (áp dụng cho cả `main` và `beta` trên cả 3 kho).

### 3.1. Ứng dụng chính (`pkg-7f3c9a2e` — `.github/workflows/build.yml`)
- **Nhánh `main`**: bật R8 đầy đủ, chạy toàn bộ bài kiểm thử Android, Python và standalone (native, report worker, giao thức), bắt buộc `lint`, kiểm tra tương thích Store và `check_activation_obfuscation.py` → chỉ khi tất cả đạt mới gửi APK trực tiếp từ máy biên dịch lên VPS (role `host`).
- **Nhánh `beta`**:
  - Bật `-Pmeridian.fastBeta=true` (tắt R8 để build nhanh, giữ nguyên khóa ký để cài đè).
  - Cache CMake 3.22.1, `.cxx`, Gradle (`--build-cache --parallel`).
  - Chạy `tests` song song cho các phần bị ảnh hưởng bởi thay đổi.
  - Chỉ gửi `meridian-beta.apk` trực tiếp từ máy biên dịch lên VPS (role `host_beta`) sau khi biên dịch và các bài kiểm tra được chọn đạt; bỏ qua bài kiểm tra Android chỉ khi kế hoạch CI xác nhận không có bài nào cần chạy.
- Nhật ký chính thức giữ hai mốc độc lập: mã commit chính thức đã được VPS xác nhận và mốc beta đã gộp gần nhất nằm trong lịch sử của bản đó. Workflow đồng bộ ghi dấu Git trước khi gộp main ngược vào beta; bản vá trực tiếp trên main không xóa mốc beta. Chỉ gộp beta theo fast-forward hoặc merge giữ nguyên lịch sử commit, không squash/rebase. AI chỉ nhận tiêu đề, mô tả tiếng Anh và tệp nhật ký tiếng Việt mới chưa từng nằm trong bản chính thức; nếu thiếu dấu gộp thì dùng phạm vi Git của bản chính thức đã xác minh.
- Kiểm thử định kỳ trên `main` chạy đầy đủ kiểm thử và Lint, không tạo APK hay truy cập API phát hành VPS.
- Hai kênh vẫn biên dịch và chạy kiểm tra song song, giữ APK trên máy biên dịch và không lưu APK trong GitHub Actions công khai.

### 3.2. Kho plugin/dữ liệu (`pkg-3b9e6f20`)
- 3 workflow `build-plugins.yml`, `build-features.yml`, `build-launcher.yml` chạy trên `[main, beta]`.
- Trên `beta`, `vps_ci.py` gửi role `data_beta`; mọi job `publish-vps` đều khóa sau job build & kiểm thử.
- **Lưu ý tương thích Store:** các plugin (ví dụ `meridian_radio`) phải loại trừ `androidx.core` và `org.jetbrains.kotlin` khỏi đóng gói runtime (`compileOnly`) để không xung đột với ứng dụng chủ.

### 3.3. Máy chủ & Ứng dụng quản lý (`probable-funicular`)
- Vì máy chủ rất quan trọng, **nhánh `beta` chạy đầy đủ 100% bài kiểm tra như nhánh `main`**:
  - `build-meridian-server-release.yml`: chạy toàn bộ `meridian-server/tests` (`unittest`) → đạt mới đóng gói `Meridian-Server-Update-Beta.zip` và gửi lên VPS qua OIDC role `ops_beta` (`meridian-server/tools/publish_ops_beta.py`).
  - `build-meridian-unified.yml`: chạy `meridian-unified/test_maintenance.py` (kèm Nginx TLS thật), toàn bộ `meridian-server/tests`, `:app:lintRelease`, `:app:testReleaseUnitTest`, `:app:assembleRelease` và xác minh chữ ký chủ sở hữu (`67f979176f1ff40a251c01c293a7851c806351f79225752e601b61d7fc63dccf`) → đạt mới đẩy `Meridian-Manager-Beta.apk` lên VPS.

---

## 4. Kiến trúc phân phối VPS & Kênh Beta

- Hệ thống xác minh và phân phối chạy trực tuyến hoàn toàn trên VPS `103.161.173.225` (không còn dùng Firebase/danh sách ngoại tuyến cũ).
- **Ràng buộc Nginx:** Nginx chỉ chuyển tiếp `/api/v1/distribution/update`, `/api/v1/distribution/catalog`, và `/api/v1/distribution/file/*`. Mọi đường dẫn tải mới **phải** đặt dưới `/api/v1/distribution/file/...`:
  - `/api/v1/distribution/file/update-beta.json` & `/api/v1/distribution/file/meridian-beta.apk` — khóa cứng `roles.require_role(request, "developer")`.
  - `/api/v1/distribution/file/catalog-beta.json` & `/api/v1/distribution/file/beta__<fileName>` — khóa cứng `developer`.
- **Kiểm soát quyền `developer` trong ứng dụng chính:**
  - Tùy chọn *Bản dựng phát triển* (`pref_dev_builds_key`) chỉ hiển thị khi tài khoản có thẻ `developer`.
  - Nếu người dùng không có thẻ `developer` mà tùy chọn đang bật, ứng dụng **tự động tắt về kênh chính** (`UpdateChecker.kt`, `Updater.kt`, `VpsDistribution.kt`, `ResellerPanelActivity.java`).
- **Tự động cập nhật máy chủ & `Meridian-Manager` (chỉ ở nhánh `beta`):**
  - Hai gói `ops_beta:manager` và `ops_beta:server` **không bao giờ lộ ra `/api/v1/distribution/*`**; chỉ phục vụ qua đường hầm SSH nội bộ (`/api/v1/admin/beta-updates/status` và `/api/v1/admin/beta-updates/download/{kind}` với `admin_bearer`).
  - Trong `Meridian-Manager`, có **1 nút cập nhật duy nhất** (`Cập nhật (Ứng dụng & Máy chủ)`) kèm chế độ tự kiểm tra khi mở ứng dụng:
    - Nếu có bản máy chủ mới: tự tải ZIP, kiểm tra SHA-256, tự ghép `version = current + 1`, hiện xác nhận vân tay (`ReleaseKey`) 1 lần để ký và gửi thẳng lên VPS.
    - Nếu có bản ứng dụng quản lý mới: tự tải APK, kiểm tra SHA-256 và chữ ký chủ sở hữu, rồi mở cài đè trực tiếp.

---

## 5. Các quy tắc kỹ thuật, giao diện & an toàn cần nhớ

1. **Giao diện & trợ năng (bắt buộc cho cả 3 kho — xem chi tiết `docs/ux-guidelines.md` trong `pkg-7f3c9a2e`):**
   - Giao diện mới hoặc sửa đổi viết bằng **tiếng Việt**; định danh mã nguồn, tài liệu kỹ thuật và commit dùng tiếng Anh (hoặc thống nhất theo từng kho).
   - Mỗi nút chỉ có **tên chức năng ngắn gọn**, không lặp giải thích hay hướng dẫn thừa trong mô tả trợ năng; trạng thái (bật/tắt, đang chọn) thể hiện qua thuộc tính accessibility.
   - Đảm bảo thứ tự đọc (focus order) hợp lý và khôi phục focus đúng chỗ sau khi đóng hộp thoại.
2. **Bảo vệ cơ chế kích hoạt/cấp phép:** Không làm suy yếu kiểm tra kích hoạt hoặc thêm `-keep` cho `ServerAssetVault`/`VpsTlsPinning` (sẽ làm hỏng `check_activation_obfuscation.py`; dùng `MeridianSpatialBridge`).
3. **Hộp thoại từ `TalkBackService` (`pkg-7f3c9a2e`):** Mọi `AlertDialog` mở từ `AccessibilityService` (không phải `Activity`) **phải** dùng `MaterialComponentUtils.alertDialogBuilder(ContextThemeWrapper(context, R.style.TalkbackBaseTheme))` và bọc `runCatching` để không làm sập trình đọc màn hình.
4. **Bẫy SHA-256 cố định trên `probable-funicular`:**
   - `maintenance/scale-gateway-v33.py` kiểm tra hash cố định của `meridian-server/app.py` → **không sửa `app.py`**; đăng ký route quản trị mới trong `meridian-server/modules/mobile_admin.py`.
   - `meridian-unified/app/src/main/assets/gateway-update.py` (`EXPECTED`) kiểm tra hash của `app.py`, `modules/publication.py`, `modules/publish_identity.py`, `modules/store.py`, `modules/store_inventory.py` → hễ sửa một trong các file này thì phải cập nhật lại hash tương ứng trong `gateway-update.py`.
5. **Kiểm tra cục bộ trước khi `git push`:**
   - `pkg-7f3c9a2e`:
     ```bash
     MERIDIAN_ASSISTANT_RUNTIME_SOURCES=/home/antigravity/manh212/pkg-3b9e6f20/feature-modules/meridian_assistant/src/main/java/com/google/android/accessibility/talkback/plugins/runtime \
       ./gradlew :talkback:testPhoneDebugUnitTest --tests "<TenTest>" --console=plain
     python3 -m unittest discover -s scripts/tests -v
     ```
   - `probable-funicular`:
     ```bash
     # Trong venv đã cài meridian-server/requirements.txt và httpx==0.28.1
     (cd meridian-server && python -m unittest discover -s tests -v)
     python -B meridian-unified/test_maintenance.py
     ```

---

## 6. Phong cách làm việc với người dùng (`manh212`)

- Luôn trả lời bằng **tiếng Việt**, ngắn gọn, có cấu trúc rõ ràng, dễ nghe khi dùng trình đọc màn hình.
- Không đẩy thay đổi thử nghiệm trực tiếp lên `main` nếu chưa xác nhận; ưu tiên thử nghiệm trên `beta` trước khi đưa vào `main`.
- Khi gửi liên kết tải bản build từ GitHub Actions, ưu tiên tạo thẻ liên kết rõ ràng.
