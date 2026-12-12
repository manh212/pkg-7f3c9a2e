package com.google.android.accessibility.talkback.appstore

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class PackageLaunchManifestTest {
  private val settings = "com.google.android.accessibility.talkback.preference.SettingsLauncher"
  private val phone = "com.khiemthi.dienthoai.MainActivity"
  private val sms = "com.google.android.accessibility.talkback.appstore.MeridianSmsActivity"
  private val root = generateSequence(File(".").canonicalFile) { it.parentFile }
    .first { File(it, "talkback/src/main/AndroidManifest.xml").isFile }
  private val filters = listOf("src/main", "talkback/src/main", "talkback/src/phone").flatMap {
    val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    val nodes = factory.newDocumentBuilder().parse(File(root, "$it/AndroidManifest.xml"))
      .getElementsByTagName("intent-filter")
    (0 until nodes.length).map { index -> nodes.item(index) as Element }
  }

  private fun Element.attr(name: String) =
    getAttributeNS("http://schemas.android.com/apk/res/android", name)

  private fun Element.has(tag: String, name: String): Boolean {
    val nodes = getElementsByTagName(tag)
    return (0 until nodes.length).any { (nodes.item(it) as Element).attr("name") == name }
  }

  private fun main(category: String) = filters.filter {
    it.has("action", "android.intent.action.MAIN") && it.has("category", "android.intent.category.$category")
  }

  @Test fun installerOpenTargetsSettingsRegardlessOfInstalledTools() {
    val alias = main("INFO").single().parentNode as Element
    assertEquals(settings, alias.attr("name"))
    assertEquals("true", alias.attr("exported"))
    val phoneActivity = main("LAUNCHER").single { (it.parentNode as Element).attr("name") == phone }
      .parentNode as Element
    assertTrue(phoneActivity.attr("taskAffinity").endsWith(".meridian_phone"))
    assertTrue(phoneActivity.attr("taskAffinity") != alias.attr("taskAffinity"))
    assertTrue(alias.attr("enabled") != "false")
    assertEquals("com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity",
      alias.attr("targetActivity"))
    val priorities = main("LAUNCHER").associate {
      (it.parentNode as Element).attr("name") to (it.attr("priority").toIntOrNull() ?: 0)
    }
    assertEquals(setOf(settings, phone, sms), priorities.keys)
    for (enabled in listOf(emptySet(), setOf(phone), setOf(sms), setOf(phone, sms))) {
      val active = priorities.filterKeys { it == settings || it in enabled }
      assertEquals(setOf(settings), active.filterValues { it == active.values.maxOrNull() }.keys)
    }
  }

  @Test fun explicitToolLaunchersAndDialRoutesRemainAvailable() {
    for (tool in listOf(phone, sms)) {
      val component = main("LAUNCHER").single { (it.parentNode as Element).attr("name") == tool }
      assertEquals("true", (component.parentNode as Element).attr("exported"))
    }
    assertTrue(filters.any { (it.parentNode as Element).attr("name") == phone &&
      it.has("action", "android.intent.action.DIAL") &&
      it.has("category", "android.intent.category.DEFAULT") && it.attr("priority").isEmpty() })
  }
}
