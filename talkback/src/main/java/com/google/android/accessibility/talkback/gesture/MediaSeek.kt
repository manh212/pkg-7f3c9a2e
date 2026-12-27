package com.google.android.accessibility.talkback.gesture

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import com.google.android.accessibility.talkback.notificationlist.NotificationListService
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Moves the playing media back or forward.
 *
 * The playing app's media session is used when Meridian may see it, which it may while its
 * notification access is on: the position moves [STEP_MS] if the app can seek, or the app's own
 * rewind or fast forward runs. Otherwise the rewind or fast forward media key is sent.
 */
object MediaSeek {

  private const val TAG = "MediaSeek"

  /** How far a step moves the position. */
  const val STEP_MS = 10_000L

  /** Moves the playing media [STEP_MS] forward, or back if not [forward]. */
  @JvmStatic
  fun seek(context: Context, forward: Boolean): Boolean {
    val controller = activeController(context)
    if (controller != null && seek(controller, forward)) {
      return true
    }
    val audioManager = context.getSystemService(AudioManager::class.java) ?: return false
    val keyCode =
      if (forward) KeyEvent.KEYCODE_MEDIA_FAST_FORWARD else KeyEvent.KEYCODE_MEDIA_REWIND
    audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
    audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    return true
  }

  /**
   * Toggles play/pause directly on the active media session (works even when the media app is in
   * the background). Returns false when no active media session is accessible so callers can fall
   * back to system media/headset-hook actions.
   */
  @JvmStatic
  fun togglePlayPause(context: Context): Boolean {
    val controller = playPauseController(context) ?: return false
    return togglePlayPause(controller)
  }

  internal fun togglePlayPause(controller: MediaController): Boolean {
    val state = try {
      controller.playbackState
    } catch (_: RuntimeException) {
      return false
    } ?: return false
    val toggle = playbackToggle(state.state, state.actions) ?: return false
    return try {
      when (toggle) {
        PlaybackToggle.PAUSE -> {
          controller.transportControls.pause()
          true
        }
        PlaybackToggle.PLAY -> {
          controller.transportControls.play()
          true
        }
        PlaybackToggle.MEDIA_KEY -> {
          val down = controller.dispatchMediaButtonEvent(
            KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
          )
          val up = controller.dispatchMediaButtonEvent(
            KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
          )
          down || up
        }
      }
    } catch (_: RuntimeException) {
      LogUtils.w(TAG, "Media toggle dispatch outcome unknown")
      true
    }
  }

  internal enum class PlaybackToggle { PLAY, PAUSE, MEDIA_KEY }

  internal fun playbackToggle(state: Int, actions: Long): PlaybackToggle? =
    when (state) {
      PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING ->
        if (actions and (PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE) != 0L) {
          PlaybackToggle.PAUSE
        } else {
          PlaybackToggle.MEDIA_KEY
        }
      PlaybackState.STATE_PAUSED ->
        if (actions and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE) != 0L) {
          PlaybackToggle.PLAY
        } else {
          PlaybackToggle.MEDIA_KEY
        }
      else -> null
    }

  private fun playPauseController(context: Context): MediaController? {
    val manager = context.getSystemService(MediaSessionManager::class.java) ?: return null
    return try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        manager.mediaKeyEventSession?.let { MediaController(context, it) }
      } else {
        val sessions = manager.getActiveSessions(
          ComponentName(context, NotificationListService::class.java)
        )
        selectUnambiguousPlaybackIndex(sessions.map { it.playbackState?.state })
          ?.let { sessions[it] }
      }
    } catch (_: RuntimeException) {
      null
    }
  }

  internal fun selectUnambiguousPlaybackIndex(states: List<Int?>): Int? {
    val playing = states.indices.filter {
      states[it] == PlaybackState.STATE_PLAYING || states[it] == PlaybackState.STATE_BUFFERING
    }
    if (playing.isNotEmpty()) return playing.singleOrNull()
    return if (states.singleOrNull() == PlaybackState.STATE_PAUSED) 0 else null
  }

  /** Skips to the next or previous media item via active session if accessible, else media key. */
  @JvmStatic
  fun skip(context: Context, next: Boolean): Boolean {
    val controller = activeController(context)
    if (controller != null && skip(controller, next)) {
      return true
    }
    val audioManager = context.getSystemService(AudioManager::class.java) ?: return false
    val keyCode = if (next) KeyEvent.KEYCODE_MEDIA_NEXT else KeyEvent.KEYCODE_MEDIA_PREVIOUS
    audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
    audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    return true
  }

  private fun skip(controller: MediaController, next: Boolean): Boolean {
    val actions = controller.playbackState?.actions ?: 0L
    if (next && actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L) {
      controller.transportControls.skipToNext()
      return true
    }
    if (!next && actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L) {
      controller.transportControls.skipToPrevious()
      return true
    }
    return false
  }

  private fun seek(controller: MediaController, forward: Boolean): Boolean {
    val state = controller.playbackState ?: return false
    val actions = state.actions
    if (actions and PlaybackState.ACTION_SEEK_TO != 0L && state.position >= 0) {
      val duration =
        controller.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 }
      val target =
        newPosition(
          currentPosition(state, SystemClock.elapsedRealtime()),
          if (forward) STEP_MS else -STEP_MS,
          duration,
        )
      controller.transportControls.seekTo(target)
      return true
    }
    if (forward && actions and PlaybackState.ACTION_FAST_FORWARD != 0L) {
      controller.transportControls.fastForward()
      return true
    }
    if (!forward && actions and PlaybackState.ACTION_REWIND != 0L) {
      controller.transportControls.rewind()
      return true
    }
    return false
  }

  /** The position at [now], in [SystemClock.elapsedRealtime] terms, of media in [state]. */
  internal fun currentPosition(state: PlaybackState, now: Long): Long {
    if (state.state != PlaybackState.STATE_PLAYING || state.lastPositionUpdateTime <= 0) {
      return state.position
    }
    val elapsed = (now - state.lastPositionUpdateTime).coerceAtLeast(0)
    return state.position + (elapsed * state.playbackSpeed).toLong()
  }

  /** [position] moved by [step], kept within the media, of [duration] if known. */
  internal fun newPosition(position: Long, step: Long, duration: Long?): Long {
    val moved = (position + step).coerceAtLeast(0)
    return if (duration == null) moved else moved.coerceAtMost(duration)
  }

  /** The session of the app playing media, or the most recent one, if Meridian may see them. */
  private fun activeController(context: Context): MediaController? {
    val manager = context.getSystemService(MediaSessionManager::class.java) ?: return null
    val sessions =
      try {
        manager.getActiveSessions(ComponentName(context, NotificationListService::class.java))
      } catch (e: SecurityException) {
        // Notification access is off.
        LogUtils.d(TAG, "No access to media sessions")
        return null
      }
    return sessions.firstOrNull {
      val st = it.playbackState?.state
      st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING
    }
      ?: sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PAUSED }
      ?: sessions.firstOrNull()
  }
}
