package com.google.android.accessibility.talkback.remotecontrol

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.pm.ProviderInfo
import com.google.android.accessibility.talkback.appstore.PluginHostBridge
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteControlFileTransferTest {

  private lateinit var context: Context
  private lateinit var tempRoot: File
  private lateinit var downloadDir: File

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    tempRoot = File(context.cacheDir, "rc_test_${System.nanoTime()}").apply { mkdirs() }
    downloadDir = File(tempRoot, "Downloads_MeridianRemote").apply { mkdirs() }
    RemoteFileTransfer.downloadDirOverrideForTest = downloadDir
    RemoteControlManager.frameSenderOverrideForTest = null
    RemoteControlManager.binaryFrameSenderOverrideForTest = null
    RemoteControlManager.mirroredPlaybackListenerForTest = null
    RemoteControlManager.remoteSoundEnabled = true
    RemoteControlManager.remoteVibrationEnabled = true
    RemoteFileTransfer.progressMinBytesForTest = 2L * 1024L * 1024L
    RemoteFileTransfer.progressMilestonesListenerForTest = null
    RemoteFileTransfer.ackWaitMsForTest = 50L
    RemoteControlManager.setStateForTest(RemoteControlManager.UiState())
  }

  @After
  fun tearDown() {
    RemoteFileTransfer.cancelAllIncoming()
    RemoteFileTransfer.downloadDirOverrideForTest = null
    RemoteControlManager.frameSenderOverrideForTest = null
    RemoteControlManager.setStateForTest(RemoteControlManager.UiState())
    tempRoot.deleteRecursively()
  }

  @Test
  fun isRemoteControlConnected_trueWhileConnectedAndEvenWhenPaused() {
    assertFalse(PluginHostBridge.isRemoteControlConnected(context))

    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(role = RemoteControlManager.Role.CONTROLLER_CONNECTED, paused = false)
    )
    assertTrue(PluginHostBridge.isRemoteControlConnected(context))

    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(role = RemoteControlManager.Role.CONTROLLER_CONNECTED, paused = true)
    )
    assertTrue(PluginHostBridge.isRemoteControlConnected(context))

    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(role = RemoteControlManager.Role.HOST_CONNECTED, paused = true)
    )
    assertTrue(PluginHostBridge.isRemoteControlConnected(context))
  }

  @Test
  fun ipcProvider_servesCrossProcessStateAndFileTransferRequests() {
    val info = ProviderInfo().apply {
      authority = RemoteControlIpcProvider.authority(context)
    }
    val provider = Robolectric.buildContentProvider(RemoteControlIpcProvider::class.java)
      .create(info)
      .get()

    // Disconnected -> false
    val idleRes = provider.call(RemoteControlIpcProvider.METHOD_IS_CONNECTED, null, null)
    assertFalse(idleRes.getBoolean(RemoteControlIpcProvider.KEY_CONNECTED, true))

    // Connected & paused -> true
    val frames = mutableListOf<String>()
    RemoteControlManager.frameSenderOverrideForTest = { f -> frames.add(f); true }
    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(role = RemoteControlManager.Role.CONTROLLER_CONNECTED, paused = true)
    )
    val connRes = provider.call(RemoteControlIpcProvider.METHOD_IS_CONNECTED, null, null)
    assertTrue(connRes.getBoolean(RemoteControlIpcProvider.KEY_CONNECTED, false))

    // Cross-process send_file -> queues transfer in host process and returns ok=true
    val srcFile = File(tempRoot, "ipc_sample.txt").apply { writeText("IPC OK") }
    val sendRes = provider.call(RemoteControlIpcProvider.METHOD_SEND_FILE, srcFile.absolutePath, null)
    assertTrue(sendRes.getBoolean(RemoteControlIpcProvider.KEY_OK, false))
    assertTrue(RemoteFileTransfer.awaitIdleForTest())
    assertTrue("Expected frames sent via IPC dispatch", frames.size >= 3)
  }

  @Test
  fun sendAndReceiveSingleFile_multiChunkExactBytes_worksWhilePaused() {
    val frames = mutableListOf<String>()
    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(role = RemoteControlManager.Role.CONTROLLER_CONNECTED, paused = true)
    )
    RemoteControlManager.frameSenderOverrideForTest = { frame ->
      frames.add(frame)
      true
    }

    val payload = ByteArray(190_000) { i -> ((i * 31 + 7) and 0xFF).toByte() }
    val srcFile = File(tempRoot, "tài_liệu_thử.bin").apply { writeBytes(payload) }

    assertTrue(RemoteFileTransfer.sendFileOrFolderSyncForTest(context, srcFile))
    assertTrue("Expected multi-chunk frames (f0 + multiple f1 + f2)", frames.size >= 4)

    for (raw in frames.toList()) {
      val obj = JSONObject(raw)
      RemoteFileTransfer.handleIncomingFrame(context, obj.getString("t"), obj)
    }
    assertTrue(RemoteFileTransfer.awaitIdleForTest())

    val received = File(downloadDir, "tài_liệu_thử.bin")
    assertTrue("Received file must exist in Downloads/MeridianRemote", received.exists())
    assertArrayEquals(payload, received.readBytes())
  }

  @Test
  fun sendAndReceiveNestedFolder_preservesStructureInDownloads() {
    val frames = mutableListOf<String>()
    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(role = RemoteControlManager.Role.HOST_CONNECTED, paused = false)
    )
    RemoteControlManager.frameSenderOverrideForTest = { frame ->
      frames.add(frame)
      true
    }

    val folder = File(tempRoot, "ThuMucGui").apply { mkdirs() }
    File(folder, "goc.txt").writeText("Xin chào Meridian")
    val sub = File(folder, "con/sau").apply { mkdirs() }
    File(sub, "du_lieu.txt").writeText("Nội dung thư mục con")

    assertTrue(RemoteFileTransfer.sendFileOrFolderSyncForTest(context, folder))
    assertTrue(frames.size >= 3)

    for (raw in frames.toList()) {
      val obj = JSONObject(raw)
      RemoteFileTransfer.handleIncomingFrame(context, obj.getString("t"), obj)
    }
    assertTrue(RemoteFileTransfer.awaitIdleForTest())

    val outRoot = File(downloadDir, "ThuMucGui")
    assertTrue(outRoot.isDirectory)
    assertEquals("Xin chào Meridian", File(outRoot, "goc.txt").readText())
    assertEquals("Nội dung thư mục con", File(outRoot, "con/sau/du_lieu.txt").readText())
  }

  @Test
  fun queuedFileCannotSendToReplacementPeer() {
    val queueBlocked = CountDownLatch(1)
    val releaseQueue = CountDownLatch(1)
    val oldFrames = mutableListOf<String>()
    RemoteFileTransfer.enqueueForTest {
      queueBlocked.countDown()
      releaseQueue.await(5L, TimeUnit.SECONDS)
    }
    try {
      assertTrue(queueBlocked.await(5L, TimeUnit.SECONDS))
      RemoteControlManager.setStateForTest(
        RemoteControlManager.UiState(role = RemoteControlManager.Role.CONTROLLER_CONNECTED, peerName = "A")
      )
      RemoteControlManager.frameSenderOverrideForTest = { frame -> oldFrames.add(frame); true }
      val oldSession = requireNotNull(RemoteControlManager.captureFileSession())
      val oldRoute = requireNotNull(RemoteControlManager.openFileRoute(oldSession))
      val queued = File(tempRoot, "queued.txt").apply { writeText("private") }
      assertTrue(RemoteFileTransfer.sendFileOrFolder(context, queued))

      RemoteControlManager.setStateForTest(RemoteControlManager.UiState())
      RemoteControlManager.setStateForTest(
        RemoteControlManager.UiState(role = RemoteControlManager.Role.CONTROLLER_CONNECTED, peerName = "B")
      )
      val replacementFrames = mutableListOf<String>()
      RemoteControlManager.frameSenderOverrideForTest = { frame -> replacementFrames.add(frame); true }
      releaseQueue.countDown()
      assertTrue(RemoteFileTransfer.awaitIdleForTest())
      assertFalse(RemoteControlManager.isCurrentFileSession(oldSession))
      assertFalse(oldRoute.send("old frame"))
      assertTrue(RemoteControlManager.openFileRoute(oldSession) == null)
      assertTrue(oldFrames.isEmpty())
      assertTrue(replacementFrames.isEmpty())
      assertTrue(RemoteFileTransfer.sendFileOrFolderSyncForTest(context, queued))
      assertTrue(replacementFrames.size >= 3)
    } finally {
      releaseQueue.countDown()
      RemoteFileTransfer.awaitIdleForTest()
    }
  }

  @Test
  fun truncatedFileIsNotPublishedInDownloads() {
    val id = "truncated"
    RemoteFileTransfer.handleIncomingFrame(context, "f0", JSONObject()
      .put("id", id).put("name", "partial.bin").put("size", 10L))
    RemoteFileTransfer.handleIncomingFrame(context, "f1", JSONObject()
      .put("id", id).put("d", "AQID"))
    RemoteFileTransfer.handleIncomingFrame(context, "f2", JSONObject().put("id", id))
    assertTrue(RemoteFileTransfer.awaitIdleForTest())
    assertFalse(File(downloadDir, "partial.bin").exists())
    assertFalse(File(context.cacheDir, "remote_recv_$id.tmp").exists())
  }

  @Test
  fun unzipSafely_rejectsZipSlipTraversal() {
    val badZip = File(tempRoot, "evil.zip")
    ZipOutputStream(FileOutputStream(badZip)).use { zos ->
      zos.putNextEntry(ZipEntry("../escaped.txt"))
      zos.write("bad".toByteArray())
      zos.closeEntry()
    }
    val target = File(tempRoot, "safe_out").apply { mkdirs() }
    var threw = false
    try {
      RemoteFileTransfer.unzipSafely(badZip, target)
    } catch (_: SecurityException) {
      threw = true
    }
    assertTrue("Zip-slip entry must throw SecurityException", threw)
    assertFalse(File(tempRoot, "escaped.txt").exists())
  }

  @Test
  fun exploreAndGestureForwarding_respectPausedState() {
    val frames = mutableListOf<String>()
    RemoteControlManager.frameSenderOverrideForTest = { frame ->
      frames.add(frame)
      true
    }

    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(role = RemoteControlManager.Role.CONTROLLER_CONNECTED, paused = false)
    )
    assertTrue(RemoteControlManager.sendExplore(0.5f, 0.75f))
    assertTrue(RemoteControlManager.sendExploreUp(0.5f, 0.75f))
    assertTrue(RemoteControlManager.sendRawGesture(4))
    assertEquals(3, frames.size)

    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(role = RemoteControlManager.Role.CONTROLLER_CONNECTED, paused = true)
    )
    assertFalse(RemoteControlManager.sendExplore(0.5f, 0.75f))
    assertFalse(RemoteControlManager.sendRawGesture(4))
    assertEquals(3, frames.size)
  }

  @Test
  fun binaryP2pFileTransfer_exactBytesAndMilestoneProgress() {
    val payload = ByteArray(260 * 1024) { ((it * 13 + 7) and 0xFF).toByte() }
    val sourceFile = File(tempRoot, "large_p2p.bin").apply { writeBytes(payload) }

    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(
        role = RemoteControlManager.Role.CONTROLLER_CONNECTED,
        paused = false,
        peerName = "HostPhone",
      )
    )
    RemoteFileTransfer.progressMinBytesForTest = 100 * 1024L
    val milestones = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
    RemoteFileTransfer.progressMilestonesListenerForTest = { dir, pct ->
      milestones += dir to pct
    }

    var binaryChunksSent = 0
    RemoteControlManager.frameSenderOverrideForTest = { raw ->
      val json = JSONObject(raw)
      RemoteFileTransfer.handleIncomingFrame(context, json.getString("t"), json)
      true
    }
    RemoteControlManager.binaryFrameSenderOverrideForTest = { packet ->
      binaryChunksSent++
      RemoteFileTransfer.handleIncomingBinary(context, packet)
      true
    }

    assertTrue(RemoteFileTransfer.sendFileOrFolderSyncForTest(context, sourceFile))
    assertTrue(RemoteFileTransfer.awaitIdleForTest())

    assertTrue("Expected raw binary chunks over P2P", binaryChunksSent >= 4)
    val received = File(downloadDir, "large_p2p.bin")
    assertTrue("Received file must exist", received.exists())
    assertArrayEquals(payload, received.readBytes())
    assertTrue(milestones.contains("send" to 25))
    assertTrue(milestones.contains("send" to 50))
    assertTrue(milestones.contains("send" to 75))
    assertTrue(milestones.contains("recv" to 25))
    assertTrue(milestones.contains("recv" to 50))
    assertTrue(milestones.contains("recv" to 75))
  }

  @Test
  fun cancelIncomingTransfer_deletesTempFileAndSavesNothing() {
    val id = "canc1234"
    val f0 = JSONObject()
      .put("t", "f0")
      .put("id", id)
      .put("name", "cancelled.zip")
      .put("dir", false)
      .put("size", 200_000L)
    RemoteFileTransfer.handleIncomingFrame(context, "f0", f0)
    val chunk = RemoteFileTransfer.encodeBinaryChunk(id, ByteArray(1024) { 42 }, 1024)
    RemoteFileTransfer.handleIncomingBinary(context, chunk)

    val part = File(downloadDir, ".cancelled.zip.$id.meridian_part")
    assertTrue("Direct .meridian_part file should exist in Downloads during transfer", part.exists())
    assertFalse("No cacheDir staging file should be created", File(context.cacheDir, "remote_recv_$id.tmp").exists())

    RemoteFileTransfer.handleIncomingFrame(context, "f_cancel", JSONObject().put("t", "f_cancel").put("id", id))
    assertTrue(RemoteFileTransfer.awaitIdleForTest())
    assertFalse("Partial file must be deleted on cancel", part.exists())
    assertFalse("Cancelled file must not appear in Downloads", File(downloadDir, "cancelled.zip").exists())
  }

  @Test
  fun hostFeedbackPolicy_enforcesHostSoundAndVibrationAndRespectsPause() {
    val played = mutableListOf<Pair<String, String>>()
    RemoteControlManager.mirroredPlaybackListenerForTest = { kind, name ->
      played += kind to name
    }
    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(
        role = RemoteControlManager.Role.CONTROLLER_CONNECTED,
        paused = false,
        peerName = "HostPhone",
      )
    )

    // Host has both sound and vibration ON -> controller mirrors both
    RemoteControlManager.handleFeedbackPolicyFrame(JSONObject().put("t", "fb").put("snd", true).put("vib", true))
    RemoteControlManager.handleFeedbackEventFrame(JSONObject().put("t", "fx").put("k", "a").put("n", "focus"))
    RemoteControlManager.handleFeedbackEventFrame(JSONObject().put("t", "fx").put("k", "h").put("n", "view_hovered_pattern"))
    assertEquals(listOf("a" to "focus", "h" to "view_hovered_pattern"), played)

    // Host turns both OFF -> controller plays nothing
    played.clear()
    RemoteControlManager.handleFeedbackPolicyFrame(JSONObject().put("t", "fb").put("snd", false).put("vib", false))
    RemoteControlManager.handleFeedbackEventFrame(JSONObject().put("t", "fx").put("k", "a").put("n", "focus"))
    RemoteControlManager.handleFeedbackEventFrame(JSONObject().put("t", "fx").put("k", "h").put("n", "view_hovered_pattern"))
    assertTrue("Expected silence when host disables both", played.isEmpty())

    // Host turns both ON, but controller is PAUSED -> ignored
    RemoteControlManager.handleFeedbackPolicyFrame(JSONObject().put("t", "fb").put("snd", true).put("vib", true))
    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(
        role = RemoteControlManager.Role.CONTROLLER_CONNECTED,
        paused = true,
        peerName = "HostPhone",
      )
    )
    RemoteControlManager.handleFeedbackEventFrame(JSONObject().put("t", "fx").put("k", "a").put("n", "focus"))
    RemoteControlManager.handleFeedbackEventFrame(JSONObject().put("t", "fx").put("k", "h").put("n", "view_hovered_pattern"))
    assertTrue("Expected no remote feedback while paused", played.isEmpty())
  }

  @Test
  fun fileTransferTip_showsOncePerPeerAndStopsAfterThreePeers() {
    assertTrue(RemoteControlManager.shouldShowFileTransferTip(context, "Phone A"))
    RemoteControlManager.markFileTransferTipShown(context, "Phone A")
    assertFalse(RemoteControlManager.shouldShowFileTransferTip(context, "Phone A"))

    assertTrue(RemoteControlManager.shouldShowFileTransferTip(context, "Phone B"))
    RemoteControlManager.markFileTransferTipShown(context, "Phone B")
    assertFalse(RemoteControlManager.shouldShowFileTransferTip(context, "Phone B"))

    assertTrue(RemoteControlManager.shouldShowFileTransferTip(context, "Phone C"))
    RemoteControlManager.markFileTransferTipShown(context, "Phone C")
    assertFalse(RemoteControlManager.shouldShowFileTransferTip(context, "Phone C"))

    // 4th distinct peer -> never shows again once user has seen it on 3 peers
    assertFalse(RemoteControlManager.shouldShowFileTransferTip(context, "Phone D"))
  }

  @Test
  fun multiFingerGestures_classifyDoubleTripleAndDoubleTapHold() {
    assertEquals(
      AccessibilityService.GESTURE_2_FINGER_DOUBLE_TAP,
      RemoteTouchOverlay.classifyMultiFingerTap(2, 2, isHold = false),
    )
    assertEquals(
      AccessibilityService.GESTURE_2_FINGER_TRIPLE_TAP,
      RemoteTouchOverlay.classifyMultiFingerTap(2, 3, isHold = false),
    )
    assertEquals(
      AccessibilityService.GESTURE_2_FINGER_DOUBLE_TAP_AND_HOLD,
      RemoteTouchOverlay.classifyMultiFingerTap(2, 2, isHold = true),
    )
    assertEquals(
      AccessibilityService.GESTURE_3_FINGER_DOUBLE_TAP,
      RemoteTouchOverlay.classifyMultiFingerTap(3, 2, isHold = false),
    )
    assertEquals(
      AccessibilityService.GESTURE_3_FINGER_TRIPLE_TAP,
      RemoteTouchOverlay.classifyMultiFingerTap(3, 3, isHold = false),
    )
    assertEquals(
      AccessibilityService.GESTURE_3_FINGER_DOUBLE_TAP_AND_HOLD,
      RemoteTouchOverlay.classifyMultiFingerTap(3, 2, isHold = true),
    )
    assertEquals(
      AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP,
      RemoteTouchOverlay.classifyMultiFingerTap(4, 2, isHold = false),
    )
    assertEquals(
      AccessibilityService.GESTURE_4_FINGER_TRIPLE_TAP,
      RemoteTouchOverlay.classifyMultiFingerTap(4, 3, isHold = false),
    )
    assertEquals(
      AccessibilityService.GESTURE_4_FINGER_DOUBLE_TAP_AND_HOLD,
      RemoteTouchOverlay.classifyMultiFingerTap(4, 2, isHold = true),
    )
  }

  @Test
  fun parseIceServerSpecs_parsesTurnEphemeralCredentials() {
    val arr = JSONArray().put(
      JSONObject()
        .put("urls", JSONArray().put("turn:turn.example.com:3478?transport=udp").put("turns:turn.example.com:5349?transport=tcp"))
        .put("username", "1700000000:dev123")
        .put("credential", "hmacBase64==")
    )
    val specs = RemoteP2PTransport.parseIceServerSpecs(arr)
    assertEquals(1, specs.size)
    assertEquals(
      listOf("turn:turn.example.com:3478?transport=udp", "turns:turn.example.com:5349?transport=tcp"),
      specs[0].urls,
    )
    assertEquals("1700000000:dev123", specs[0].username)
    assertEquals("hmacBase64==", specs[0].credential)
  }

  @Test
  fun resumeInterruptedTransfer_skipsVerifiedPrefixAndCompletesWithSha256() {
    val payload = ByteArray(200 * 1024) { ((it * 17 + 3) and 0xFF).toByte() }
    val srcFile = File(tempRoot, "resume_me.bin").apply { writeBytes(payload) }
    val fileKey = RemoteFileTransfer.computeFileKey(srcFile.name, srcFile.length(), srcFile.lastModified())

    // Simulate a previous interrupted transfer that wrote the first 100 KiB directly into Downloads
    val existingPrefixLen = 100 * 1024
    val partFile = File(downloadDir, ".${srcFile.name}.$fileKey.meridian_part")
    partFile.writeBytes(payload.copyOfRange(0, existingPrefixLen))

    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(role = RemoteControlManager.Role.CONTROLLER_CONNECTED, paused = false)
    )
    RemoteFileTransfer.ackWaitMsForTest = 500L

    var binaryBytesSent = 0L
    RemoteControlManager.frameSenderOverrideForTest = { raw ->
      val json = JSONObject(raw)
      RemoteFileTransfer.handleIncomingFrame(context, json.getString("t"), json)
      true
    }
    RemoteControlManager.binaryFrameSenderOverrideForTest = { packet ->
      val decoded = RemoteFileTransfer.decodeBinaryChunk(packet)
      if (decoded != null) binaryBytesSent += decoded.second.size
      RemoteFileTransfer.handleIncomingBinary(context, packet)
      true
    }

    assertTrue(RemoteFileTransfer.sendFileOrFolderSyncForTest(context, srcFile))
    assertTrue(RemoteFileTransfer.awaitIdleForTest())

    assertEquals(
      "Expected sender to transmit only remaining 100 KiB after verified prefix resume",
      (payload.size - existingPrefixLen).toLong(),
      binaryBytesSent,
    )
    val received = File(downloadDir, "resume_me.bin")
    assertTrue(received.exists())
    assertArrayEquals(payload, received.readBytes())
    assertFalse("Part file should be renamed away after completion", partFile.exists())
  }

  @Test
  fun corruptedSha256_isRejectedAndDeleted() {
    val id = "badsha1"
    val f0 = JSONObject()
      .put("t", "f0")
      .put("id", id)
      .put("name", "corrupt.bin")
      .put("dir", false)
      .put("size", 4L)
    RemoteFileTransfer.handleIncomingFrame(context, "f0", f0)
    val chunk = RemoteFileTransfer.encodeBinaryChunk(id, byteArrayOf(1, 2, 3, 4), 4)
    RemoteFileTransfer.handleIncomingBinary(context, chunk)
    RemoteFileTransfer.handleIncomingFrame(
      context,
      "f2",
      JSONObject().put("t", "f2").put("id", id).put("sha256", "0000000000000000000000000000000000000000000000000000000000000000"),
    )
    assertTrue(RemoteFileTransfer.awaitIdleForTest())
    assertFalse("Corrupted file must not be saved", File(downloadDir, "corrupt.bin").exists())
    assertFalse("Corrupted part file must be deleted", File(downloadDir, ".corrupt.bin.$id.meridian_part").exists())
  }

  @Test
  fun receiverCancelActiveIncomingTransfer_deletesPartialAndNotifiesSender() {
    val sentFrames = mutableListOf<String>()
    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(role = RemoteControlManager.Role.HOST_CONNECTED, paused = false)
    )
    RemoteControlManager.frameSenderOverrideForTest = { raw ->
      sentFrames.add(raw)
      true
    }
    val id = "rcvcanc1"
    RemoteFileTransfer.handleIncomingFrame(
      context,
      "f0",
      JSONObject().put("t", "f0").put("id", id).put("name", "big.iso").put("size", 500_000L),
    )
    RemoteFileTransfer.handleIncomingBinary(context, RemoteFileTransfer.encodeBinaryChunk(id, ByteArray(2048) { 9 }, 2048))
    assertTrue(RemoteFileTransfer.hasActiveIncomingTransfer())

    assertTrue(RemoteFileTransfer.cancelActiveIncomingTransfer(context))
    assertTrue(RemoteFileTransfer.awaitIdleForTest())
    assertFalse(RemoteFileTransfer.hasActiveIncomingTransfer())
    assertFalse(File(downloadDir, ".big.iso.$id.meridian_part").exists())
    assertTrue(
      "Receiver cancel must notify sender with f_cancel",
      sentFrames.any { JSONObject(it).optString("t") == "f_cancel" && JSONObject(it).optString("id") == id },
    )
  }

  @Test
  fun directFolderTransfer_createsZeroZipInCacheDir() {
    val folder = File(tempRoot, "NoZipFolder").apply { mkdirs() }
    File(folder, "a.txt").writeText("alpha")
    File(folder, "sub").apply { mkdirs() }
    File(folder, "sub/b.txt").writeText("beta")

    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(role = RemoteControlManager.Role.HOST_CONNECTED, paused = false)
    )
    val beforeZips = context.cacheDir.listFiles { f -> f.name.endsWith(".zip") }?.size ?: 0
    RemoteControlManager.frameSenderOverrideForTest = { raw ->
      val json = JSONObject(raw)
      RemoteFileTransfer.handleIncomingFrame(context, json.getString("t"), json)
      true
    }
    RemoteControlManager.binaryFrameSenderOverrideForTest = { packet ->
      RemoteFileTransfer.handleIncomingBinary(context, packet)
      true
    }

    assertTrue(RemoteFileTransfer.sendFileOrFolderSyncForTest(context, folder))
    assertTrue(RemoteFileTransfer.awaitIdleForTest())

    val afterZips = context.cacheDir.listFiles { f -> f.name.endsWith(".zip") }?.size ?: 0
    assertEquals("Direct folder transfer must not create zip files in cacheDir", beforeZips, afterZips)
    assertEquals("alpha", File(downloadDir, "NoZipFolder/a.txt").readText())
    assertEquals("beta", File(downloadDir, "NoZipFolder/sub/b.txt").readText())
  }

  @Test
  fun trustedDevicesStore_crudAndModeUpdate() {
    RemoteTrustedDevices.clearAll(context)
    assertTrue(RemoteTrustedDevices.list(context).isEmpty())

    RemoteTrustedDevices.upsert(context, "dev_mom", "Máy Mẹ", RemoteSessionMode.FULL)
    RemoteTrustedDevices.upsert(context, "dev_tech", "Máy Kỹ Thuật", RemoteSessionMode.VIEW_ONLY)
    assertEquals(2, RemoteTrustedDevices.list(context).size)
    assertEquals(RemoteSessionMode.FULL, RemoteTrustedDevices.find(context, "dev_mom")?.mode)
    assertEquals(RemoteSessionMode.VIEW_ONLY, RemoteTrustedDevices.find(context, "dev_tech")?.mode)

    RemoteTrustedDevices.updateMode(context, "dev_tech", RemoteSessionMode.CONTROL_ONLY)
    assertEquals(RemoteSessionMode.CONTROL_ONLY, RemoteTrustedDevices.find(context, "dev_tech")?.mode)

    RemoteTrustedDevices.remove(context, "dev_mom")
    assertEquals(1, RemoteTrustedDevices.list(context).size)
    assertTrue(RemoteTrustedDevices.find(context, "dev_mom") == null)

    RemoteTrustedDevices.clearAll(context)
    assertTrue(RemoteTrustedDevices.list(context).isEmpty())
  }

  @Test
  fun sessionModes_enforceControlAndFileTransferRestrictions() {
    val frames = mutableListOf<String>()
    RemoteControlManager.frameSenderOverrideForTest = { f -> frames.add(f); true }
    val sample = File(tempRoot, "mode_test.txt").apply { writeText("hello") }

    // VIEW_ONLY: blocks gestures, explore, and file transfer
    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(
        role = RemoteControlManager.Role.CONTROLLER_CONNECTED,
        paused = false,
        sessionMode = RemoteSessionMode.VIEW_ONLY,
      )
    )
    assertFalse(RemoteControlManager.isControlAllowed())
    assertFalse(RemoteControlManager.isFileTransferAllowed())
    assertFalse(RemoteControlManager.sendRawGesture(4))
    assertFalse(RemoteControlManager.sendExplore(0.5f, 0.5f))
    assertFalse(RemoteFileTransfer.sendFileOrFolderSyncForTest(context, sample))
    assertTrue(frames.isEmpty())

    // CONTROL_ONLY: allows gestures & explore, blocks file transfer
    RemoteControlManager.setStateForTest(
      RemoteControlManager.UiState(
        role = RemoteControlManager.Role.CONTROLLER_CONNECTED,
        paused = false,
        sessionMode = RemoteSessionMode.CONTROL_ONLY,
      )
    )
    assertTrue(RemoteControlManager.isControlAllowed())
    assertFalse(RemoteControlManager.isFileTransferAllowed())
    assertTrue(RemoteControlManager.sendRawGesture(4))
    assertTrue(RemoteControlManager.sendExplore(0.5f, 0.5f))
    assertFalse(RemoteFileTransfer.sendFileOrFolderSyncForTest(context, sample))
    assertEquals(2, frames.size)
  }
}
