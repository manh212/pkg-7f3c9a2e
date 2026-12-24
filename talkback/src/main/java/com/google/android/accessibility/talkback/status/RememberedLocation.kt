package com.google.android.accessibility.talkback.status

import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import androidx.core.os.UserManagerCompat

internal object RememberedLocation {
  const val PREFS = "meridian_launcher"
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
    val prefs = runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }.getOrNull() ?: return null
    return synchronized(prefs) { read(prefs, now) }
  }

  private fun read(prefs: SharedPreferences, now: Long): Fix? {
    val timestamp = prefs.getLong("w_last_gps_ts", 0L)
    val fix = Fix(
      prefs.getString("w_last_gps_lat", null)?.toDoubleOrNull() ?: return null,
      prefs.getString("w_last_gps_lon", null)?.toDoubleOrNull() ?: return null,
      prefs.getString("w_last_gps_place", null).orEmpty(),
      timestamp,
      verifiedSample = prefs.getLong("w_last_gps_sample_ts", 0L) == timestamp,
    )
    return fix.takeIf { it.valid(now) }
  }

  fun remember(context: Context, location: Location, now: Long = System.currentTimeMillis()): Fix? {
    val timestamp = location.time.takeIf { it in 1..now } ?: return null
    val fix = Fix(location.latitude, location.longitude, "", timestamp, verifiedSample = true)
    if (!fix.valid(now)) return null
    if (!UserManagerCompat.isUserUnlocked(context)) return null
    val prefs = runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }.getOrNull() ?: return null
    return synchronized(prefs) {
      val previous = read(prefs, now)
      if (previous?.verifiedSample == true && previous.timestamp >= timestamp) return previous
      val edit = prefs.edit().putString("w_last_gps_lat", fix.latitude.toString())
        .putString("w_last_gps_lon", fix.longitude.toString()).putLong("w_last_gps_ts", timestamp)
        .putLong("w_last_gps_sample_ts", timestamp)
      if (previous == null || previous.latitude != fix.latitude || previous.longitude != fix.longitude) {
        edit.remove("w_last_gps_place")
      }
      edit.apply()
      read(prefs, now)
    }
  }
}
