package com.google.android.accessibility.talkback.appstore

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

class RadioNetworkSecurityTest {
  private val root = generateSequence(File(".").canonicalFile) { it.parentFile }
    .first { File(it, "talkback/src/main/AndroidManifest.xml").isFile }
  private val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }

  @Test fun cleartextExceptionIsLimitedToTheExactRadioCdnHost() {
    val config = factory.newDocumentBuilder().parse(
      File(root, "talkback/src/main/res/xml/network_security_config.xml"))
    val base = config.getElementsByTagName("base-config").item(0) as Element
    assertEquals("false", base.getAttribute("cleartextTrafficPermitted"))
    assertEquals(1, config.getElementsByTagName("base-config").length)
    val domains = config.getElementsByTagName("domain-config")
    assertEquals(1, domains.length)
    val exception = domains.item(0) as Element
    assertEquals("true", exception.getAttribute("cleartextTrafficPermitted"))
    val names = config.getElementsByTagName("domain")
    assertEquals(1, names.length)
    val host = names.item(0) as Element
    assertEquals("cdn1.aismile.dpdns.org", host.textContent.trim())
    assertEquals("false", host.getAttribute("includeSubdomains"))
    assertEquals(exception, host.parentNode)
    val certificates = config.getElementsByTagName("certificates")
    assertEquals(1, certificates.length)
    assertEquals("system", (certificates.item(0) as Element).getAttribute("src"))
  }

  @Test fun hostManifestRetainsNetworkSecurityConfigAndRejectsGeneralCleartext() {
    val manifest = factory.newDocumentBuilder().parse(
      File(root, "talkback/src/main/AndroidManifest.xml"))
    val application = manifest.getElementsByTagName("application").item(0) as Element
    val android = "http://schemas.android.com/apk/res/android"
    assertEquals("false", application.getAttributeNS(android, "usesCleartextTraffic"))
    assertEquals("@xml/network_security_config",
      application.getAttributeNS(android, "networkSecurityConfig"))
  }
}
