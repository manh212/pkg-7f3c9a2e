/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

// Port of Meridian commit 98a4ec8bf (2026-11-10): the Answer call command.

package com.google.android.accessibility.talkback.calls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import com.google.android.accessibility.talkback.permission.PermissionUtils

/** The Answer call command: answers the ringing call through Telecom. */
object AnswerCall {
  private const val TAG = "AnswerCall"

  enum class Result {
    ANSWERED,
    /** No call is ringing. */
    NO_CALL,
    /** Meridian lacks ANSWER_PHONE_CALLS, and has asked for it. */
    PERMISSION_REQUESTED,
    /** Telecom is missing or refused. */
    FAILED,
  }

  /**
   * Answers the ringing call. [callState] is the TelephonyManager call state Meridian follows, which
   * stays idle without READ_PHONE_STATE; the audio mode covers that case and app calls.
   */
  // acceptRingingCall is deprecated for wearable companion apps, which have InCallService.
  @Suppress("DEPRECATION")
  @JvmStatic
  fun answer(context: Context, callState: Int): Result {
    if (
      context.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) !=
        PackageManager.PERMISSION_GRANTED
    ) {
      PermissionUtils.requestPermissions(context, Manifest.permission.ANSWER_PHONE_CALLS)
      return Result.PERMISSION_REQUESTED
    }
    val telecom = context.getSystemService(TelecomManager::class.java) ?: return Result.FAILED
    val audioMode =
      context.getSystemService(AudioManager::class.java)?.mode ?: AudioManager.MODE_NORMAL
    if (!isRinging(callState, audioMode)) {
      return Result.NO_CALL
    }
    return try {
      telecom.acceptRingingCall()
      Result.ANSWERED
    } catch (e: SecurityException) {
      Log.w(TAG, "Telecom refused to answer the call", e)
      Result.FAILED
    }
  }

  @Suppress("DEPRECATION")
  @JvmStatic
  fun end(context: Context, callState: Int): Result {
    if (
      context.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) !=
        PackageManager.PERMISSION_GRANTED
    ) {
      PermissionUtils.requestPermissions(context, Manifest.permission.ANSWER_PHONE_CALLS)
      return Result.PERMISSION_REQUESTED
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      return Result.FAILED
    }
    val telecom = context.getSystemService(TelecomManager::class.java) ?: return Result.FAILED
    val audioMode =
      context.getSystemService(AudioManager::class.java)?.mode ?: AudioManager.MODE_NORMAL
    val active =
      isRinging(callState, audioMode) ||
        callState == TelephonyManager.CALL_STATE_OFFHOOK ||
        audioMode == AudioManager.MODE_IN_CALL ||
        audioMode == AudioManager.MODE_IN_COMMUNICATION
    if (!active) {
      return Result.NO_CALL
    }
    return try {
      if (telecom.endCall()) Result.ANSWERED else Result.FAILED
    } catch (e: SecurityException) {
      Log.w(TAG, "Telecom refused to end the call", e)
      Result.FAILED
    } catch (e: RuntimeException) {
      Log.w(TAG, "Telecom endCall failed", e)
      Result.FAILED
    }
  }

  /** Whether a call rings, from the [callState] of TelephonyManager or the [audioMode]. */
  @JvmStatic
  fun isRinging(callState: Int, audioMode: Int): Boolean =
    callState == TelephonyManager.CALL_STATE_RINGING || audioMode == AudioManager.MODE_RINGTONE

  @Suppress("DEPRECATION")
  @JvmStatic
  fun answerOrEnd(context: Context, callState: Int): Boolean {
    if (
      context.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) !=
        PackageManager.PERMISSION_GRANTED
    ) {
      return false
    }
    val telecom = context.getSystemService(TelecomManager::class.java) ?: return false
    val audioMode =
      context.getSystemService(AudioManager::class.java)?.mode ?: AudioManager.MODE_NORMAL
    return try {
      if (isRinging(callState, audioMode)) {
        telecom.acceptRingingCall()
        true
      } else if (
        callState == TelephonyManager.CALL_STATE_OFFHOOK ||
          audioMode == AudioManager.MODE_IN_CALL ||
          audioMode == AudioManager.MODE_IN_COMMUNICATION
      ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          telecom.endCall()
        } else {
          false
        }
      } else {
        false
      }
    } catch (e: SecurityException) {
      Log.w(TAG, "Telecom refused answerOrEnd", e)
      false
    } catch (e: RuntimeException) {
      Log.w(TAG, "Telecom answerOrEnd failed", e)
      false
    }
  }
}
