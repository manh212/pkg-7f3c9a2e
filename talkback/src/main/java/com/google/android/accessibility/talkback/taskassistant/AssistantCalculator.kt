package com.google.android.accessibility.talkback.taskassistant

import android.content.Context
import com.google.android.accessibility.talkback.actor.voicecommands.VietnameseNumbers
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.appstore.PluginToolProvider
import org.json.JSONObject

internal object AssistantCalculator {
  fun expression(spoken: String): String? {
    val words = TaskTextMatching.normalize(spoken)
      .replace(Regex("[,;]\\s*(?=(?:xong|roi|sau do|tiep tuc|tiep theo|cong|tru|nhan|chia)\\b)"), " ")
      .replace(Regex("\\b(?:xong roi|roi|xong|sau do|tiep tuc|tiep theo)\\s+(?=(?:cong|tru|nhan|chia)\\b|[+*/-])"), "")
    var value = VietnameseNumbers.convert(words)
      .replace(Regex("^(?:(?:hay|vui long|lam on) )?(?:tinh(?: ho| giup)?(?: toi)?|phep tinh|ket qua cua|lay) +"), "")
      .replace(Regex("(?: (?:bang|la) (?:bao nhieu|may)| (?:bang bao nhieu|giup toi|ho toi|nhe))+$"), "")
      .replace(Regex("\\bkhong\\b"), "0")
      .replace(Regex("\\b(?:ket qua (?:truoc|vua roi)|dap an truoc)\\b"), "ans")
      .replace(Regex("(?<=\\d) phay (?=\\d)"), ".")
      .replace(Regex("\\bcong(?: voi)?\\b"), "+").replace(Regex("\\btru(?: di)?\\b"), "-")
      .replace(Regex("\\bnhan(?: voi)?\\b"), "*").replace(Regex("\\bchia(?: cho)?\\b"), "/")
      .replace(Regex("\\b(?:luy thua|mu)\\b"), "^")
      .replace(Regex("\\bphan tram\\b"), "%").replace(Regex("\\bgiai thua\\b"), "!")
      .replace(Regex("\\bbinh phuong\\b"), "^2").replace(Regex("\\blap phuong\\b"), "^3")
      .replace(Regex("\\bmo ngoac\\b"), "(").replace(Regex("\\bdong ngoac\\b"), ")")
      .replace(Regex("\\bam (?=\\d)"), "-")
    value = value.replace(Regex("(?:can (?:bac 2 )?|can bac hai )(?:cua )?([-+]?\\d+(?:[.]\\d+)?)"), "sqrt($1)")
      .replace(Regex("can bac 3 (?:cua )?([-+]?\\d+(?:[.]\\d+)?)"), "cbrt($1)")
      .replace(Regex("\\b(sin|cos|tan|log|ln) (?:cua )?([-+]?\\d+(?:[.]\\d+)?)(?: do| radian| grad)?\\b"), "$1($2)")
      .replace('×', '*').replace('÷', '/').replace('−', '-').replace('–', '-').replace('—', '-').trim().trimEnd('?', '=', ' ')
    if (!Regex("[a-z_]+\\s*\\(").containsMatchIn(value)) value = value.replace(Regex("(?<=\\d),(?=\\d)"), ".")
    if (value.length !in 1..600 || !Regex("[+*/^!%()-]|\\b(?:sin|cos|tan|sqrt|cbrt|log|ln|abs|fact|ncr|npr|gcd|lcm|ans)\\b").containsMatchIn(value)) return null
    val names = Regex("[a-z_]+[0-9]*").findAll(value).map { it.value }.toSet()
    if (names.any { it !in setOf("pi","e","ans","preans","a","b","c","d","f","m","y","sin","cos","tan","asin","acos","atan","sinh","cosh","tanh","log","ln","sqrt","cbrt","exp","abs","fact","int","intg","floor","ceil","ncr","npr","mod","logb","root","gcd","lcm","ranint","rand") }) return null
    if (!Regex("[0-9a-z_+*/^!%().,\\s-]+").matches(value)) return null
    return value
  }

  fun answer(context: Context, spoken: String): String? {
    val expression = expression(spoken) ?: return null
    if (AssistantArithmetic.supports(expression)) {
      return runCatching {
        val unlocked = androidx.core.os.UserManagerCompat.isUserUnlocked(context) && context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked != true
        val state = if (unlocked) context.getSharedPreferences("assistant_calculation", Context.MODE_PRIVATE) else null
        val previous = (if (expression.contains("ans")) state?.getString("numerator", null) else null)?.let { numerator ->
          AssistantArithmetic.value(java.math.BigInteger(numerator), java.math.BigInteger(state?.getString("denominator", "1") ?: "1"))
        }
        val result = AssistantArithmetic.evaluate(expression, previous)
        state?.edit()?.putString("numerator", result.numerator.toString())?.putString("denominator", result.denominator.toString())?.apply()
        val (text, exact) = result.decimal()
        if (unlocked && PluginManager.isInstalled(context, "casio_calculator")) {
          val calculator = context.getSharedPreferences("calculator", Context.MODE_PRIVATE)
          val old = calculator.getLong("ans", 0L)
          val numeric = text.toDoubleOrNull()
          if (numeric != null && numeric.isFinite()) calculator.edit().putLong("preans", old).putLong("ans", java.lang.Double.doubleToLongBits(numeric)).apply()
        }
        "Kết quả là ${if (exact) "" else "xấp xỉ "}${text.replace('.', ',')}"
      }.getOrElse { it.message ?: "Không tính được biểu thức" }
    }
    if (!PluginManager.isInstalled(context, "casio_calculator")) return null
    val provider = runCatching {
      PluginManager.loadClassOrNull(context, "casio_calculator", "vn.sosang.calculator.AssistantTools")
        ?.getDeclaredConstructor()?.newInstance() as? PluginToolProvider
    }.getOrNull() ?: return null
    var reply: String? = null
    val arguments = JSONObject().put("expression", expression)
    val spokenWords = TaskTextMatching.normalize(spoken)
    when {
      Regex("\\bradian\\b").containsMatchIn(spokenWords) -> arguments.put("angle", "rad")
      Regex("\\bgrad\\b").containsMatchIn(spokenWords) -> arguments.put("angle", "grad")
      Regex("\\bdo\\b").containsMatchIn(spokenWords) -> arguments.put("angle", "deg")
    }
    provider.execute(context, "calculate", arguments.toString()) { raw ->
      val result = JSONObject(raw)
      if (result.optString("status") == "success") {
        result.optJSONObject("data")?.optString("value")?.toBigDecimalOrNull()?.let { number ->
          val exact = AssistantArithmetic.fromDecimal(number)
          context.getSharedPreferences("assistant_calculation", Context.MODE_PRIVATE).edit().putString("numerator", exact.numerator.toString()).putString("denominator", exact.denominator.toString()).apply()
        }
      }
      reply = if (result.optString("status") == "success") "Kết quả là ${result.getJSONObject("data").getString("text")}" else result.optString("message")
    }
    return reply
  }
}
