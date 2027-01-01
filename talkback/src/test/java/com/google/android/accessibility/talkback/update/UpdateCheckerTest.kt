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

package com.google.android.accessibility.talkback.update

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
  private val base = 100000200

  private fun release(version: Int, name: String = "meridian.apk"): JSONObject =
    JSONObject().put("version", version).put("host_api", 3).put(
      "files", JSONArray().put(JSONObject().put("name", name).put("size", 500).put("sha256", "a".repeat(64)))
    )

  @Test fun stableSignalAndDailyNotificationShareBuildWatermark() {
    val update = UpdateChecker.parseUpdate(release(base + 11), base + 10)!!
    assertEquals(11, UpdateChecker.signalBuild(base + 11))
    assertEquals(0, UpdateChecker.signalBuild(base))
    assertTrue(UpdateChecker.stableBuildAlreadyNotified(update.build, 11))
    assertFalse(UpdateChecker.stableBuildAlreadyNotified(update.build, 10))
    assertTrue(UpdateChecker.stableSignatureAlreadyNotified(update, "app:11-${"a".repeat(64)}|store:"))
    assertFalse(UpdateChecker.stableSignatureAlreadyNotified(update, "app:11-${"b".repeat(64)}|store:"))
  }

  @Test fun olderOrSameBuildIsNotAnUpdate() {
    assertNull(UpdateChecker.parseUpdate(release(base + 10), base + 10))
    assertNull(UpdateChecker.parseUpdate(release(base + 9), base + 10))
  }

  @Test fun newerBuildIsAnUpdateWithActualVersionCode() {
    val update = UpdateChecker.parseUpdate(release(base + 11), base + 10)!!
    assertEquals(11, update.build)
    assertEquals(base + 11, VpsDistribution.selectedVersion(update.downloadUrl))
    assertFalse(update.move)
  }

  @Test fun updateNameIsOptionalAndDoesNotReplaceTheInternalVersion() {
    val stable = UpdateChecker.parseUpdate(release(base + 11).put("version_name", "2027.1"), base + 10)!!
    assertEquals("2027.1", stable.versionName)
    assertEquals(11, stable.build)
    val beta = UpdateChecker.parseBetaUpdate(
      release(base + 12, "meridian-beta.apk").put("version_name", "2027.1-dev.2"), base + 10)!!
    assertEquals("2027.1-dev.2", beta.versionName)
    assertNull(UpdateChecker.parseUpdate(release(base + 11), base + 10)!!.versionName)
    assertNull(UpdateChecker.parseUpdate(release(base + 11).put("version_name", "build 4220"), base + 10)!!.versionName)
  }

  @Test fun moveIsOfferedWhateverTheBuild() {
    assertTrue(UpdateChecker.parseUpdate(release(base + 5), base + 10, true)!!.move)
  }

  @Test fun rejectsWrongDeviceOrInvalidVersion() {
    assertThrows(IOException::class.java) { UpdateChecker.parseUpdate(release(base + 11, "meridian-wear.apk"), base + 10) }
    assertThrows(IOException::class.java) { UpdateChecker.parseUpdate(release(11), base + 10) }
  }

  @Test fun onlyVersionBoundVpsApkCanReachInstaller() {
    val selected = VpsDistribution.selectedApk(base + 11)
    assertTrue(UpdateChecker.isDataAsset(selected))
    assertFalse(UpdateChecker.isDataAsset(selected.substringBefore('#')))
    assertFalse(UpdateChecker.isDataAsset(selected.replace("103.161.173.225", "example.org")))
    assertFalse(UpdateChecker.isDataAsset(selected.replace("meridian.apk", "meridian-wear.apk")))
    assertFalse(UpdateChecker.isDataAsset(selected.replace("meridian.apk", "../meridian.apk")))
    assertFalse(UpdateChecker.isDataAsset(selected + "?other=1"))
    assertFalse(UpdateChecker.isDataAsset("https://github.com/example/app/releases/download/dev/meridian.apk"))
  }

  @Test fun betaUpdateSkipsSha256WhenVersionDiffers() {
    var shaComputed = false
    val newer = UpdateChecker.parseBetaUpdate(release(base + 12, "meridian-beta.apk"), base + 10) {
      shaComputed = true
      "a".repeat(64)
    }
    assertEquals(12, newer!!.build)
    assertFalse(shaComputed)

    val sameHash = UpdateChecker.parseBetaUpdate(release(base + 10, "meridian-beta.apk"), base + 10) {
      shaComputed = true
      "a".repeat(64)
    }
    assertNull(sameHash)
    assertTrue(shaComputed)

    val diffHash = UpdateChecker.parseBetaUpdate(release(base + 10, "meridian-beta.apk"), base + 10) {
      "b".repeat(64)
    }
    assertEquals(10, diffHash!!.build)
  }

  @Test fun betaDoesNotSelectNewerStableOrSwitchChannelsOnFailure() {
    val selected = UpdateChecker.checkChannel(true, base + 4042, false,
      { release(base + 4043, "meridian-beta.apk") }, { error("Stable must not be requested") }, { null })!!
    assertEquals(4043, selected.build)
    assertTrue(VpsDistribution.isBetaApkUrl(selected.downloadUrl))
    assertEquals("a".repeat(64), VpsDistribution.selectedHash(selected.downloadUrl))
    assertEquals(base + 4043, VpsDistribution.selectedVersion(selected.downloadUrl))
    assertThrows(IOException::class.java) {
      UpdateChecker.checkChannel(true, base + 4042, false,
        { throw IOException() }, { release(base + 4044) }, { null })
    }
    assertNull(UpdateChecker.checkChannel(true, base + 4044, false,
      { release(base + 4043, "meridian-beta.apk") }, { release(base + 4045) }, { null }))
  }

  @Test fun stableDoesNotFetchBetaAndRejectsInvalidHashSelections() {
    val selected = UpdateChecker.checkChannel(false, base + 10, false,
      { error("No developer access") }, { release(base + 12) }, { null })!!
    assertFalse(VpsDistribution.isBetaApkUrl(selected.downloadUrl))
    assertEquals("a".repeat(64), VpsDistribution.selectedHash(selected.downloadUrl))
    assertFalse(UpdateChecker.isDataAsset(selected.downloadUrl.dropLast(1)))
    assertFalse(UpdateChecker.isDataAsset(selected.downloadUrl + "b"))
  }

  @Test fun sameVersionDifferentBetaProducesDistinctNotificationsAndFiles() {
    val version = base + 4044
    fun selection(hash: String): Updater.AvailableUpdates {
      val url = VpsDistribution.bindApk(VpsDistribution.selectedBetaApk(version), hash)
      return Updater.AvailableUpdates(UpdateInfo(4044, url, emptyList()), emptyList())
    }
    val first = "a".repeat(64)
    val next = "a".repeat(63) + "b"
    assertFalse(selection(first).signature() == selection(next).signature())
    assertFalse(UpdateDownloads.apkName(true, version, first) == UpdateDownloads.apkName(true, version, next))
    assertFalse(UpdateDownloads.apkName(true, version, first) == UpdateDownloads.apkName(false, version, first))
    assertThrows(IOException::class.java) {
      UpdateChecker.parseBetaUpdate(release(version, "meridian-beta.apk"), version) { null }
    }
  }
}
