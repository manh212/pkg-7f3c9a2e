package com.google.android.accessibility.talkback.actor.voicecommands

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.concurrent.atomic.AtomicBoolean

class VoiceCommandCompletion @JvmOverloads constructor(
  private val callback: Consumer<Boolean>,
  private val active: BooleanSupplier,
  private val main: Handler = Handler(Looper.getMainLooper()),
  val requireSearchResults: Boolean = false,
) {
  private val completed = AtomicBoolean(false)
  @Volatile private var check: Runnable? = null

  val isPending: Boolean get() = !completed.get() && active.asBoolean

  fun finish(success: Boolean) {
    if (!completed.compareAndSet(false, true)) return
    check?.let(main::removeCallbacks)
    check = null
    val deliver = Runnable { callback.accept(success && active.asBoolean) }
    if (Looper.myLooper() == main.looper) deliver.run() else main.post(deliver)
  }

  fun await(condition: BooleanSupplier) {
    if (completed.get()) return
    check?.let(main::removeCallbacks)
    val deadline = SystemClock.uptimeMillis() + 8000L
    val poll = object : Runnable {
      override fun run() {
        if (completed.get()) return
        when {
          !active.asBoolean -> finish(false)
          runCatching { condition.asBoolean }.getOrDefault(false) -> finish(true)
          SystemClock.uptimeMillis() >= deadline -> finish(false)
          else -> main.postDelayed(this, 120L)
        }
      }
    }
    check = poll
    main.post(poll)
  }
}
