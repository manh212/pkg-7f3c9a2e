package com.google.android.accessibility.talkback.taskassistant

import android.content.Context
import com.google.android.accessibility.talkback.appstore.PluginManager
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/**
 * Tầng gọi công cụ riêng biệt (Tool Calling Tier) của Trợ lý Meridian.
 *
 * Chạy TRƯỚC tầng điều khiển giao diện ngoại tuyến (OfflineCommandParser / OfflineTaskRunner)
 * để các câu lệnh hướng tới công cụ đã cài (Quản lý tệp, Máy tính Casio, Màn hình chính,
 * Bàn phím Braille/Tiếng Việt, Tài liệu Meridian) được thực thi trực tiếp bằng cơ chế gọi công cụ,
 * không bao giờ bị bộ điều khiển giao diện ngoại tuyến chặn nhầm thành thao tác bấm nút trên màn hình.
 */
object AssistantToolRouter {

  sealed interface Route {
    /** Gọi trực tiếp công cụ đã cài với tham số JSON tương ứng. */
    data class DirectCall(val toolId: String, val arguments: JSONObject) : Route

    /**
     * Lệnh phức tạp / chuỗi nhiều bước thuộc phạm vi công cụ: bỏ qua bộ điều khiển giao diện
     * ngoại tuyến và chuyển thẳng sang Tầng AI gọi công cụ.
     */
    data object AiToolOnly : Route

    /** Không thuộc tầng gọi công cụ — để tầng ngoại tuyến hoặc AI xử lý bình thường. */
    data object None : Route
  }

  private val leadingPoliteness = Regex(
    "^(?:hay|vui\\s+long|ban|(?:meridian|tro\\s+ly)(?:\\s+oi)?|giup\\s+(?:toi|minh)|gium\\s+(?:toi|minh)|cho\\s+(?:toi|minh))\\s+"
  )
  private val trailingPoliteness = Regex(
    "\\s+(?:giup\\s+(?:toi|minh)|gium\\s+(?:toi|minh)|cho\\s+(?:toi|minh)|giup|gium|di|nhe|nha|voi|nao)$"
  )

  private val multiStepConnector = Regex("\\s+(?:roi|sau\\s+do|tiep\\s+theo|xong\\s+roi)\\s+")

  fun route(context: Context?, goal: String): Route {
    val raw = goal.trim()
    if (raw.isEmpty() || raw.length > 500) return Route.None
    val clean = stripPoliteness(fold(raw))
    if (clean.isEmpty()) return Route.None

    val hasFileManager = context == null || PluginManager.isInstalled(context, "meridian_file_manager")
    val hasCasio = context != null && PluginManager.isInstalled(context, "casio_calculator")
    val hasLauncher = context == null || PluginManager.isInstalled(context, "meridian_launcher")
    val hasBraille = context == null || PluginManager.isInstalled(context, "braille_keyboard")
    val hasVietIme = context == null || PluginManager.isInstalled(context, "vietnamese_keyboard")

    // 1. Công cụ Quản lý tệp (meridian_file_manager)
    if (hasFileManager) {
      routeFileManager(raw, clean)?.let { return it }
    }

    // 2. Công cụ Máy tính (casio_calculator / math/basic)
    routeCalculator(raw, clean, hasCasio)?.let { return it }

    // 3. Công cụ Màn hình chính (meridian_launcher)
    if (hasLauncher) {
      routeLauncher(clean)?.let { return it }
    }

    // 4. Công cụ Bàn phím (braille_keyboard, vietnamese_keyboard)
    routeKeyboards(clean, hasBraille, hasVietIme)?.let { return it }

    // 5. Công cụ Tài liệu Meridian (documents/*)
    routeDocuments(clean)?.let { return it }

    return Route.None
  }

  /** Kiểm tra nhanh xem câu nói có thuộc nhóm lệnh công cụ cần tránh OfflineCommandParser không. */
  fun isToolCommand(context: Context?, goal: String): Boolean = route(context, goal) != Route.None

  // =========================================================================
  //  1. QUẢN LÝ TỆP (meridian_file_manager)
  // =========================================================================

  private fun routeFileManager(raw: String, clean: String): Route? {
    // 1a. Lệnh chuỗi phức tạp liên quan đến tệp/ảnh/PDF/Excel/ZIP -> chuyển thẳng AI gọi công cụ
    if (multiStepConnector.containsMatchIn(clean) && isFileDomainKeyword(clean)) {
      // Ngoại lệ: đường dẫn nhiều tầng tự nhiên như "vào bộ nhớ trong rồi vào thư mục video"
      if (!Regex("^(?:mo|vao)\\s+(?:bo\\s+nho\\s+trong|the\\s+nho|thu\\s+muc)\\b.*(?:roi|sau\\s+do)\\s+(?:vao|mo)\\s+(?:thu\\s+muc\\s+)?.+$").matches(clean)) {
        return Route.AiToolOnly
      }
    }

    // 1b. Mở các tệp tin gần đây / tệp gần đây / tệp mới tải về
    if (Regex("^(?:mo|xem|hien|vao)\\s+(?:cac\\s+|nhung\\s+|danh\\s+sach\\s+)?(?:tep\\s+tin|tep|file|tai\\s+lieu)\\s+(?:gan\\s+day|moi\\s+nhat|moi\\s+tai(?:\\s+ve)?|vua\\s+tai(?:\\s+ve)?)$").matches(clean)) {
      return Route.DirectCall(
        "tool:meridian_file_manager/open",
        JSONObject().put("action", "recent")
      )
    }
    if (Regex("^(?:liet\\s+ke|doc|cho\\s+biet)\\s+(?:cac\\s+|nhung\\s+)?(?:tep\\s+tin|tep|file)\\s+(?:gan\\s+day|moi\\s+tai(?:\\s+ve)?|moi\\s+nhat)$").matches(clean)) {
      return Route.DirectCall(
        "tool:meridian_file_manager/recent",
        JSONObject().put("days", 7).put("limit", 15)
      )
    }

    // 1c. Kiểm tra dung lượng bộ nhớ
    if (Regex("^(?:kiem\\s+tra|xem|doc|cho\\s+biet)?\\s*(?:dung\\s+luong(?:\\s+bo\\s+nho)?|bo\\s+nho)(?:\\s+(?:trong|the\\s+nho|may|dien\\s+thoai|con\\s+trong|con\\s+bao\\s+nhieu))?(?:\\s+(?:con\\s+trong|con\\s+bao\\s+nhieu|bao\\s+nhieu))?$").matches(clean)) {
      return Route.DirectCall("tool:meridian_file_manager/storage", JSONObject())
    }

    // 1d. Bật / tắt chép tệp qua Wi-Fi
    val wifiMatch = Regex("^(bat|mo|tat|dung)\\s+(?:che\\s+do\\s+)?(?:chep|chia\\s+se|truyen)\\s+(?:tep\\s+|file\\s+)?qua\\s+wi\\s*fi$").matchEntire(clean)
    if (wifiMatch != null) {
      val enable = wifiMatch.groupValues[1] in setOf("bat", "mo")
      return Route.DirectCall(
        "tool:meridian_file_manager/wifi_share",
        JSONObject().put("operation", if (enable) "start" else "stop")
      )
    }

    // 1e. Mở thư mục cụ thể hoặc đường dẫn tự nhiên ("mở thư mục tải xuống", "vào bộ nhớ trong rồi vào thư mục video", "mở tải xuống")
    val openDirMatch = Regex(
      "^(?:mo|vao)\\s+(?:thu\\s+muc\\s+)?((?:bo\\s+nho\\s+trong|the\\s+nho|usb|tai\\s+xuong|download|downloads|tai\\s+lieu|documents|hinh\\s+anh|anh|pictures|anh\\s+chup\\s+man\\s+hinh|screenshots|camera|may\\s+anh|video|movies|nhac|am\\s+nhac|music|ghi\\s+am|recordings|zalo|messenger|quan\\s+ly\\s+tep)(?:\\s+.*)?)$"
    ).matchEntire(clean)
    if (openDirMatch != null) {
      val targetRaw = extractSuffixFromRaw(raw, clean, openDirMatch.groups[1]!!.range)
      val foldedTarget = fold(targetRaw).trim()
      if (foldedTarget == "quan ly tep") {
        return Route.DirectCall("tool:meridian_file_manager/open", JSONObject())
      }
      return Route.DirectCall(
        "tool:meridian_file_manager/open",
        JSONObject().put("path", targetRaw.trim())
      )
    }

    val openNamedFolder = Regex("^(?:mo|vao)\\s+thu\\s+muc\\s+(.+)$").matchEntire(clean)
    if (openNamedFolder != null) {
      val targetRaw = extractSuffixFromRaw(raw, clean, openNamedFolder.groups[1]!!.range)
      return Route.DirectCall(
        "tool:meridian_file_manager/open",
        JSONObject().put("path", targetRaw.trim())
      )
    }

    // 1f. Liệt kê nội dung thư mục
    val listMatch = Regex("^(?:liet\\s+ke|xem\\s+ben\\s+trong|trong)\\s+(?:thu\\s+muc\\s+)?(.+?)(?:\\s+co\\s+gi|\\s+co\\s+nhung\\s+gi)?$").matchEntire(clean)
    if (listMatch != null && isFileDomainKeyword(clean)) {
      val targetRaw = extractSuffixFromRaw(raw, clean, listMatch.groups[1]!!.range).trim()
      if (targetRaw.isNotEmpty()) {
        return Route.DirectCall(
          "tool:meridian_file_manager/list",
          JSONObject().put("path", targetRaw).put("limit", 25)
        )
      }
    }

    // 1g. Tìm tệp / tìm file
    val searchFileMatch = Regex("^tim(?:\\s+kiem)?\\s+(?:tep\\s+tin|tep|file|thu\\s+muc)\\s+(.+)$").matchEntire(clean)
    if (searchFileMatch != null) {
      val qRaw = extractSuffixFromRaw(raw, clean, searchFileMatch.groups[1]!!.range).trim()
      if (qRaw.isNotEmpty()) {
        return Route.DirectCall(
          "tool:meridian_file_manager/search",
          JSONObject().put("query", qRaw).put("limit", 20)
        )
      }
    }

    // 1h. Tìm tệp lớn / tệp trùng / thùng rác
    if (Regex("^(?:tim|liet\\s+ke|xem)\\s+(?:cac\\s+)?(?:tep|file)\\s+(?:lon|nang)(?:\\s+nhat)?$").matches(clean)) {
      return Route.DirectCall("tool:meridian_file_manager/find_large_files", JSONObject().put("limit", 15))
    }
    if (Regex("^(?:tim|kiem\\s+tra)\\s+(?:cac\\s+)?(?:tep|file)\\s+trung(?:\\s+lap)?$").matches(clean)) {
      return Route.DirectCall("tool:meridian_file_manager/find_duplicates", JSONObject())
    }
    if (Regex("^(?:xem|mo|liet\\s+ke)\\s+thung\\s+rac(?:\\s+quan\\s+ly\\s+tep)?$").matches(clean)) {
      return Route.DirectCall("tool:meridian_file_manager/trash_manage", JSONObject().put("action", "list"))
    }

    // 1i. Các lệnh chuyên sâu về tệp (PDF/EPUB/Excel/CSV/OCR/QR/Mô tả ảnh/Hỏi đáp thư mục/Giải nén) -> đẩy thẳng Tầng AI gọi công cụ
    if (Regex("\\b(?:pdf|epub|excel|xlsx|csv|ocr|quet\\s+ma\\s+qr|mo\\s+ta\\s+anh|giai\\s+nen|nen\\s+thanh\\s+zip|hoi\\s+dap\\s+(?:tren\\s+)?thu\\s+muc|tom\\s+tat\\s+(?:tep|file|tai\\s+lieu)|dich\\s+(?:tep|file|tai\\s+lieu))\\b").containsMatchIn(clean)) {
      return Route.AiToolOnly
    }

    return null
  }

  private fun isFileDomainKeyword(clean: String): Boolean = Regex(
    "\\b(?:tep\\s+tin|tep|file|thu\\s+muc|tai\\s+xuong|download|bo\\s+nho\\s+trong|the\\s+nho|dung\\s+luong|thung\\s+rac|zip|rar|7z|pdf|epub|xlsx|csv|ocr|ghi\\s+am|tai\\s+lieu|anh\\s+chup\\s+man\\s+hinh)\\b"
  ).containsMatchIn(clean)

  // =========================================================================
  //  2. MÁY TÍNH (casio_calculator / math/basic)
  // =========================================================================

  private fun routeCalculator(raw: String, clean: String, hasCasio: Boolean): Route? {
    // Giải phương trình (cần Casio)
    val solveMatch = Regex("^(?:giai\\s+phuong\\s+trinh)\\s+(.+)$").matchEntire(clean)
    if (solveMatch != null && hasCasio) {
      val expr = extractSuffixFromRaw(raw, clean, solveMatch.groups[1]!!.range).trim()
      if (expr.isNotEmpty()) {
        return Route.DirectCall("tool:casio_calculator/solve", JSONObject().put("expression", expr))
      }
    }

    // Tính biểu thức số học / khoa học có chữ số và toán tử
    val calcMatch = Regex("^(?:may\\s+tinh\\s+)?(?:tinh|ket\\s+qua(?:\\s+cua)?|bang\\s+bao\\s+nhieu)\\s+(.+)$").matchEntire(clean)
    if (calcMatch != null) {
      val exprRaw = extractSuffixFromRaw(raw, clean, calcMatch.groups[1]!!.range).trim()
      val expr = normalizeMathExpression(exprRaw)
      if (expr != null) {
        val isScientific = Regex("\\b(?:sin|cos|tan|log|ln|sqrt|cbrt|pi|abs|fact|ncr|npr)\\b|[\\^!]").containsMatchIn(expr)
        if (hasCasio && isScientific) {
          return Route.DirectCall("tool:casio_calculator/calculate", JSONObject().put("expression", expr))
        }
        return Route.DirectCall(
          if (hasCasio) "tool:casio_calculator/calculate" else "tool:math/basic",
          JSONObject().put("expression", expr)
        )
      }
    }

    return null
  }

  private fun normalizeMathExpression(raw: String): String? {
    var s = fold(raw)
      .replace("cong", "+")
      .replace("tru", "-")
      .replace("nhan", "*")
      .replace("chia", "/")
      .replace("mu", "^")
      .replace("can bac hai cua", "sqrt(")
      .replace("can bac hai", "sqrt(")
      .replace("x", "*")
      .replace("×", "*")
      .replace("÷", "/")
      .replace(",", ".")
      .replace(Regex("\\s+"), "")
    if (s.contains("sqrt(") && !s.contains(")")) s += ")"
    val hasDigit = s.any { it.isDigit() }
    val hasOp = s.any { it in "+-*/^!%" } || s.contains("sqrt(") || s.contains("sin") || s.contains("cos") || s.contains("tan") || s.contains("log")
    val validChars = s.all { it.isDigit() || it in "+-*/^!%.()abcdefghijklmnopqrstuvwxyz" }
    return if (hasDigit && hasOp && validChars) s else null
  }

  // =========================================================================
  //  3. MÀN HÌNH CHÍNH (meridian_launcher)
  // =========================================================================

  private fun routeLauncher(clean: String): Route? {
    if (Regex("^(?:mo|vao)\\s+cai\\s+dat\\s+(?:man\\s+hinh\\s+chinh|launcher)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_launcher/open_settings", JSONObject().put("section", "settings"))
    }
    if (Regex("^(?:sao\\s+luu|mo\\s+sao\\s+luu)\\s+(?:man\\s+hinh\\s+chinh|launcher)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_launcher/open_settings", JSONObject().put("section", "backup"))
    }
    if (Regex("^(?:mo|quan\\s+ly)\\s+(?:tien\\s+ich|widget)\\s+(?:man\\s+hinh\\s+chinh|launcher)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_launcher/open_settings", JSONObject().put("section", "widgets"))
    }
    if (Regex("^(?:them|tao)\\s+trang\\s+(?:moi\\s+)?(?:tren\\s+|o\\s+)?(?:man\\s+hinh\\s+chinh|launcher)$").matches(clean)) {
      return Route.DirectCall(
        "tool:meridian_launcher/page",
        JSONObject().put("area", "home").put("operation", "add")
      )
    }
    if (Regex("^(?:doc|xem)\\s+bo\\s+cuc\\s+(?:man\\s+hinh\\s+chinh|launcher)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_launcher/state", JSONObject())
    }
    return null
  }

  // =========================================================================
  //  4. BÀN PHÍM (braille_keyboard, vietnamese_keyboard)
  // =========================================================================

  private fun routeKeyboards(clean: String, hasBraille: Boolean, hasVietIme: Boolean): Route? {
    if (hasVietIme) {
      if (Regex("^(?:mo|vao)\\s+cai\\s+dat\\s+ban\\s+phim(?:\\s+tieng\\s+viet)?$").matches(clean)) {
        return Route.DirectCall("tool:vietnamese_keyboard/open_settings", JSONObject().put("section", "main"))
      }
      if (Regex("^(?:xem|doc|liet\\s+ke)\\s+(?:danh\\s+sach\\s+)?go\\s+tat(?:\\s+ban\\s+phim)?$").matches(clean)) {
        return Route.DirectCall("tool:vietnamese_keyboard/shortcuts", JSONObject().put("operation", "list"))
      }
    }
    if (hasBraille) {
      if (Regex("^(?:xem|doc|liet\\s+ke)\\s+(?:cac\\s+)?bang\\s+braille$").matches(clean)) {
        return Route.DirectCall("tool:braille_keyboard/tables", JSONObject())
      }
      if (Regex("^(?:chuyen|doi)\\s+bang\\s+braille$").matches(clean)) {
        return Route.DirectCall("tool:braille_keyboard/table", JSONObject().put("operation", "cycle"))
      }
      if (Regex("^hieu\\s+chuan\\s+ban\\s+phim\\s+braille$").matches(clean)) {
        return Route.DirectCall("tool:braille_keyboard/table", JSONObject().put("operation", "calibrate"))
      }
    }
    return null
  }

  // =========================================================================
  //  5. TÀI LIỆU MERIDIAN (documents/*)
  // =========================================================================

  private fun routeDocuments(clean: String): Route? {
    if (Regex("^(?:xem|doc|liet\\s+ke)\\s+(?:danh\\s+sach\\s+)?(?:cac\\s+)?tai\\s+lieu(?:\\s+meridian|\\s+da\\s+luu|\\s+trong\\s+trinh\\s+soan\\s+thao)$").matches(clean)) {
      return Route.DirectCall("tool:documents/list", JSONObject())
    }
    return null
  }

  // =========================================================================
  //  TIỆN ÍCH CHUẨN HÓA TIẾNG VIỆT
  // =========================================================================

  private fun stripPoliteness(folded: String): String {
    var s = folded.trim().trimEnd('.', '!', '?').trim()
    while (true) {
      val next = leadingPoliteness.replaceFirst(s, "").trim()
      if (next == s) break
      s = next
    }
    while (true) {
      val next = trailingPoliteness.replaceFirst(s, "").trim()
      if (next == s) break
      s = next
    }
    return s.replace(Regex("\\s+"), " ").trim()
  }

  private fun extractSuffixFromRaw(raw: String, cleanFolded: String, groupRange: IntRange): String {
    // Giữ lại dấu tiếng Việt nếu khớp độ dài, hoặc lấy trực tiếp phần trích từ cleanFolded
    val cleanSub = cleanFolded.substring(groupRange.first, groupRange.last + 1)
    val rawClean = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC).trimEnd('.', '!', '?').trim()
    val rawFolded = fold(rawClean)
    val pos = rawFolded.indexOf(cleanSub)
    return if (pos >= 0 && pos + cleanSub.length <= rawClean.length) {
      rawClean.substring(pos, pos + cleanSub.length)
    } else {
      cleanSub
    }
  }

  internal fun fold(text: String): String {
    val stripped = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
    return stripped.replace('đ', 'd').replace('Đ', 'd').lowercase(Locale.ROOT)
  }
}
