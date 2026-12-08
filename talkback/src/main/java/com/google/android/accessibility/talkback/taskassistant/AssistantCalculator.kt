package com.google.android.accessibility.talkback.taskassistant

import android.content.Context
import com.google.android.accessibility.talkback.actor.voicecommands.VietnameseNumbers
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.appstore.PluginToolProvider
import org.json.JSONObject

internal object AssistantCalculator {
  fun expression(spoken: String): String? {
    var value = VietnameseNumbers.convert(TaskTextMatching.normalize(spoken))
      .replace(Regex("^(?:(?:hay|vui long|lam on) )?(?:tinh(?: ho| giup)?(?: toi)?|phep tinh|ket qua cua) +"), "")
      .replace(Regex("(?: (?:bang|la) (?:bao nhieu|may)| (?:bang bao nhieu|giup toi|ho toi|nhe))+$"), "")
      .replace(Regex("\\bkhong\\b"), "0")
      .replace(Regex("\\b(?:ket qua (?:truoc|vua roi)|dap an truoc)\\b"), "ans")
      .replace(Regex("(?<=\\d) phay (?=\\d)"), ".")
      .replace(Regex("\\bcong\\b"), "+").replace(Regex("\\btru\\b"), "-")
      .replace(Regex("\\bnhan(?: voi)?\\b"), "*").replace(Regex("\\bchia(?: cho)?\\b"), "/")
      .replace(Regex("\\b(?:luy thua|mu)\\b"), "^")
      .replace(Regex("\\bphan tram\\b"), "%").replace(Regex("\\bgiai thua\\b"), "!")
      .replace(Regex("\\bbinh phuong\\b"), "^2").replace(Regex("\\blap phuong\\b"), "^3")
      .replace(Regex("\\bmo ngoac\\b"), "(").replace(Regex("\\bdong ngoac\\b"), ")")
      .replace(Regex("\\bam (?=\\d)"), "-")
    value = value.replace(Regex("(?:can (?:bac 2 )?|can bac hai )(?:cua )?([-+]?\\d+(?:[.]\\d+)?)"), "sqrt($1)")
      .replace(Regex("can bac 3 (?:cua )?([-+]?\\d+(?:[.]\\d+)?)"), "cbrt($1)")
      .replace(Regex("\\b(sin|cos|tan|log|ln) (?:cua )?([-+]?\\d+(?:[.]\\d+)?)(?: do)?\\b"), "$1($2)")
      .replace('×', '*').replace('÷', '/').replace('−', '-').trim().trimEnd('?', '=', ' ')
    if (value.length !in 1..600 || !Regex("[+*/^!%()-]|\\b(?:sin|cos|tan|sqrt|cbrt|log|ln|abs|fact|ncr|npr|gcd|lcm|ans)\\b").containsMatchIn(value)) return null
    val names = Regex("[a-z_]+[0-9]*").findAll(value).map { it.value }.toSet()
    if (names.any { it !in setOf("pi","e","ans","preans","a","b","c","d","f","m","y","sin","cos","tan","asin","acos","atan","sinh","cosh","tanh","log","ln","sqrt","cbrt","exp","abs","fact","int","intg","floor","ceil","ncr","npr","mod","logb","root","gcd","lcm","ranint","rand") }) return null
    if (!Regex("[0-9a-z_+*/^!%().,\\s-]+").matches(value)) return null
    return value
  }

  fun answer(context: Context, spoken: String): String? {
    val expression = expression(spoken) ?: return null
    if (!PluginManager.isInstalled(context, "casio_calculator")) return null
    val provider = runCatching {
      PluginManager.loadClassOrNull(context, "casio_calculator", "vn.sosang.calculator.AssistantTools")
        ?.getDeclaredConstructor()?.newInstance() as? PluginToolProvider
    }.getOrNull() ?: return null
    var reply: String? = null
    provider.execute(context, "calculate", JSONObject().put("expression", expression).toString()) { raw ->
      val result = JSONObject(raw)
      reply = if (result.optString("status") == "success") "Kết quả là ${result.getJSONObject("data").getString("text")}" else result.optString("message")
    }
    return reply
  }
}
