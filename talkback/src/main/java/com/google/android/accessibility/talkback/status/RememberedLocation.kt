package com.google.android.accessibility.talkback.status

import android.content.Context
import android.location.Location
import kotlin.math.abs

internal object RememberedLocation {
  const val PREFS = "meridian_launcher"
  data class Fix(val latitude: Double, val longitude: Double, val label: String, val timestamp: Long) {
    fun valid(now: Long): Boolean = latitude.isFinite() && longitude.isFinite() &&
      latitude in -90.0..90.0 && longitude in -180.0..180.0 && timestamp > 0 && timestamp <= now
    fun recent(now: Long): Boolean = valid(now) && now - timestamp <= 60_000L
    fun near(other: Fix): Boolean = abs(latitude - other.latitude) <= 0.001 && abs(longitude - other.longitude) <= 0.001
  }

  fun read(context: Context, now: Long = System.currentTimeMillis()): Fix? {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val fix = Fix(prefs.getString("w_last_gps_lat", null)?.toDoubleOrNull() ?: return null,
      prefs.getString("w_last_gps_lon", null)?.toDoubleOrNull() ?: return null,
      prefs.getString("w_last_gps_place", null).orEmpty(), prefs.getLong("w_last_gps_ts", 0L))
    return fix.takeIf { it.valid(now) }
  }

  fun remember(context: Context, location: Location, now: Long = System.currentTimeMillis()): Fix? {
    val timestamp = location.time.takeIf { it in 1..now } ?: return null
    val fix = Fix(location.latitude, location.longitude, "", timestamp)
    if (!fix.valid(now)) return null
    val previous = read(context, now)
    if (previous != null && previous.timestamp > timestamp) return previous
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val edit = prefs.edit().putString("w_last_gps_lat", fix.latitude.toString())
      .putString("w_last_gps_lon", fix.longitude.toString()).putLong("w_last_gps_ts", timestamp)
    if (previous == null || !previous.near(fix)) edit.remove("w_last_gps_place")
    edit.apply()
    return read(context, now)
  }
}
