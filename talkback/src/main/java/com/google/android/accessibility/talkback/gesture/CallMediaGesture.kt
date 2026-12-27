package com.google.android.accessibility.talkback.gesture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import java.util.function.BooleanSupplier
import java.util.function.IntSupplier

object CallMediaGesture {
  internal enum class CallPriority { CALL, POSSIBLE, NONE }

  @JvmStatic
  fun perform(
    context: Context,
    monitoredCallState: IntSupplier,
    contextualAction: BooleanSupplier,
    systemAction: BooleanSupplier,
  ): Boolean =
    route(
      { callPriority(context, monitoredCallState) },
      { contextualAction.getAsBoolean() },
      { systemAction.getAsBoolean() },
      { answerOrEndManagedCall(context) },
      { MediaSeek.togglePlayPause(context) },
    )

  internal fun route(
    callPriority: () -> CallPriority,
    contextualAction: () -> Boolean,
    systemAction: () -> Boolean,
    managedCallFallback: () -> Boolean,
    mediaAction: () -> Boolean,
  ): Boolean {
    if (callPriority() != CallPriority.NONE) {
      return systemAction() || managedCallFallback()
    }
    if (contextualAction()) return true
    if (callPriority() != CallPriority.NONE) {
      return systemAction() || managedCallFallback()
    }
    return mediaAction() || systemAction()
  }

  private fun callPriority(context: Context, monitoredCallState: IntSupplier): CallPriority {
    val monitored = try {
      monitoredCallState.getAsInt()
    } catch (_: RuntimeException) {
      null
    }
    val telecomCall = try {
      if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
          PackageManager.PERMISSION_GRANTED) {
        context.getSystemService(TelecomManager::class.java)?.isInCall
      } else {
        null
      }
    } catch (_: RuntimeException) {
      null
    }
    val audioMode = try {
      context.getSystemService(AudioManager::class.java)?.mode
    } catch (_: RuntimeException) {
      null
    }
    return classify(monitored, telecomCall, audioMode)
  }

  internal fun classify(monitored: Int?, telecomCall: Boolean?, audioMode: Int?): CallPriority {
    if (telecomCall == true ||
      monitored == TelephonyManager.CALL_STATE_RINGING ||
      monitored == TelephonyManager.CALL_STATE_OFFHOOK) {
      return CallPriority.CALL
    }
    if (telecomCall == null || audioMode == null || audioMode < 0) return CallPriority.POSSIBLE
    if (audioMode == AudioManager.MODE_RINGTONE ||
      audioMode == AudioManager.MODE_IN_CALL ||
      audioMode == AudioManager.MODE_IN_COMMUNICATION ||
      audioMode == AudioManager.MODE_CALL_SCREENING ||
      audioMode == AudioManager.MODE_CALL_REDIRECT ||
      audioMode == AudioManager.MODE_COMMUNICATION_REDIRECT) {
      return CallPriority.POSSIBLE
    }
    return CallPriority.NONE
  }

  @Suppress("DEPRECATION")
  private fun answerOrEndManagedCall(context: Context): Boolean {
    if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) !=
        PackageManager.PERMISSION_GRANTED ||
      context.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) !=
        PackageManager.PERMISSION_GRANTED) {
      return false
    }
    return try {
      val telecom = context.getSystemService(TelecomManager::class.java) ?: return false
      if (!telecom.isInManagedCall) return false
      val state = context.getSystemService(TelephonyManager::class.java)?.callState ?: return false
      when (state) {
        TelephonyManager.CALL_STATE_RINGING -> {
          telecom.acceptRingingCall()
          true
        }
        TelephonyManager.CALL_STATE_OFFHOOK ->
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && telecom.endCall()
        else -> false
      }
    } catch (_: RuntimeException) {
      false
    }
  }
}
