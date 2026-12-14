package com.google.android.accessibility.talkback.taskassistant

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.Keep
import com.google.android.accessibility.talkback.status.CurrentLocationReader
import com.google.android.accessibility.talkback.status.LocationAddressResolver
import com.google.android.accessibility.talkback.status.RememberedLocation
import java.util.Locale
import java.util.concurrent.Executors
import java.util.function.Consumer
import org.json.JSONObject

@Keep
object AssistantLocations {
  private val main = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor { Thread(it, "assistant-location").apply { isDaemon = true } }
  private val lookups = Executors.newFixedThreadPool(3) { Thread(it, "assistant-geocode").apply { isDaemon = true } }
  private var reader: CurrentLocationReader? = null
  @Volatile private var generation = 0L

  @JvmStatic fun cancel() {
    generation++
    reader?.cancel()
    reader = null
  }

  private fun allowed(context: Context): Boolean = AssistantAvailability.available(context) &&
    context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true &&
    context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != true

  @JvmStatic fun resolve(context: Context, address: Boolean, done: Consumer<String>) {
    cancel()
    val token = generation
    if (!allowed(context)) { done.accept("{\"blocked\":true}"); return }
    val cached = RememberedLocation.read(context)
    val manager = context.getSystemService(LocationManager::class.java)
    val permission = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
      context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val enabled = permission && manager != null && runCatching {
      if (Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled
      else manager.isProviderEnabled(LocationManager.GPS_PROVIDER) || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }.getOrDefault(false)
    var settled = false
    fun deliver(fix: RememberedLocation.Fix?, saved: Boolean, value: String = "") {
      if (token != generation || settled) return
      settled = true
      reader?.cancel()
      reader = null
      if (!allowed(context)) { done.accept("{\"blocked\":true}"); return }
      if (fix == null) { done.accept(""); return }
      done.accept(JSONObject().put("lat", fix.latitude).put("lon", fix.longitude)
        .put("label", fix.label.ifBlank { if (saved) "vị trí đã lưu" else "vị trí hiện tại" })
        .put("timestamp", fix.timestamp).put("verifiedSample", fix.verifiedSample)
        .put("saved", saved || !fix.recent(System.currentTimeMillis())).put("address", value).toString())
    }
    fun complete(fix: RememberedLocation.Fix?, saved: Boolean) {
      if (token != generation || settled) return
      reader?.cancel()
      reader = null
      if (fix == null || !address) { deliver(fix, saved); return }
      worker.execute {
        if (token != generation) return@execute
        val value = runCatching { LocationAddressResolver(context.applicationContext, lookups)
          .resolve(fix.latitude, fix.longitude, Locale("vi", "VN")) }.getOrDefault("")
        val spoken = if (value.isNotBlank() &&
          context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) "Vị trí gần đúng: $value" else value
        main.post { deliver(fix, saved, spoken) }
      }
      main.postDelayed({ deliver(fix, saved) }, 7_000L)
    }
    if (!enabled || cached?.recent(System.currentTimeMillis()) == true) {
      complete(cached, !enabled || cached?.recent(System.currentTimeMillis()) != true)
      return
    }
    val request = CurrentLocationReader(context.applicationContext,
      Consumer { complete(cached, true) }, Consumer { fix ->
        val resolved = RememberedLocation.remember(context, fix) ?: cached
        complete(resolved, resolved?.recent(System.currentTimeMillis()) != true)
      })
    reader = request
    request.read()
  }
}
