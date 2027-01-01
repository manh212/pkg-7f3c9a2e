package com.google.android.accessibility.talkback.update

import org.json.JSONObject

object ReleaseNotes {
  data class Entry(val build: Int, val versionName: String, val text: String)
  data class Version(val name: String, val entries: List<Entry>)

  private val baseName = Regex("[0-9]+(?:\\.[0-9]+)+")
  private val fullName = Regex("[0-9]+(?:\\.[0-9]+)+(?:-dev\\.[0-9]+)?")

  fun read(payload: JSONObject): List<Version> {
    val array = payload.optJSONArray("release_notes") ?: return emptyList()
    return (0 until array.length()).mapNotNull { index ->
      val row = array.optJSONObject(index) ?: return@mapNotNull null
      val name = row.optString("version_name")
      if (name.length > 64 || !name.matches(baseName)) return@mapNotNull null
      val notes = row.optJSONArray("entries") ?: return@mapNotNull null
      val entries = (0 until notes.length()).mapNotNull { i ->
        val item = notes.optJSONObject(i) ?: return@mapNotNull null
        val build = item.optInt("build")
        val version = item.optString("version_name")
        val text = item.optString("text").trim()
        if (build <= 100000200 || version.length > 64 ||
          !version.matches(fullName) || version.substringBefore("-dev.") != name ||
          text.isBlank() || text.length > 20000) null else Entry(build, version, text)
      }
      Version(name, entries)
    }
  }

  fun changes(payload: JSONObject, installedBuild: Int, installedName: String? = null, beta: Boolean = false): List<String> =
    read(payload).mapNotNull { group ->
      val relevant = group.entries.filter { entry ->
        if (!beta) entry.build > installedBuild
        else if (entry.build != installedBuild) entry.build > installedBuild
        else {
          val installedSequence = installedName?.takeIf { it.substringBefore("-dev.") == group.name }
            ?.substringAfter("-dev.", "")?.toIntOrNull()
          val sequence = entry.versionName.substringAfter("-dev.", "").toIntOrNull()
          installedSequence == null || sequence == null || sequence > installedSequence
        }
      }
      if (relevant.isEmpty()) null
      else "Phiên bản ${group.name}\n" + relevant.joinToString("\n\n") { it.text }
    }
}
