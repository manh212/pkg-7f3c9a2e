package com.google.android.accessibility.talkback.status

import android.content.Context
import android.location.Location
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RememberedLocationTest {
  private val context: Context get() = RuntimeEnvironment.getApplication()
  private val now = 1_800_000_000_000L

  @Before fun clear() {
    context.getSharedPreferences(RememberedLocation.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    File(context.filesDir, RememberedLocation.FILE_NAME).delete()
  }

  private fun fix(lat: Double, lon: Double, time: Long) = Location("gps").apply {
    latitude = lat
    longitude = lon
    this.time = time
  }

  @Test fun aSavedUserPositionSurvivesTheOldFifteenMinuteExpiry() {
    val stored = RememberedLocation.remember(context, fix(10.7, 106.6, now - 86_400_000L), now)!!
    assertFalse(stored.recent(now))
    assertEquals(stored, RememberedLocation.read(context, now))
    assertEquals(stored, RememberedLocation.read(context, now + 7 * 86_400_000L))
  }

  @Test fun movingUpdatesTheUserPositionAndClearsThePreviousPlaceLabel() {
    RememberedLocation.remember(context, fix(10.7, 106.6, now - 60_000L), now)
    val prefs = context.getSharedPreferences(RememberedLocation.PREFS, Context.MODE_PRIVATE)
    prefs.edit().putString("w_last_gps_lat", "10.7").putString("w_last_gps_lon", "106.6")
      .putLong("w_last_gps_ts", now - 60_000L).putLong("w_last_gps_sample_ts", now - 60_000L)
      .putString("w_last_gps_place", "Old place").commit()
    RememberedLocation.remember(context, fix(21.0, 105.8, now), now)
    val stored = RememberedLocation.read(context, now)!!
    assertEquals(21.0, stored.latitude, 0.0)
    assertEquals("", stored.label)
    assertTrue(stored.recent(now))
  }

  @Test fun invalidAndOlderFixesCannotOverwriteTheLastValidUserPosition() {
    val stored = RememberedLocation.remember(context, fix(10.7, 106.6, now), now)
    assertEquals(stored, RememberedLocation.remember(context, fix(21.0, 105.8, now - 1000), now))
    assertNull(RememberedLocation.remember(context, fix(Double.NaN, 106.6, now), now))
    assertNull(RememberedLocation.remember(context, fix(10.7, 181.0, now), now))
    assertNull(RememberedLocation.remember(context, fix(10.7, 106.6, now + 1000), now))
    assertEquals(stored, RememberedLocation.read(context, now))
  }

  @Test fun unverifiedLegacyTimeIsSavedOnlyAndCannotBlockANewerMeasurement() {
    val prefs = context.getSharedPreferences(RememberedLocation.PREFS, Context.MODE_PRIVATE)
    prefs.edit().putLong("w_last_gps_ts", now).putString("w_last_gps_lat", "21.0")
      .putString("w_last_gps_lon", "105.8").putString("w_last_gps_place", "Old").commit()
    assertFalse(RememberedLocation.read(context, now)!!.recent(now))
    val verified = RememberedLocation.remember(context, fix(10.7, 106.6, now - 5000), now)!!
    assertTrue(verified.recent(now))
    assertEquals(now - 5000, verified.timestamp)
    assertEquals("", verified.label)
    assertEquals(verified, RememberedLocation.read(context, now))
  }

  @Test fun retainLabelOnlyAtIdenticalCoordinatesAndRejectLateFixes() {
    RememberedLocation.remember(context, fix(10.7, 106.6, now - 3000), now)
    val prefs = context.getSharedPreferences(RememberedLocation.PREFS, Context.MODE_PRIVATE)
    prefs.edit().putString("w_last_gps_lat", "10.7").putString("w_last_gps_lon", "106.6")
      .putLong("w_last_gps_ts", now - 3000).putLong("w_last_gps_sample_ts", now - 3000)
      .putString("w_last_gps_place", "Place").commit()
    val same = RememberedLocation.remember(context, fix(10.7, 106.6, now - 2000), now)!!
    assertEquals("Place", same.label)
    assertEquals(same, RememberedLocation.remember(context, fix(11.0, 107.0, now - 2000), now))
    val moved = RememberedLocation.remember(context, fix(10.7001, 106.6, now), now)!!
    assertEquals("", moved.label)
    assertTrue(moved.recent(now + 60_000))
    assertFalse(moved.recent(now + 60_001))
  }

  @Test fun rememberDoesNotClobberLauncherWeatherPrefs() {
    val prefs = context.getSharedPreferences(RememberedLocation.PREFS, Context.MODE_PRIVATE)
    prefs.edit().putString("w_weather_summary", "Thời tiết Hà Nội: 25°C")
      .putLong("w_weather_ts", now).commit()
    val stored = RememberedLocation.remember(context, fix(21.0285, 105.8542, now), now)!!
    assertEquals("Thời tiết Hà Nội: 25°C", prefs.getString("w_weather_summary", ""))
    assertEquals(now, prefs.getLong("w_weather_ts", 0L))
    assertFalse(prefs.contains("w_last_gps_lat"))
    assertEquals(stored, RememberedLocation.read(context, now))
  }
}
