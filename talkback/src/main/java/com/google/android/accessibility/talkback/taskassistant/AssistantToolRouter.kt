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

    val hasRadio = context == null || (PluginManager.isInstalled(context, "meridian_radio") &&
      PluginManager.installedVersion(context, "meridian_radio") >= 232)
    val hasSms = context == null || PluginManager.isInstalled(context, "meridian_sms")
    val hasFileManager = context == null || PluginManager.isInstalled(context, "meridian_file_manager")
    val hasCasio = context != null && PluginManager.isInstalled(context, "casio_calculator")
    val hasLauncher = context == null || PluginManager.isInstalled(context, "meridian_launcher")
    val hasBraille = context == null || PluginManager.isInstalled(context, "braille_keyboard")
    val hasVietIme = context == null || PluginManager.isInstalled(context, "vietnamese_keyboard")

    if (hasRadio) {
      routeRadio(raw, clean)?.let { return it }
    }

    if (hasSms) {
      routeSms(raw, clean)?.let { return it }
    }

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
  // =========================================================================

  private val knownBroadcastChannelStart = Regex(
    "^(?:(?:vtvcab|vtv|vov|voh|htv|thvl|vtc)(?:\\s*\\d{1,2})?|on\\s+sport|on\\s+football|k\\s*\\+|k\\s+cong|" +
      "ve\\s+te\\s+ve|ve\\s+o\\s+ve|ve\\s+o\\s+hat|hat\\s+te\\s+ve|ve\\s+te\\s+xe|" +
      "giao\\s+thong|(?:dai\\s+)?tieng\\s+noi\\s+viet\\s+nam|truyen\\s+hinh\\s+vinh\\s+long|bong\\s+da\\s+tv|the\\s+thao\\s+tv)(?![a-z0-9])"
  )

  private fun routeRadio(raw: String, clean: String): Route? {
    if (multiStepConnector.containsMatchIn(clean) &&
      Regex("\\b(?:radio|tivi|tv|truyen\\s+hinh|vtv\\d*|vov\\d*|htv\\d*|thvl\\d*)\\b").containsMatchIn(clean) &&
      Regex("^(?:mo|bat|phat|nghe|xem|tam\\s+dung|tat|dung|hen|chuyen)\\s+").containsMatchIn(clean) &&
      !isFileDomainKeyword(clean.replace("ghi am", ""))) {
      return Route.AiToolOnly
    }
    if (Regex("\\b(?:bao\\s+thuc\\s+(?:bang\\s+)?(?:radio|dai|tivi)|nhac\\s+lich\\s+chuong\\s+trinh|hen\\s+gio\\s+ghi\\s+am)\\b").containsMatchIn(clean)) {
      return Route.AiToolOnly
    }

    if (Regex("^(?:mo|vao|bat)\\s+(?:ung\\s+dung\\s+|tab\\s+)?(?:radio|dai\\s+phat\\s+thanh|radio\\s+meridian)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_radio/radio_open", JSONObject().put("tab", "radio"))
    }
    if (Regex("^(?:mo|vao|bat)\\s+(?:ung\\s+dung\\s+|tab\\s+)?(?:tivi|tv|truyen\\s+hinh|tivi\\s+meridian)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_radio/radio_open", JSONObject().put("tab", "tv"))
    }
    if (Regex("^(?:mo|vao)\\s+(?:radio\\s+va\\s+(?:tivi|truyen\\s+hinh)|(?:tivi|truyen\\s+hinh)\\s+va\\s+radio)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_radio/radio_open", JSONObject())
    }

    if (Regex("^(?:tam\\s+dung|tiep\\s+tuc(?:\\s+phat)?|phat\\s+tiep)\\s+(?:radio|tivi|tv|truyen\\s+hinh|dai|kenh)$").matches(clean)) {
      val action = if (clean.startsWith("tam dung")) "pause" else "resume"
      return Route.DirectCall("tool:meridian_radio/radio_toggle_pause", JSONObject().put("action", action))
    }
    if (Regex("^(?:tat|dung(?:\\s+phat)?|ngung(?:\\s+phat)?)\\s+(?:radio|tivi|tv|truyen\\s+hinh|dai|kenh(?:\\s+dang\\s+phat)?)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_radio/radio_stop", JSONObject())
    }
    if (Regex("^(?:chuyen\\s+sang\\s+|sang\\s+|doi\\s+sang\\s+)?(?:kenh|dai)(?:\\s+(?:tivi|tv|truyen\\s+hinh|radio|yeu\\s+thich))?\\s+(?:tiep\\s+theo|tiep|ke\\s+tiep|sau)$").matches(clean)) {
      val type = when {
        Regex("\\b(?:tivi|tv|truyen\\s+hinh)\\b").containsMatchIn(clean) -> "tv"
        Regex("\\bradio\\b").containsMatchIn(clean) -> "radio"
        else -> ""
      }
      return Route.DirectCall("tool:meridian_radio/radio_next_channel", if (type.isNotEmpty()) JSONObject().put("type", type) else JSONObject())
    }
    if (Regex("^(?:quay\\s+lai\\s+|ve\\s+|chuyen\\s+ve\\s+)?(?:kenh|dai)(?:\\s+(?:tivi|tv|truyen\\s+hinh|radio|yeu\\s+thich))?\\s+(?:truoc(?:\\s+do)?|vua\\s+roi)$").matches(clean)) {
      val type = when {
        Regex("\\b(?:tivi|tv|truyen\\s+hinh)\\b").containsMatchIn(clean) -> "tv"
        Regex("\\bradio\\b").containsMatchIn(clean) -> "radio"
        else -> ""
      }
      return Route.DirectCall("tool:meridian_radio/radio_previous_channel", if (type.isNotEmpty()) JSONObject().put("type", type) else JSONObject())
    }
    if (Regex("^(?:doi|chuyen)\\s+(?:nguon\\s+phat|nguon\\s+khac|server|may\\s+chu(?:\\s+phat)?|luong\\s+phat)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_radio/radio_switch_source", JSONObject())
    }
    if (Regex("^(?:dang\\s+(?:phat|nghe|xem)\\s+(?:kenh|dai)\\s+gi|kenh\\s+nao\\s+dang\\s+phat|doc\\s+kenh\\s+dang\\s+phat|trang\\s+thai\\s+(?:radio|tivi))$").matches(clean)) {
      return Route.DirectCall("tool:meridian_radio/radio_now_playing", JSONObject())
    }
    if (Regex("^(?:(?:them|luu)\\s+(?:kenh\\s+nay\\s+)?vao\\s+yeu\\s+thich|yeu\\s+thich\\s+kenh\\s+nay|bo\\s+(?:kenh\\s+nay\\s+)?(?:khoi\\s+)?yeu\\s+thich)$").matches(clean)) {
      val action = if (clean.startsWith("bo ")) "remove" else "add"
      return Route.DirectCall("tool:meridian_radio/radio_toggle_favorite", JSONObject().put("action", action))
    }
    if (Regex("^(?:(?:bat\\s+dau|bat|tat|dung)\\s+)?ghi\\s+am\\s+(?:kenh\\s+nay|radio|tivi|tv|dai)$").matches(clean)) {
      val action = when {
        clean.startsWith("bat ") -> "start"
        clean.startsWith("tat ") || clean.startsWith("dung ") -> "stop"
        else -> "toggle"
      }
      return Route.DirectCall("tool:meridian_radio/radio_toggle_record", JSONObject().put("action", action))
    }

    if (Regex("^(?:huy|tat|bo)\\s+hen\\s+gio\\s+(?:tat|dung)\\s+(?:radio|tivi|tv|dai)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_radio/radio_sleep_timer", JSONObject().put("minutes", 0))
    }
    val sleepMinMatch = Regex("^hen\\s+(?:gio\\s+)?(?:tat|dung)\\s+(?:radio|tivi|tv|dai)(?:\\s+sau)?\\s+(\\d+)\\s+(phut|tieng|gio)$").matchEntire(clean)
    if (sleepMinMatch != null) {
      val n = sleepMinMatch.groupValues[1].toLongOrNull() ?: return Route.AiToolOnly
      val factor = if (sleepMinMatch.groupValues[2] == "phut") 1 else 60
      if (n <= 0 || n > Int.MAX_VALUE / factor) return Route.AiToolOnly
      val mins = (n * factor).toInt()
      return Route.DirectCall("tool:meridian_radio/radio_sleep_timer", JSONObject().put("minutes", mins))
    }

    val epgMatch = Regex("^(?:(?:xem|doc|hoi|tra\\s+cuu|mo)\\s+)?lich\\s+(?:phat\\s+song|chuong\\s+trinh|chieu)(?:\\s+cua)?(?:\\s+(?:kenh|dai|tivi|tv))?\\s*(.*)$").matchEntire(clean)
    if (epgMatch != null) {
      val rest = epgMatch.groupValues[1].trim()
      val dayOffset = when {
        rest.contains("ngay mai") -> 1
        rest.contains("hom qua") -> -1
        else -> 0
      }
      val ch = rest.replace(Regex("\\b(?:hom\\s+nay|ngay\\s+mai|hom\\s+qua|toi\\s+nay)\\b"), "").trim()
      val args = JSONObject().put("query", ch)
      if (dayOffset != 0) args.put("dayOffset", dayOffset)
      return Route.DirectCall("tool:meridian_radio/radio_schedule_query", args)
    }
    val whatIsOnMatch = Regex("^(?:(?:xem|nghe\\s+xem|kiem\\s+tra|hoi|cho\\s+biet)\\s+)?(?:(?:kenh|dai\\s+phat\\s+thanh|dai|tivi|tv|truyen\\s+hinh)\\s+)?(.+?)\\s+(?:(?:hom\\s+nay|toi\\s+nay|ngay\\s+mai|bay\\s+gio|hien\\s+tai|hien\\s+nay|luc\\s+nay|hien)\\s+)?(?:dang\\s+(?:phat|chieu)|chieu|phat)(?:\\s+(?:chuong\\s+trinh|phim))?\\s+gi(?:\\s+(?:bay\\s+gio|luc\\s+nay|hien\\s+tai|hom\\s+nay|toi\\s+nay))?$").matchEntire(clean)?.takeIf {
      knownBroadcastChannelStart.containsMatchIn(it.groupValues[1]) ||
        Regex("^(?:(?:xem|nghe\\s+xem|kiem\\s+tra|hoi|cho\\s+biet)\\s+)?(?:kenh|dai(?:\\s+phat\\s+thanh)?|tivi|tv|truyen\\s+hinh)\\s+").containsMatchIn(clean)
    }
    if (whatIsOnMatch != null) {
      val chRaw = extractSuffixFromRaw(raw, clean, whatIsOnMatch.groups[1]!!.range)
        .replace(Regex("\\s+(?:hiện\\s+tại|hiện\\s+nay|bây\\s+giờ|lúc\\s+này|hôm\\s+nay|tối\\s+nay|ngày\\s+mai|hiện)$", RegexOption.IGNORE_CASE), "")
        .trim()
      if (chRaw.isNotEmpty()) {
        val dayOffset = if (clean.contains("ngay mai")) 1 else 0
        val args = JSONObject().put("query", chRaw)
        if (dayOffset != 0) args.put("dayOffset", dayOffset)
        return Route.DirectCall("tool:meridian_radio/radio_schedule_query", args)
      }
    }
    val searchEpgMatch = Regex("^(?:(?:toi\\s+nay|hom\\s+nay|ngay\\s+mai)\\s+)?(?:kenh\\s+nao\\s+(?:chieu|phat)|tim\\s+chuong\\s+trinh)\\s+(.+)$").matchEntire(clean)
    if (searchEpgMatch != null) {
      val kw = extractSuffixFromRaw(raw, clean, searchEpgMatch.groups[1]!!.range).trim()
      if (kw.isNotEmpty()) {
        val args = JSONObject().put("query", kw)
        if (clean.contains("ngay mai")) args.put("dayOffset", 1)
        return Route.DirectCall("tool:meridian_radio/radio_search_epg", args)
      }
    }

    val playFootballMatch = Regex("^(?:mo|bat|phat|nghe|xem)\\s+(?:truc\\s+tiep\\s+)?(?:tran(?:\\s+dau)?|bong\\s+da(?:\\s+truc\\s+tiep)?|binh\\s+luan\\s+tran)\\s+(.+)$").matchEntire(clean)
    if (playFootballMatch != null) {
      val q = extractSuffixFromRaw(raw, clean, playFootballMatch.groups[1]!!.range).trim()
      if (q.isNotEmpty()) {
        return Route.DirectCall("tool:meridian_radio/radio_play_football", JSONObject().put("query", q))
      }
    }
    if (Regex("^(?:(?:xem|doc|hoi|tra\\s+cuu)?\\s*(?:lich\\s+)?bong\\s+da(?:\\s+truc\\s+tiep|\\s+hom\\s+nay)?|(?:hom\\s+nay|toi\\s+nay)\\s+co\\s+(?:tran\\s+)?bong\\s+da(?:\\s+nao)?|.+\\s+(?:da\\s+may\\s+gio|may\\s+gio\\s+da|da\\s+chua))$").matches(clean)) {
      return Route.DirectCall("tool:meridian_radio/radio_football_query", JSONObject().put("query", raw.trim()))
    }

    val replayMatch = Regex("^(?:mo\\s+|bat\\s+)?(?:nghe\\s+lai|podcast)(?:\\s+(.+))?$").matchEntire(clean)
    if (replayMatch != null && !clean.contains("vua nghe") && !clean.contains("gan nhat")) {
      val q = replayMatch.groups[1]?.let { extractSuffixFromRaw(raw, clean, it.range).trim() }.orEmpty()
      return Route.DirectCall("tool:meridian_radio/radio_play_replay", JSONObject().put("query", q))
    }

    if (Regex("^(?:xem|doc|liet\\s+ke)\\s+(?:danh\\s+sach\\s+)?(?:cac\\s+)?kenh\\s+yeu\\s+thich$").matches(clean)) {
      return Route.DirectCall("tool:meridian_radio/radio_list_channels", JSONObject().put("scope", "favorites"))
    }
    val listType = Regex("^(?:xem|doc|liet\\s+ke)\\s+(?:danh\\s+sach\\s+)?(?:cac\\s+)?kenh\\s+(radio|tivi|tv|truyen\\s+hinh|gan\\s+day)$").matchEntire(clean)
    if (listType != null) {
      val scope = when (listType.groupValues[1]) {
        "radio" -> "radio"
        "gan day" -> "recent"
        else -> "tv"
      }
      return Route.DirectCall("tool:meridian_radio/radio_list_channels", JSONObject().put("scope", scope))
    }
    if (Regex("^(?:xem|doc|liet\\s+ke)\\s+(?:danh\\s+sach\\s+)?(?:cac\\s+)?nhom\\s+kenh(?:\\s+(?:tivi|radio))?$").matches(clean)) {
      return Route.DirectCall("tool:meridian_radio/radio_list_channels", JSONObject().put("scope", "groups"))
    }

    val explicitChannelMatch = Regex(
      "^(?:mo|bat|phat|nghe|xem|chuyen\\s+sang|doi\\s+sang|qua)\\s+(?:(kenh|dai\\s+phat\\s+thanh|dai|tivi|tv|truyen\\s+hinh|radio)\\s+)+(.+)$"
    ).matchEntire(clean)
    if (explicitChannelMatch != null) {
      val kindWord = explicitChannelMatch.groupValues[1]
      val chRaw = extractSuffixFromRaw(raw, clean, explicitChannelMatch.groups[2]!!.range).trim()
      if (chRaw.isNotEmpty() && !Regex("^(?:tiep(?:\\s+theo)?|truoc(?:\\s+do)?|dang\\s+(?:chon|tro)|vua\\s+nghe|gan\\s+nhat|yeu\\s+thich)$").matches(fold(chRaw))) {
        val args = JSONObject().put("query", chRaw)
        if (kindWord in setOf("tivi", "tv", "truyen hinh")) args.put("type", "tv")
        else if (kindWord in setOf("radio", "dai", "dai phat thanh")) args.put("type", "radio")
        return Route.DirectCall("tool:meridian_radio/radio_play_channel", args)
      }
    }
    val directChannelMatch = Regex("^(?:mo|bat|phat|nghe|xem|chuyen\\s+sang|doi\\s+sang)\\s+(.+)$").matchEntire(clean)
    if (directChannelMatch != null) {
      val restFolded = directChannelMatch.groupValues[1].trim()
      if (knownBroadcastChannelStart.containsMatchIn(restFolded)) {
        val chRaw = extractSuffixFromRaw(raw, clean, directChannelMatch.groups[1]!!.range).trim()
        return Route.DirectCall("tool:meridian_radio/radio_play_channel", JSONObject().put("query", chRaw))
      }
    }

    return null
  }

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
    val wifiMatch = Regex("^(bat|mo|tat|dung)\\s+(?:che\\s+do\\s+)?(?:chep|chia\\s+se|truyen)\\s+(?:tep\\s+|file\\s+)?qua\\s+wi[-\\s]*fi$").matchEntire(clean)
    if (wifiMatch != null) {
      val enable = wifiMatch.groupValues[1] in setOf("bat", "mo")
      return Route.DirectCall(
        "tool:meridian_file_manager/wifi_share",
        JSONObject().put("operation", if (enable) "start" else "stop")
      )
    }

    // 1e. Mở thư mục cụ thể hoặc đường dẫn tự nhiên ("mở thư mục tải xuống", "vào bộ nhớ trong rồi vào thư mục video", "mở tải xuống")
    val openDirMatch = Regex(
      "^(?:mo|vao)\\s+(?:thu\\s+muc\\s+)?((?:bo\\s+nho\\s+trong|the\\s+nho|usb|tai\\s+xuong|download|downloads|documents|pictures|anh\\s+chup\\s+man\\s+hinh|screenshots|movies|recordings|quan\\s+ly\\s+tep)(?:\\s+.*)?)$"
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

    if (Regex("^(?:tim|liet\\s+ke|xem)\\s+(?:cac\\s+)?(?:tep\\s+tin|tep|file)\\s+(?:lon|nang)(?:\\s+nhat)?$").matches(clean)) {
      return Route.DirectCall("tool:meridian_file_manager/find_large_files", JSONObject().put("limit", 15))
    }
    if (Regex("^(?:tim|kiem\\s+tra)\\s+(?:cac\\s+)?(?:tep\\s+tin|tep|file)\\s+trung(?:\\s+lap)?$").matches(clean)) {
      return Route.DirectCall("tool:meridian_file_manager/find_duplicates", JSONObject())
    }
    if (Regex("^(?:xem|mo|liet\\s+ke)\\s+thung\\s+rac(?:\\s+quan\\s+ly\\s+tep)?$").matches(clean)) {
      return Route.DirectCall("tool:meridian_file_manager/trash_manage", JSONObject().put("action", "list"))
    }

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
      .replace(Regex("\\bcan\\s+bac\\s+hai\\s+cua\\b"), "sqrt(")
      .replace(Regex("\\bcan\\s+bac\\s+hai\\b"), "sqrt(")
      .replace(Regex("\\bcong\\b"), "+")
      .replace(Regex("\\btru\\b"), "-")
      .replace(Regex("\\bnhan(?:\\s+voi)?\\b"), "*")
      .replace(Regex("\\bchia(?:\\s+cho)?\\b"), "/")
      .replace(Regex("\\bmu\\b"), "^")
      .replace(Regex("(?<=\\d|\\))\\s*x\\s*(?=\\d|\\()"), "*")
      .replace("×", "*")
      .replace("÷", "/")
      .replace(",", ".")
      .replace(Regex("\\s+"), "")
    if (s.contains("sqrt(") && !s.contains(")")) s += ")"
    val hasDigit = s.any { it.isDigit() }
    val hasOp = s.any { it in "+-*/^!%" } || s.contains("sqrt(") || s.contains("sin") || s.contains("cos") || s.contains("tan") || s.contains("log")
    val strippedKnown = s.replace(Regex("[a-z]+")) { match ->
      if (match.value in setOf("sin", "cos", "tan", "log", "ln", "sqrt", "cbrt", "pi", "abs", "fact", "ncr", "npr")) "" else match.value
    }
    val validChars = strippedKnown.all { it.isDigit() || it in "+-*/^!%.()" }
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
  // =========================================================================

  private fun routeSms(raw: String, clean: String): Route? {
    if (Regex("\\b(?:qua|bang|tren)\\s+(?:zalo|messenger|whatsapp|telegram)\\b").containsMatchIn(clean)) return null
    if (Regex("^(?:gui\\s+tin\\s+nhan|nhan\\s+tin|tra\\s+loi\\s+tin\\s+nhan)\\s+.+").matches(clean)
      && !Regex("^tra\\s+loi\\s+nhanh\\s+tin\\s+nhan$").matches(clean)) {
      return Route.AiToolOnly
    }
    if (Regex("^(?:(?:mo|hien)\\s+)?(?:cua\\s+so\\s+(?:noi\\s+)?)?(?:chon\\s+ma\\s+otp|danh\\s+sach\\s+ma\\s+otp)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_sms/open_overlay_otp", JSONObject())
    }
    if (Regex("^(?:(?:mo|hien)\\s+)?(?:cua\\s+so\\s+(?:noi\\s+)?)?(?:tra\\s+loi\\s+nhanh(?:\\s+tin\\s+nhan)?|gui\\s+tin\\s+mau\\s+nhanh)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_sms/open_overlay_reply", JSONObject())
    }
    if (Regex("^(?:(?:lay|doc|sao\\s+chep|copy|xem)\\s+)?(?:ma\\s+)?otp(?:\\s+(?:moi\\s+nhat|gan\\s+nhat|vua\\s+den))?$").matches(clean)) {
      return Route.DirectCall("tool:meridian_sms/get_latest_otp", JSONObject().put("hours", 24).put("copy", true))
    }
    if (Regex("^(?:(?:toi\\s+)?co\\s+bao\\s+nhieu\\s+tin(?:\\s+nhan)?\\s+chua\\s+doc|kiem\\s+tra\\s+tin(?:\\s+nhan)?\\s+(?:moi|chua\\s+doc)|co\\s+tin(?:\\s+nhan)?\\s+(?:moi|chua\\s+doc)\\s+(?:nao\\s+)?khong)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_sms/unread_count", JSONObject())
    }
    val unreadMatch = Regex("^(?:doc|xem)\\s+(?:(\\d+)\\s+)?(?:cac\\s+)?tin(?:\\s+nhan)?\\s+chua\\s+doc(?:\\s+(?:moi\\s+nhat|gan\\s+nhat))?$").matchEntire(clean)
    if (unreadMatch != null) {
      val n = unreadMatch.groupValues[1].toIntOrNull() ?: 5
      return Route.DirectCall("tool:meridian_sms/read_unread", JSONObject().put("limit", n.coerceIn(1, 20)))
    }
    val latestSenderMatch = Regex("^(?:doc|xem)\\s+(?:(\\d+)\\s+)?(?:cac\\s+)?tin(?:\\s+nhan)?(?:\\s+(?:moi\\s+nhat|gan\\s+nhat))?\\s+(?:cua|tu)\\s+(.+)$").matchEntire(clean)
    if (latestSenderMatch != null) {
      val n = latestSenderMatch.groupValues[1].toIntOrNull() ?: 5
      val sender = extractSuffixFromRaw(raw, clean, latestSenderMatch.groups[2]!!.range).trim()
      if (sender.isNotEmpty()) {
        return Route.DirectCall("tool:meridian_sms/read_latest", JSONObject().put("limit", n.coerceIn(1, 20)).put("sender", sender))
      }
    }
    val latestMatch = Regex("^(?:doc|xem)\\s+(?:(\\d+)\\s+)?(?:cac\\s+)?tin(?:\\s+nhan)?\\s+(?:moi\\s+nhat|gan\\s+nhat|vua\\s+den)$").matchEntire(clean)
    if (latestMatch != null) {
      val n = latestMatch.groupValues[1].toIntOrNull() ?: 5
      return Route.DirectCall("tool:meridian_sms/read_latest", JSONObject().put("limit", n.coerceIn(1, 20)))
    }
    val bankMatch = Regex("^(?:(?:tom\\s+tat|doc|xem|kiem\\s+tra)\\s+)?(?:tin(?:\\s+nhan)?\\s+(?:cua\\s+)?ngan\\s+hang|bien\\s+dong\\s+so\\s+du|so\\s+du\\s+ngan\\s+hang)(?:\\s+(?:hom\\s+nay|gan\\s+nhat|moi\\s+nhat|(?:trong\\s+)?(\\d+)\\s+ngay(?:\\s+qua)?))?$").matchEntire(clean)
    if (bankMatch != null) {
      val days = bankMatch.groupValues[1].toIntOrNull() ?: 1
      return Route.DirectCall("tool:meridian_sms/bank_summary", JSONObject().put("days", days.coerceIn(1, 30)))
    }
    val searchMatch = Regex("^(?:tim(?:\\s+kiem)?)\\s+tin(?:\\s+nhan)?\\s+(?:(?:co\\s+tu|chua\\s+tu|chua|ve|co)\\s+)?(.+)$").matchEntire(clean)
    if (searchMatch != null) {
      val q = extractSuffixFromRaw(raw, clean, searchMatch.groups[1]!!.range).trim()
      if (q.isNotEmpty()) {
        return Route.DirectCall("tool:meridian_sms/search_messages", JSONObject().put("query", q).put("limit", 10))
      }
    }
    if (Regex("^danh\\s+dau\\s+(?:tat\\s+ca|het|toan\\s+bo)(?:\\s+tin(?:\\s+nhan)?)?\\s+(?:la\\s+)?da\\s+doc$").matches(clean)) {
      return Route.DirectCall("tool:meridian_sms/mark_all_read", JSONObject())
    }
    val markOneMatch = Regex("^danh\\s+dau\\s+da\\s+doc\\s+(?:tin(?:\\s+nhan)?\\s+|cuoc\\s+tro\\s+chuyen\\s+)?(?:cua\\s+)?(.+)$").matchEntire(clean)
    if (markOneMatch != null) {
      val sender = extractSuffixFromRaw(raw, clean, markOneMatch.groups[1]!!.range).trim()
      if (sender.isNotEmpty()) {
        return Route.DirectCall("tool:meridian_sms/mark_thread_read", JSONObject().put("sender", sender))
      }
    }
    if (Regex("^(?:xem|doc|liet\\s+ke)\\s+(?:danh\\s+sach\\s+)?(?:cac\\s+)?biet\\s+danh(?:\\s+doc(?:\\s+rieng)?)?$").matches(clean)) {
      return Route.DirectCall("tool:meridian_sms/list_aliases", JSONObject())
    }
    val setAliasMatch = Regex("^(?:dat|doi|luu)\\s+biet\\s+danh(?:\\s+doc(?:\\s+rieng)?)?(?:\\s+cho)?\\s+(\\S+)\\s+(?:la|thanh)\\s+(.+)$").matchEntire(clean)
    if (setAliasMatch != null) {
      val addr = setAliasMatch.groupValues[1].trim()
      val alias = extractSuffixFromRaw(raw, clean, setAliasMatch.groups[2]!!.range).trim()
      if (addr.isNotEmpty() && alias.isNotEmpty()) {
        return Route.DirectCall("tool:meridian_sms/set_alias", JSONObject().put("address", addr).put("alias", alias))
      }
    }
    val delAliasMatch = Regex("^(?:xoa|bo)\\s+biet\\s+danh(?:\\s+doc(?:\\s+rieng)?)?(?:\\s+(?:cua|cho))?\\s+(\\S+)$").matchEntire(clean)
    if (delAliasMatch != null) {
      return Route.DirectCall("tool:meridian_sms/set_alias", JSONObject().put("address", delAliasMatch.groupValues[1].trim()).put("alias", ""))
    }
    if (Regex("^(?:kiem\\s+tra\\s+(?:tai\\s+khoan\\s+nha\\s+mang|tien\\s+dien\\s+thoai|so\\s+du\\s+sim)|goi\\s+ma\\s+ussd)$").matches(clean)) {
      return Route.DirectCall("tool:meridian_sms/check_ussd", JSONObject())
    }
    if (Regex("^(?:mo|vao)\\s+hop\\s+thu\\s+chua\\s+doc$").matches(clean)) {
      return Route.DirectCall("tool:meridian_sms/open_sms", JSONObject().put("mode", "unread"))
    }
    if (Regex("^(?:mo\\s+)?(?:soan|viet)\\s+tin(?:\\s+nhan)?(?:\\s+moi)?$").matches(clean)) {
      return Route.DirectCall("tool:meridian_sms/open_sms", JSONObject().put("mode", "compose"))
    }
    val openThreadMatch = Regex("^(?:mo|xem)\\s+(?:cuoc\\s+tro\\s+chuyen|tin\\s+nhan)\\s+(?:cua|voi)\\s+(.+)$").matchEntire(clean)
    if (openThreadMatch != null) {
      val sender = extractSuffixFromRaw(raw, clean, openThreadMatch.groups[1]!!.range).trim()
      if (sender.isNotEmpty()) {
        return Route.DirectCall("tool:meridian_sms/open_sms", JSONObject().put("sender", sender))
      }
    }
    if (Regex("^(?:mo|vao)\\s+(?:ung\\s+dung\\s+)?tin\\s+nhan(?:\\s+meridian)?$").matches(clean)) {
      return Route.DirectCall("tool:meridian_sms/open_sms", JSONObject().put("mode", "inbox"))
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
