package com.google.android.accessibility.talkback.gesture

import android.accessibilityservice.AccessibilityService
import com.google.android.accessibility.talkback.TalkBackService
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Spanned
import android.text.style.URLSpan
import android.util.Patterns
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ListView
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.Pipeline
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.calls.AnswerCall
import com.google.android.accessibility.talkback.utils.ClipboardUtils
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils
import com.google.android.accessibility.utils.Filter
import com.google.android.accessibility.utils.Performance.EventId
import com.google.android.accessibility.utils.Role
import java.util.LinkedHashMap
import java.util.function.Consumer
import kotlin.math.roundToInt

object ExtendedGestureActions {

  data class LinkEntry(val label: String, val url: String)

  @JvmStatic
  fun openLink(
    service: AccessibilityService,
    focus: AccessibilityNodeInfoCompat?,
    speak: Consumer<String>,
  ): Boolean {
    val links = extractLinks(focus)
    if (links.isEmpty()) {
      speak.accept(service.getString(R.string.extended_open_link_none))
      return false
    }
    if (links.size == 1) {
      return launchUrl(service, links[0].url, speak)
    }
    val labels = links.map { if (it.label.isNotEmpty() && it.label != it.url) "${it.label}\n${it.url}" else it.url }
    val listView = ListView(service)
    listView.adapter = ArrayAdapter(service, android.R.layout.simple_list_item_1, labels)
    val dialog = AlertDialog.Builder(service)
      .setTitle(R.string.extended_open_link_title)
      .setView(listView)
      .setNegativeButton(android.R.string.cancel, null)
      .create()
    var launched = false
    listView.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
      launched = true
      dialog.dismiss()
      launchUrl(service, links[position].url, speak)
    }
    listView.onItemLongClickListener = AdapterView.OnItemLongClickListener { _, _, position, _ ->
      ClipboardUtils.copyToClipboard(service, links[position].url)
      speak.accept(service.getString(R.string.extended_open_link_copied))
      dialog.dismiss()
      true
    }
    val talkBack = service as? TalkBackService
    talkBack?.cacheFocusForDialog(focus)
    talkBack?.registerDialog(dialog, /* hasEditText= */ false)
    dialog.setOnDismissListener {
      talkBack?.unregisterDialog(dialog)
      if (!launched) {
        talkBack?.restoreFocusOnNextWindow()
      }
    }
    val shown = showOverlayDialog(dialog)
    if (!shown) {
      talkBack?.unregisterDialog(dialog)
    }
    return shown
  }

  @JvmStatic
  fun extractLinks(node: AccessibilityNodeInfoCompat?): List<LinkEntry> {
    if (node == null) return emptyList()
    val found = LinkedHashMap<String, LinkEntry>()
    collectLinksRecursive(node, found, 0)
    return found.values.toList()
  }

  @JvmStatic
  fun extractLinksFromText(text: CharSequence?): List<LinkEntry> {
    if (text.isNullOrBlank()) return emptyList()
    val found = LinkedHashMap<String, LinkEntry>()
    collectLinksFromCharSequence(text, found)
    return found.values.toList()
  }

  private fun collectLinksRecursive(
    node: AccessibilityNodeInfoCompat,
    out: LinkedHashMap<String, LinkEntry>,
    depth: Int,
  ) {
    if (depth > 8 || out.size >= 40) return
    collectLinksFromCharSequence(node.text, out)
    collectLinksFromCharSequence(node.contentDescription, out)
    for (i in 0 until node.childCount) {
      val child = node.getChild(i) ?: continue
      collectLinksRecursive(child, out, depth + 1)
    }
  }

  private fun collectLinksFromCharSequence(
    source: CharSequence?,
    out: LinkedHashMap<String, LinkEntry>,
  ) {
    if (source.isNullOrBlank()) return
    if (source is Spanned) {
      val spans = source.getSpans(0, source.length, URLSpan::class.java)
      for (span in spans) {
        val rawUrl = span.url?.trim().orEmpty()
        if (rawUrl.isEmpty()) continue
        val start = source.getSpanStart(span).coerceAtLeast(0)
        val end = source.getSpanEnd(span).coerceAtMost(source.length)
        val label = if (end > start) source.subSequence(start, end).toString().trim() else rawUrl
        val normalized = normalizeUrl(rawUrl)
        if (!out.containsKey(normalized)) {
          out[normalized] = LinkEntry(label, normalized)
        }
      }
    }
    val matcher = Patterns.WEB_URL.matcher(source)
    while (matcher.find()) {
      val raw = matcher.group()?.trim()?.trimEnd('.', ',', ';', ')', ']', '}') ?: continue
      if (raw.length < 4) continue
      val normalized = normalizeUrl(raw)
      if (!out.containsKey(normalized)) {
        out[normalized] = LinkEntry(raw, normalized)
      }
    }
  }

  private fun normalizeUrl(raw: String): String {
    if (raw.contains("://") || raw.startsWith("mailto:") || raw.startsWith("tel:")) {
      return raw
    }
    return "https://$raw"
  }

  private fun launchUrl(
    service: AccessibilityService,
    url: String,
    speak: Consumer<String>,
  ): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
      service.startActivity(intent)
      true
    } catch (e: ActivityNotFoundException) {
      speak.accept(service.getString(R.string.extended_open_link_failed))
      false
    } catch (e: SecurityException) {
      speak.accept(service.getString(R.string.extended_open_link_failed))
      false
    }
  }

  @JvmStatic
  fun directSwipe(service: AccessibilityService, direction: Int): Boolean {
    val metrics = service.resources.displayMetrics
    val screen = Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    val line = PdfViewSwipe.swipeLine(screen, screen, direction) ?: return false
    return PdfViewSwipe.send(service, line)
  }

  @JvmStatic
  fun adjustSlider(
    service: AccessibilityService,
    focus: AccessibilityNodeInfoCompat?,
    increase: Boolean,
    pipeline: Pipeline.FeedbackReturner,
    eventId: EventId?,
    speak: Consumer<String>,
  ): Boolean {
    val filter = object : Filter<AccessibilityNodeInfoCompat>() {
      override fun accept(node: AccessibilityNodeInfoCompat?): Boolean =
        node != null && node.isVisibleToUser && Role.getRole(node) == Role.ROLE_SEEK_CONTROL
    }
    var slider = AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(focus, filter)
    if (slider == null) {
      val root = service.rootInActiveWindow?.let(AccessibilityNodeInfoCompat::wrap)
      if (root != null) {
        slider = AccessibilityNodeInfoUtils.searchFromBfs(root, filter)
      }
    }
    if (slider == null) {
      speak.accept(service.getString(R.string.extended_slider_none))
      return false
    }
    val actionId =
      if (increase) AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD
      else AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD
    return pipeline.returnFeedback(eventId, Feedback.nodeAction(slider, actionId))
  }

  @JvmStatic
  fun splitScreen(pipeline: Pipeline.FeedbackReturner, eventId: EventId?): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
    return pipeline.returnFeedback(
      eventId,
      Feedback.systemAction(AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN),
    )
  }

  @JvmStatic
  fun endCall(
    service: AccessibilityService,
    callState: Int,
    speak: Consumer<String>,
  ): Boolean {
    return when (AnswerCall.end(service, callState)) {
      AnswerCall.Result.ANSWERED -> {
        speak.accept(service.getString(R.string.extended_end_call_done))
        true
      }
      AnswerCall.Result.NO_CALL -> {
        speak.accept(service.getString(R.string.extended_end_call_none))
        false
      }
      AnswerCall.Result.PERMISSION_REQUESTED -> {
        speak.accept(service.getString(R.string.answer_call_permission))
        false
      }
      AnswerCall.Result.FAILED -> false
    }
  }

  @JvmStatic
  fun speakNetworkInfo(service: AccessibilityService, speak: Consumer<String>): Boolean {
    val cm = service.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val active = cm?.activeNetwork
    val caps = active?.let { cm.getNetworkCapabilities(it) }
    if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
      speak.accept(service.getString(R.string.extended_network_offline))
      return true
    }
    val base = when {
      caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
        service.getString(R.string.extended_network_wifi)
      caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
        service.getString(R.string.extended_network_cellular)
      caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
        service.getString(R.string.extended_network_ethernet)
      else -> service.getString(R.string.extended_network_other)
    }
    val message = if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
      "$base, ${service.getString(R.string.extended_network_vpn)}"
    } else {
      base
    }
    speak.accept(message)
    return true
  }

  @JvmStatic
  fun speakLighting(service: AccessibilityService, speak: Consumer<String>): Boolean {
    val sensorManager = service.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    val sensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
    if (sensorManager == null || sensor == null) {
      speak.accept(service.getString(R.string.extended_lighting_unavailable))
      return false
    }
    val handler = Handler(Looper.getMainLooper())
    var finished = false
    lateinit var listener: SensorEventListener
    val timeout = Runnable {
      if (!finished) {
        finished = true
        sensorManager.unregisterListener(listener)
        speak.accept(service.getString(R.string.extended_lighting_unavailable))
      }
    }
    listener = object : SensorEventListener {
      override fun onSensorChanged(event: SensorEvent) {
        if (finished) return
        finished = true
        handler.removeCallbacks(timeout)
        sensorManager.unregisterListener(this)
        val lux = event.values.firstOrNull()?.roundToInt()?.coerceAtLeast(0) ?: 0
        val resId = when {
          lux < 10 -> R.string.extended_lighting_dark
          lux < 80 -> R.string.extended_lighting_dim
          lux < 400 -> R.string.extended_lighting_normal
          else -> R.string.extended_lighting_bright
        }
        speak.accept(service.getString(resId, lux))
      }

      override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }
    sensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
    handler.postDelayed(timeout, 1200L)
    return true
  }

  internal fun showOverlayDialog(dialog: AlertDialog): Boolean {
    dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    return try {
      dialog.show()
      true
    } catch (e: WindowManager.BadTokenException) {
      false
    }
  }
}
