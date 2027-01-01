package com.google.android.accessibility.talkback.update

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesTest {
  private fun entry(build: Int, name: String, text: String) =
    JSONObject().put("build", build).put("version_name", name).put("text", text)

  private fun group(name: String, vararg entries: JSONObject) =
    JSONObject().put("version_name", name).put("entries", JSONArray(entries.toList()))

  @Test fun stableOnlyShowsChangesAfterInstalledBuild() {
    val payload = JSONObject().put("release_notes", JSONArray().put(group("2027.2",
      entry(100000305, "2027.2", "Tính năng mới"))).put(group("2027.1",
      entry(100000301, "2027.1", "Đã có"),
      entry(100000303, "2027.1", "Sửa giọng nói"))))
    assertEquals(listOf("Phiên bản 2027.2\nTính năng mới", "Phiên bản 2027.1\nSửa giọng nói"),
      ReleaseNotes.changes(payload, 100000301))
    assertEquals(2, ReleaseNotes.read(payload).size)
    assertTrue(ReleaseNotes.changes(payload, 100000305).isEmpty())
  }

  @Test fun betaDistinguishesUpdatesWithSameBuild() {
    val payload = JSONObject().put("release_notes", JSONArray().put(group("2027.1",
      entry(100000300, "2027.1-dev.2", "Đã có"),
      entry(100000300, "2027.1-dev.3", "Tính năng mới"))))
    assertEquals(listOf("Phiên bản 2027.1\nTính năng mới"),
      ReleaseNotes.changes(payload, 100000300, "2027.1-dev.2", true))
  }
}
