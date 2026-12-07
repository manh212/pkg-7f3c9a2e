package com.google.android.accessibility.talkback.appstore

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

class RecorderConsentManifestTest {
  @Test fun consentParentCanKeepTheSystemDialogInItsTask() {
    val activityName = "vn.ghiam.cuocgoi.QuickRecordActivity"
    val manifest = generateSequence(File(".").absoluteFile) { it.parentFile }
      .map { File(it, "src/main/AndroidManifest.xml") }
      .first { it.isFile && it.readText().contains(activityName) }
    val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    val activities = factory.newDocumentBuilder().parse(manifest).getElementsByTagName("activity")
    val android = "http://schemas.android.com/apk/res/android"
    val consentParent = (0 until activities.length)
      .map { activities.item(it) as Element }
      .single { it.getAttributeNS(android, "name") == activityName }
    assertEquals("singleTop", consentParent.getAttributeNS(android, "launchMode"))
  }
}
