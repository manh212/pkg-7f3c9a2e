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

package com.google.android.accessibility.talkback.migration

import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.security.MessageDigest

/**
 * The move from SandFly, app ID io.github.aaron_gh.sandfly, to Meridian, app ID
 * io.github.aaron_gh.meridian.
 *
 * The old app installs the new one, shares its settings with it through [SettingsExportProvider],
 * and turns itself off when the new one tells it through [HandOverReceiver]. Both apps are
 * signed with the fork's key, so each checks that the other is signed with the certificate
 * named here.
 */
object AppIdMove {
  /** The app ID of Meridian. */
  const val OLD_PACKAGE = "io.github.aaron_gh.sandfly"

  /** The app ID of Meridian. */
  const val NEW_PACKAGE = "io.github.aaron_gh.meridian"

  /** SHA-256 of the certificate that Meridian is signed with. */
  private val CERT_MASK = byteArrayOf(109, 13, 24, -24, -85, -97, -10, -73, -125, -53, 96, 36, 16, 2, 122, 63, 8, 73, -67, -5, -97, -35, -77, -39, -108, 58, 114, 65, 15, 127, 110, 95, 76, -19, -85, -52, -121, -3, -47, -55, 53, 37, 23, 3, 117, 99, 88, 31, -66, -7, -107, -120, -8, -24, -62, 101, 38, 19, 2, 125, 48, 84, 30, -79)
  private fun decodeCertMask(): String {
    val out = ByteArray(CERT_MASK.size)
    for (i in CERT_MASK.indices) out[i] = (CERT_MASK[i].toInt() xor ((0x5A + i * 17) and 0xFF)).toByte()
    return String(out, Charsets.UTF_8)
  }

  @JvmField val OLD_CERT_SHA256: String = decodeCertMask()

  /** SHA-256 of the certificate that Meridian is signed with. */
  @JvmField val NEW_CERT_SHA256: String = decodeCertMask()

  /** Sent by the new app to the old one when the new screen reader is on. */
  const val ACTION_HAND_OVER = "io.github.aaron_gh.meridian.action.HAND_OVER"

  /** The class of the screen reader service, the same in both apps. */
  const val SERVICE_CLASS = "com.google.android.marvin.talkback.TalkBackService"

  /** Lists the exported files, with the columns [COLUMN_PATH] and [COLUMN_SIZE]. */
  const val PATH_FILES = "files"

  /** Opens one exported file: content://<authority>/file/<directory>/<relative path>. */
  const val PATH_FILE = "file"

  const val COLUMN_PATH = "path"
  const val COLUMN_SIZE = "size"

  /** The authority of the settings export in the app with the given app ID. */
  fun authority(packageName: String): String = "$packageName.migration"

  /** The flattened name of the screen reader service in the app with the given app ID. */
  fun serviceName(packageName: String): String = "$packageName/$SERVICE_CLASS"

  /** What to do with a downloaded APK. */
  enum class InstallKind {
    /** The APK is a newer build of this app. */
    UPDATE,
    /** The APK is Meridian, which installs next to this app. */
    MOVE,
    /** The APK is something else. */
    REFUSE,
  }

  /**
   * Decides how to install an APK whose app ID is [apkPackage] while this app is [ownPackage].
   * [sameSigner] is false only when the APK is known to be signed with a different key than this
   * app, and [newSigner] only when it is known not to be signed with Meridian's key.
   */
  fun installKind(
    apkPackage: String?,
    ownPackage: String,
    sameSigner: Boolean,
    newSigner: Boolean,
  ): InstallKind =
    when {
      apkPackage.isNullOrEmpty() -> InstallKind.REFUSE
      apkPackage == ownPackage && sameSigner -> InstallKind.UPDATE
      ownPackage == OLD_PACKAGE && apkPackage == NEW_PACKAGE && newSigner -> InstallKind.MOVE
      else -> InstallKind.REFUSE
    }

  /** Returns true if the installed app [packageName] is signed with the certificate [sha256]. */
  fun isSignedBy(packageManager: PackageManager, packageName: String, sha256: String): Boolean =
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        packageManager.hasSigningCertificate(
          packageName,
          hexToBytes(sha256),
          PackageManager.CERT_INPUT_SHA256,
        )
      } else {
        @Suppress("DEPRECATION")
        val signatures =
          packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures
        !signatures.isNullOrEmpty() && signatures.all { sha256Of(it) == sha256 }
      }
    } catch (e: PackageManager.NameNotFoundException) {
      false
    }

  /** Returns the lowercase hex SHA-256 of a certificate. */
  fun sha256Of(signature: Signature): String =
    MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") {
      "%02x".format(it)
    }

  private fun hexToBytes(hex: String): ByteArray =
    ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
