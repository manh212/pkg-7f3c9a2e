package com.google.android.accessibility.talkback.taskassistant

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.provider.Settings
import com.google.android.accessibility.talkback.actor.voicecommands.VietnameseNumbers
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal object AssistantBasicQueries {
  enum class Kind { TIME, DATE, DATE_TIME, BATTERY, CHARGING, MEDIA_VOLUME, RING_VOLUME, ALARM_VOLUME, SPEECH_VOLUME, SPEECH_RATE, BRIGHTNESS, CONNECTION, CALCULATION }
  data class Query(val kind: Kind, val day: Long = 0, val expression: String = "") {
    val needsUnlock: Boolean get() = kind !in setOf(Kind.TIME, Kind.DATE, Kind.DATE_TIME, Kind.CALCULATION)
  }
  data class Reply(val message: String, val needsUnlock: Boolean = false)

  fun parse(text: String): Query? {
    var words = TaskProtocol.normalize(AssistantLanguage.query(text)).trim().trimEnd('?', '!', '.', ' ')
    words = words.replace(Regex("^(?:tro ly oi[, ]+)?(?:(?:hay|vui long|lam on|cho toi biet|cho minh biet|cho toi hoi|cho minh hoi|noi cho toi biet|toi muon biet) )*"), "")
      .replace(Regex("(?:,? (?:giup|ho|gium)(?: (?:toi|minh))?| (?:nhe|nha|voi|a|vay))+$"), "").trim()
    if (Regex("(?:(?:doc|xem|noi) )?(?:(?:bay gio|hien tai) (?:la |da )?)?(?:may gio|bao nhieu gio|gio (?:la )?(?:may|bao nhieu)|thoi gian hien tai)(?: (?:roi|bay gio|hien tai))?").matches(words)) return Query(Kind.TIME)
    if (Regex("(?:doc|xem) (?:gio|thoi gian)(?: hien tai)?").matches(words)) return Query(Kind.TIME)
    if (Regex("(?:(?:doc|xem) )?(?:ngay gio|gio va ngay|ngay va gio|ngay thang va gio)(?: hien tai| bay gio| hom nay)?").matches(words)) return Query(Kind.DATE_TIME)
    words = words.replace(Regex("^((?:hom nay|ngay mai|ngay kia|hom qua) la )the may$"), "$1thu may")
    val date = Regex("(?:(?:doc|xem) )?(?:(hom nay|ngay mai|ngay kia|hom qua) (?:la )?)?(?:thu may|ngay (?:may|bao nhieu|gi)|ngay thang(?: nam)?)(?: (hom nay|ngay mai|ngay kia|hom qua))?").matchEntire(words)
    if (date != null) {
      val day = listOf(date.groupValues[1], date.groupValues[2]).filter { it.isNotEmpty() }
      if (day.distinct().size > 1) return null
      return Query(Kind.DATE, when (day.firstOrNull()) { "ngay mai" -> 1; "ngay kia" -> 2; "hom qua" -> -1; else -> 0 })
    }
    if (Regex("(?:(?:doc|xem|kiem tra|bao) )?(?:pin|muc pin|dung luong pin|phan tram pin)(?: (?:con|la|hien tai))?(?: (?:bao nhieu|may)(?: phan tram)?)?(?: roi)?").matches(words)) return Query(Kind.BATTERY)
    if (Regex("(?:(?:dien thoai|may|pin) )?(?:co )?(?:dang )?sac(?: pin)? (?:khong|chua)").matches(words) || words == "trang thai sac") return Query(Kind.CHARGING)
    if (Regex("(?:(?:doc|xem|kiem tra) )?toc do (?:doc|noi|giong noi|giong doc)(?: (?:hien tai|dang|la))?(?: (?:bao nhieu|may)(?: phan tram)?)?").matches(words)) return Query(Kind.SPEECH_RATE)
    val volume = Regex("(?:(?:doc|xem|kiem tra) )?am luong(?: (media|da phuong tien|nhac|chuong|bao thuc|giong doc|trinh doc man hinh))?(?: (?:hien tai|dang|la|o muc))?(?: (?:bao nhieu|may)(?: phan tram)?)?").matchEntire(words)
    if (volume != null) return Query(when (volume.groupValues[1]) {
      "chuong" -> Kind.RING_VOLUME; "bao thuc" -> Kind.ALARM_VOLUME
      "giong doc", "trinh doc man hinh" -> Kind.SPEECH_VOLUME
      else -> Kind.MEDIA_VOLUME
    })
    if (Regex("(?:(?:doc|xem|kiem tra) )?do sang(?: man hinh)?(?: (?:hien tai|dang|la|o muc))?(?: (?:bao nhieu|may)(?: phan tram)?)?").matches(words)) return Query(Kind.BRIGHTNESS)
    if (Regex("(?:(?:may|dien thoai) )?(?:co )?(?:ket noi |co )?(?:mang|internet)(?: (?:khong|chua))?").matches(words) || words in setOf("kiem tra ket noi mang", "trang thai mang", "dang dung mang gi")) return Query(Kind.CONNECTION)
    val expression = VietnameseNumbers.convert(words.removePrefix("tinh ").removePrefix("phep tinh "))
      .replace(Regex(" (?:bang|la) bao nhieu$| bang may$"), "")
      .replace(Regex("\\bkhong\\b"), "0")
      .replace(Regex("(?<=\\d) phay (?=\\d)"), ".").replace("am ", "-")
    val number = "[-+]?\\d{1,12}(?:[.,]\\d{1,8})?"
    if (Regex("$number\\s*(?:cong|tru|nhan(?: voi)?|chia(?: cho)?|[+*/×÷-])\\s*$number").matches(expression)) return Query(Kind.CALCULATION, expression = expression)
    return null
  }

  fun answer(context: Context, text: String, locked: Boolean, now: ZonedDateTime = ZonedDateTime.now()): Reply? {
    if (locked && AssistantCalculator.expression(text)?.let { Regex("\\b(ans|preans|a|b|c|d|f|m|y)\\b").containsMatchIn(it) } == true) return Reply("Hãy mở khóa điện thoại để dùng bộ nhớ máy tính", true)
    AssistantCalculator.answer(context, text)?.let { return Reply(it) }
    val query = parse(text) ?: return null
    if (locked && query.needsUnlock) return Reply("Hãy mở khóa điện thoại để đọc trạng thái máy", true)
    val general = generalAnswer(query, now)
    if (general != null) return Reply(general)
    return Reply(runCatching { deviceAnswer(context, query.kind) }.getOrElse { "Chưa đọc được trạng thái này từ điện thoại" })
  }

  fun generalAnswer(query: Query, now: ZonedDateTime): String? {
    val date = now.plusDays(query.day).format(DateTimeFormatter.ofPattern("EEEE, 'ngày' d 'tháng' M 'năm' yyyy", Locale("vi", "VN")))
    val time = "${now.hour} giờ ${now.minute} phút"
    return when (query.kind) {
      Kind.TIME -> "Bây giờ là $time"
      Kind.DATE -> date
      Kind.DATE_TIME -> "$time, $date"
      Kind.CALCULATION -> calculate(query.expression)
      else -> null
    }
  }

  private fun calculate(expression: String): String {
    val match = Regex("([-+]?\\d+(?:[.,]\\d+)?)\\s*(cong|tru|nhan(?: voi)?|chia(?: cho)?|[+*/×÷-])\\s*([-+]?\\d+(?:[.,]\\d+)?)").matchEntire(expression)
      ?: return "Phép tính chưa hợp lệ"
    val left = BigDecimal(match.groupValues[1].replace(',', '.'))
    val right = BigDecimal(match.groupValues[3].replace(',', '.'))
    val result = when (match.groupValues[2]) {
      "cong", "+" -> left + right
      "tru", "-" -> left - right
      "nhan", "nhan voi", "*", "×" -> left * right
      else -> {
        if (right.signum() == 0) return "Không thể chia cho không"
        left.divide(right, 8, RoundingMode.HALF_UP)
      }
    }
    return "Kết quả là ${result.stripTrailingZeros().toPlainString().replace('.', ',')}"
  }

  private fun deviceAnswer(context: Context, kind: Kind): String {
    if (kind == Kind.BATTERY || kind == Kind.CHARGING) {
      val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ?: return "Chưa đọc được trạng thái pin"
      val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
      val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
      val status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
      val charging = when (status) {
        BatteryManager.BATTERY_STATUS_CHARGING -> "Đang sạc"
        BatteryManager.BATTERY_STATUS_FULL -> "Pin đã đầy"
        BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Không sạc"
        else -> "Chưa xác định được trạng thái sạc"
      }
      return if (kind == Kind.CHARGING) charging
        else if (scale > 0 && level in 0..scale) "Pin ${(level.toLong() * 100 / scale)} phần trăm. $charging"
        else "Chưa đọc được phần trăm pin. $charging"
    }
    if (kind == Kind.SPEECH_RATE) {
      val rate = com.google.android.accessibility.talkback.actor.SpeechRateAndPitchActor(context).speechRatePercentage
      return "Tốc độ đọc $rate phần trăm"
    }
    if (kind == Kind.SPEECH_VOLUME) {
      val value = com.google.android.accessibility.talkback.selector.SpeechVolumeControl.get(
        context, com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(context))
      return "Âm lượng giọng đọc $value phần trăm"
    }
    if (kind == Kind.BRIGHTNESS) {
      if (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1) < 0) return "Chưa đọc được độ sáng màn hình"
      val slider = com.google.android.accessibility.talkback.quicksettings.QuickControls(context)
        .slider(com.google.android.accessibility.talkback.quicksettings.QuickControl.BRIGHTNESS)
      return slider?.let { "Độ sáng màn hình ${it.value} phần trăm" } ?: "Chưa đọc được độ sáng màn hình"
    }
    if (kind == Kind.CONNECTION) {
      val manager = context.getSystemService(ConnectivityManager::class.java)
      val capabilities = manager?.getNetworkCapabilities(manager.activeNetwork)
      if (capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return "Chưa có kết nối Internet"
      if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return "Có kết nối mạng, chưa xác nhận truy cập Internet"
      val transport = when {
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "dữ liệu di động"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "mạng dây"
        else -> "mạng hiện tại"
      }
      return "Đã kết nối Internet qua $transport"
    }
    val audio = context.getSystemService(AudioManager::class.java) ?: return "Chưa đọc được âm lượng"
    val (stream, label) = when (kind) {
      Kind.RING_VOLUME -> AudioManager.STREAM_RING to "Âm lượng chuông"
      Kind.ALARM_VOLUME -> AudioManager.STREAM_ALARM to "Âm lượng báo thức"
      Kind.SPEECH_VOLUME -> AudioManager.STREAM_ACCESSIBILITY to "Âm lượng trình đọc màn hình"
      else -> AudioManager.STREAM_MUSIC to "Âm lượng nhạc"
    }
    val max = audio.getStreamMaxVolume(stream)
    return if (max > 0) "$label ${audio.getStreamVolume(stream) * 100 / max} phần trăm" else "Chưa đọc được âm lượng"
  }
}
