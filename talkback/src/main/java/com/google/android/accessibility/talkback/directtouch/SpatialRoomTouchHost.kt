package com.google.android.accessibility.talkback.directtouch

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.view.Display
import android.view.View
import android.view.accessibility.AccessibilityWindowInfo
import com.aistudio.mediatool.MeridianSpatialActivity
import com.aistudio.mediatool.ui.screens.MeridianRoomTouch
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.FeatureSupport
import java.lang.ref.WeakReference

internal class SpatialRoomTouchHost(
  private val service: TalkBackService,
  private val permitted: () -> Boolean,
  private val publish: (Region) -> Boolean,
) : MeridianRoomTouch {
  private var requested: WeakReference<View>? = null
  private var ordinary = Region()
  private var room = Region()

  fun setOrdinary(region: Region) {
    ordinary = Region(region)
    if (room.isEmpty) publish(ordinary) else refresh()
  }

  fun release() {
    requested = null
    if (room.isEmpty) return
    room = Region()
    runCatching {
      publish(if (permitted() && !service.isYieldingToOtherScreenReader) ordinary else Region())
    }
  }

  fun close() {
    if (MeridianRoomTouch.host === this) MeridianRoomTouch.host = null
    ordinary = Region()
    release()
  }

  override fun request(view: View, enable: Boolean): Boolean {
    if (Looper.myLooper() !== Looper.getMainLooper()) return false
    if (!enable) {
      if (requested?.get() === view) release()
      return false
    }
    if (MeridianRoomTouch.host !== this) return false
    val next = runCatching { editorRegion(view) }.getOrNull()
    if (next == null || next.isEmpty) {
      if (requested?.get() === view) release()
      return false
    }
    requested = WeakReference(view)
    return apply(next)
  }

  fun refresh() {
    if (room.isEmpty) return
    val view = requested?.get()
    if (view == null) release() else request(view, true)
  }

  private fun apply(next: Region): Boolean {
    val combined = Region(ordinary)
    combined.op(next, Region.Op.UNION)
    room = next
    val bounds = next.bounds
    val sent = runCatching {
      publish(combined) &&
        service.isInDirectTouchRegion(bounds.centerX().toFloat(), bounds.centerY().toFloat())
    }.getOrDefault(false)
    if (!sent) release()
    return sent
  }

  private fun editorRegion(view: View): Region? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !FeatureSupport.supportPassthrough() ||
        !permitted() || !TalkBackService.isServiceActive() ||
        TalkBackService.getInstance() !== service || service.isYieldingToOtherScreenReader ||
        service.isTouchExplorationFlagSet() != true ||
        !view.isAttachedToWindow || !view.hasWindowFocus() || !view.isShown ||
        view.display?.displayId != Display.DEFAULT_DISPLAY || view.display?.state != Display.STATE_ON ||
        service.getSystemService(PowerManager::class.java)?.isInteractive != true ||
        service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return null
    val owner = editorOwner(view.context) ?: return null
    if (owner.isFinishing || owner.isDestroyed ||
        owner.application !== service.application ||
        view.windowToken == null || view.windowToken == owner.window.decorView.windowToken) return null
    val root = view.rootView
    val id = root.createAccessibilityNodeInfo()?.windowId ?: return null
    if (id < 0) return null
    val bounds = Rect()
    if (!view.getLocalVisibleRect(bounds) || bounds.isEmpty) return null
    val origin = IntArray(2)
    view.getLocationOnScreen(origin)
    bounds.offset(origin[0], origin[1])
    val windows = service.windows.orEmpty()
    val editor = windows.firstOrNull {
      it.id == id && it.isFocused && it.type == AccessibilityWindowInfo.TYPE_APPLICATION
    } ?: return null
    val region = Region()
    editor.getRegionInScreen(region)
    region.op(bounds, Region.Op.INTERSECT)
    val above = Region()
    for (candidate in windows) {
      if (candidate.id == id) continue
      if (candidate.layer > editor.layer ||
          candidate.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
        candidate.getRegionInScreen(above)
        region.op(above, Region.Op.DIFFERENCE)
      }
    }
    return region.takeUnless { it.isEmpty }
  }

  private fun editorOwner(context: Context): MeridianSpatialActivity? {
    var current = context
    repeat(12) {
      val candidate = current
      if (candidate is Activity) return candidate as? MeridianSpatialActivity
      current = (candidate as? ContextWrapper)?.baseContext ?: return null
    }
    return null
  }
}
