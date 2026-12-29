package com.google.android.accessibility.talkback.status

import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import androidx.core.os.UserManagerCompat
import java.io.File
import org.json.JSONObject

internal object RememberedLocation {
  const val PREFS = "meridian_launcher"
  const val FILE_NAME = "meridian_shared_location.json"
  private val lock = Any()

  data class Fix(
    val latitude: Double,
    val longitude: Double,
    val label: String,
    val timestamp: Long,
    val verifiedSample: Boolean,
  ) {
    fun valid(now: Long): Boolean = latitude.isFinite() && longitude.isFinite() &&
      latitude in -90.0..90.0 && longitude in -180.0..180.0 && timestamp > 0 && timestamp <= now
    fun recent(now: Long): Boolean = verifiedSample && valid(now) && now - timestamp <= 60_000L
  }

  fun read(context: Context, now: Long = System.currentTimeMillis()): Fix? {
    if (!UserManagerCompat.isUserUnlocked(context)) return null
    return synchronized(lock) {
      val fromFile = readFile(context, now)
      val fromPrefs = readLegacyPrefs(context, now)
      chooseBest(fromFile, fromPrefs)
    }
  }

  private fun chooseBest(primary: Fix?, secondary: Fix?): Fix? {
    if (primary == null) return secondary
    if (secondary == null) return primary
    val winner = when {
      primary.verifiedSample != secondary.verifiedSample -> if (primary.verifiedSample) primary else secondary
      primary.timestamp >= secondary.timestamp -> primary
      else -> secondary
    }
    val other = if (winner === primary) secondary else primary
    if (winner.label.isBlank() && other.label.isNotBlank() &&
      winner.latitude == other.latitude && winner.longitude == other.longitude) {
      return winner.copy(label = other.label)
    }
    return winner
  }

  private fun readFile(context: Context, now: Long): Fix? {
    val file = File(context.filesDir, FILE_NAME)
    if (!file.isFile) return null
    return runCatching {
      val json = JSONObject(file.readText(Charsets.UTF_8))
      val timestamp = json.optLong("ts", 0L)
      val sampleTs = json.optLong("sample_ts", 0L)
      val fix = Fix(
        json.optDouble("lat", Double.NaN),
        json.optDouble("lon", Double.NaN),
        json.optString("place", "").trim(),
        timestamp,
        verifiedSample = sampleTs == timestamp && timestamp > 0L,
      )
      fix.takeIf { it.valid(now) }
    }.getOrNull()
  }

  @Suppress("DEPRECATION")
  private fun readLegacyPrefs(context: Context, now: Long): Fix? {
    val prefs = runCatching {
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE or Context.MODE_MULTI_PROCESS)
    }.getOrNull() ?: return null
    return read(prefs, now)
  }

  private fun read(prefs: SharedPreferences, now: Long): Fix? {
    val timestamp = prefs.getLong("w_last_gps_ts", 0L)
    val fix = Fix(
      prefs.getString("w_last_gps_lat", null)?.toDoubleOrNull() ?: return null,
      prefs.getString("w_last_gps_lon", null)?.toDoubleOrNull() ?: return null,
      prefs.getString("w_last_gps_place", null).orEmpty().trim(),
      timestamp,
      verifiedSample = prefs.getLong("w_last_gps_sample_ts", 0L) == timestamp && timestamp > 0L,
    )
    return fix.takeIf { it.valid(now) }
  }

  private fun writeFile(context: Context, fix: Fix) {
    val target = File(context.filesDir, FILE_NAME)
    val temp = File(context.filesDir, "$FILE_NAME.tmp")
    val payload = JSONObject()
      .put("lat", fix.latitude)
      .put("lon", fix.longitude)
      .put("place", fix.label)
      .put("ts", fix.timestamp)
      .put("sample_ts", if (fix.verifiedSample) fix.timestamp else 0L)
      .toString()
    runCatching {
      temp.writeText(payload, Charsets.UTF_8)
      if (!temp.renameTo(target)) {
        target.writeText(payload, Charsets.UTF_8)
        temp.delete()
      }
    }
  }

  fun remember(context: Context, location: Location, now: Long = System.currentTimeMillis()): Fix? {
    val timestamp = location.time.takeIf { it in 1..now } ?: return null
    val candidate = Fix(location.latitude, location.longitude, "", timestamp, verifiedSample = true)
    if (!candidate.valid(now)) return null
    if (!UserManagerCompat.isUserUnlocked(context)) return null
    return synchronized(lock) {
      val previous = chooseBest(readFile(context, now), readLegacyPrefs(context, now))
      if (previous?.verifiedSample == true && previous.timestamp >= timestamp) return previous
      val retainedLabel = if (previous != null &&
        previous.latitude == candidate.latitude && previous.longitude == candidate.longitude) {
        previous.label
      } else {
        ""
      }
      val stored = candidate.copy(label = retainedLabel)
      writeFile(context, stored)
      stored
    }
  }
}
