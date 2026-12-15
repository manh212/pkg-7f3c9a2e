package com.aistudio.mediatool.ui.screens

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

fun interface MeridianRoomTouch {
    fun request(view: View, enable: Boolean): Boolean

    companion object {
        var host: MeridianRoomTouch? = null
    }
}

@Composable
internal fun BindRoomGestures(enabled: Boolean, onChange: (Boolean) -> Unit) {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val changed = rememberUpdatedState(onChange)
    DisposableEffect(view, lifecycle, enabled) {
        if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            changed.value(false)
            return@DisposableEffect onDispose {}
        }
        val handler = Handler(Looper.getMainLooper())
        var attached = view.isAttachedToWindow
        var last: MeridianRoomTouch? = null
        var observer: ViewTreeObserver? = null
        fun release() {
            val owner = last
            last = null
            runCatching { owner?.request(view, false) }
            changed.value(false)
        }
        val check = object : Runnable {
            override fun run() {
                handler.removeCallbacks(this)
                if (!attached || !view.hasWindowFocus() ||
                    !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                ) {
                    release()
                    return
                }
                val owner = MeridianRoomTouch.host
                if (last !== owner) release()
                last = owner
                val active = runCatching { owner?.request(view, true) == true }.getOrDefault(false)
                if (active) changed.value(true) else release()
                handler.postDelayed(this, if (active) 1000L else 400L)
            }
        }
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { check.run() }
        val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> check.run() }
        fun unsubscribe() {
            handler.removeCallbacks(check)
            observer?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focus)
            observer = null
            release()
        }
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                attached = true
                observer = v.viewTreeObserver
                observer?.addOnWindowFocusChangeListener(focus)
                check.run()
            }
            override fun onViewDetachedFromWindow(v: View) {
                attached = false
                unsubscribe()
            }
        }
        val monitor = LifecycleEventObserver { _, _ -> check.run() }
        view.addOnAttachStateChangeListener(attachment)
        view.addOnLayoutChangeListener(layout)
        if (attached) attachment.onViewAttachedToWindow(view)
        lifecycle.addObserver(monitor)
        onDispose {
            lifecycle.removeObserver(monitor)
            view.removeOnLayoutChangeListener(layout)
            view.removeOnAttachStateChangeListener(attachment)
            unsubscribe()
        }
    }
}
