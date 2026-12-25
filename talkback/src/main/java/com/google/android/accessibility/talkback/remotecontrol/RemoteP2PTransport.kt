package com.google.android.accessibility.talkback.remotecontrol

import android.content.Context
import android.util.Log
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription

/**
 * Direct phone-to-phone WebRTC DataChannel transport for Meridian Remote Control.
 *
 * Uses the existing VPS WebSocket strictly for lightweight SDP/ICE handshake signaling:
 * - "ro": SDP offer (Controller -> Host, with optional "ice_re": true for in-place ICE restart)
 * - "ra": SDP answer (Host -> Controller)
 * - "ri": Trickle ICE candidate (bidirectional)
 *
 * Opens two reliable, ordered DataChannels:
 * - "ctrl": gestures, touch exploration, speech, feedback mirror, keyboard (ultra-low latency)
 * - "file": bidirectional raw-binary file & folder transfers (isolated from control/TTS)
 *
 * Features:
 * - True in-place WebRTC ICE restart on network switch (preserves active file transfers).
 * - Optional server-provided TURN relay servers (used automatically only when STUN fails).
 * - Event-driven backpressure via DataChannel.Observer.onBufferedAmountChange.
 */
object RemoteP2PTransport {
  private const val TAG = "RemoteP2PTransport"
  private const val MAX_FILE_BUFFER_BYTES = 1_500_000L
  private const val LOW_FILE_BUFFER_BYTES = 512_000L
  private const val BUFFER_WAIT_TIMEOUT_MS = 30_000L

  internal data class IceServerSpec(
    val urls: List<String>,
    val username: String = "",
    val credential: String = "",
  )

  private val executor = Executors.newSingleThreadExecutor()
  private val initialized = AtomicBoolean(false)
  private val factoryFailed = AtomicBoolean(false)
  private val fileBufferLock = Object()

  @Volatile private var factory: PeerConnectionFactory? = null
  @Volatile private var peerConnection: PeerConnection? = null
  @Volatile private var ctrlChannel: DataChannel? = null
  @Volatile private var fileChannel: DataChannel? = null
  private data class FileEndpoint(val owner: Any, val channel: DataChannel)
  @Volatile private var fileEndpoint: FileEndpoint? = null
  @Volatile private var activeAttempt: Any? = null
  @Volatile private var peerOwner: Any? = null
  @Volatile private var extraIceServerSpecs: List<IceServerSpec> = emptyList()

  internal class FileLane(
    val send: (String) -> Boolean,
    val sendBinary: (ByteArray) -> Boolean,
    val waitForBuffer: () -> Unit,
  )

  internal fun parseIceServerSpecs(iceArray: JSONArray?): List<IceServerSpec> {
    if (iceArray == null || iceArray.length() == 0) return emptyList()
    val result = mutableListOf<IceServerSpec>()
    for (i in 0 until iceArray.length()) {
      val obj = iceArray.optJSONObject(i) ?: continue
      val urls = mutableListOf<String>()
      val arr = obj.optJSONArray("urls")
      if (arr != null) {
        for (j in 0 until arr.length()) {
          val u = arr.optString(j).trim()
          if (u.isNotEmpty()) urls.add(u)
        }
      } else {
        val single = obj.optString("urls").trim()
        if (single.isNotEmpty()) urls.add(single)
      }
      if (urls.isEmpty()) continue
      result.add(
        IceServerSpec(
          urls = urls,
          username = obj.optString("username", "").trim(),
          credential = obj.optString("credential", "").trim(),
        )
      )
    }
    return result
  }

  internal fun setExtraIceServers(specs: List<IceServerSpec>) {
    extraIceServerSpecs = specs
  }

  internal fun getExtraIceServersForTest(): List<IceServerSpec> = extraIceServerSpecs

  internal fun openFileLane(owner: Any): FileLane? {
    val endpoint = fileEndpoint ?: return null
    val ch = endpoint.channel
    if (endpoint.owner !== owner || fileChannel !== ch ||
      !runCatching { isFileOpen() }.getOrDefault(false)) return null
    fun active(): Boolean = fileEndpoint === endpoint && fileChannel === ch && isFileOpen()
    return FileLane(
      send = { frame ->
        runCatching {
          active() && ch.send(DataChannel.Buffer(ByteBuffer.wrap(frame.toByteArray(StandardCharsets.UTF_8)), false))
        }.getOrDefault(false)
      },
      sendBinary = { packet ->
        runCatching {
          active() && ch.send(DataChannel.Buffer(ByteBuffer.wrap(packet), true))
        }.getOrDefault(false)
      },
      waitForBuffer = {
        waitForChannelBuffer(ch) { active() }
      },
    )
  }

  private fun waitForChannelBuffer(ch: DataChannel, isActive: () -> Boolean) {
    val deadline = System.currentTimeMillis() + BUFFER_WAIT_TIMEOUT_MS
    synchronized(fileBufferLock) {
      while (runCatching { isActive() && ch.bufferedAmount() > MAX_FILE_BUFFER_BYTES }.getOrDefault(false)) {
        val remaining = deadline - System.currentTimeMillis()
        if (remaining <= 0L) break
        runCatching { fileBufferLock.wait(minOf(remaining, 250L)) }
      }
    }
  }

  private fun notifyFileBufferWaiters() {
    synchronized(fileBufferLock) {
      fileBufferLock.notifyAll()
    }
  }

  @Volatile private var signalSender: ((String) -> Unit)? = null
  @Volatile private var frameReceiver: ((String) -> Unit)? = null
  @Volatile private var binaryFrameReceiver: ((ByteArray) -> Unit)? = null
  @Volatile private var stateListener: ((Boolean) -> Unit)? = null
  @Volatile private var iceDisconnectedListener: (() -> Unit)? = null
  @Volatile private var ctrlOpen: Boolean = false
  @Volatile private var fileOpen: Boolean = false

  private val defaultStunUrls = listOf(
    "stun:stun.l.google.com:19302",
    "stun:stun1.l.google.com:19302",
    "stun:stun2.l.google.com:19302",
    "stun:stun.cloudflare.com:3478",
  )

  private fun buildIceServers(): List<PeerConnection.IceServer> {
    val servers = mutableListOf<PeerConnection.IceServer>()
    for (stun in defaultStunUrls) {
      servers.add(PeerConnection.IceServer.builder(stun).createIceServer())
    }
    for (spec in extraIceServerSpecs) {
      val builder = PeerConnection.IceServer.builder(spec.urls)
      if (spec.username.isNotEmpty()) builder.setUsername(spec.username)
      if (spec.credential.isNotEmpty()) builder.setPassword(spec.credential)
      servers.add(builder.createIceServer())
    }
    return servers
  }

  fun isCtrlOpen(): Boolean = ctrlOpen && ctrlChannel?.state() == DataChannel.State.OPEN

  fun isFileOpen(): Boolean = fileOpen && fileChannel?.state() == DataChannel.State.OPEN

  fun startOffer(
    context: Context,
    owner: Any,
    sendSignal: (String) -> Unit,
    onFrame: (String) -> Unit,
    onBinaryFrame: (ByteArray) -> Unit = {},
    onP2pStateChanged: (Boolean) -> Unit,
    onIceDisconnected: () -> Unit = {},
  ) {
    val app = context.applicationContext
    executor.execute {
      startFreshOfferLocked(app, owner, sendSignal, onFrame, onBinaryFrame, onP2pStateChanged, onIceDisconnected)
    }
  }

  /**
   * Performs an in-place WebRTC ICE restart on the active PeerConnection without tearing down
   * existing DataChannels (keeping in-flight file transfers alive across Wi-Fi <-> 4G switches).
   * Falls back to a fresh PeerConnection offer if no usable PeerConnection exists.
   */
  fun restartIce(
    context: Context,
    owner: Any,
    sendSignal: (String) -> Unit,
    onFrame: (String) -> Unit,
    onBinaryFrame: (ByteArray) -> Unit = {},
    onP2pStateChanged: (Boolean) -> Unit,
    onIceDisconnected: () -> Unit = {},
  ) {
    val app = context.applicationContext
    executor.execute {
      val existingPc = peerConnection
      val existingAttempt = activeAttempt
      val canRestartInPlace = existingPc != null &&
        existingAttempt != null &&
        peerOwner === owner &&
        runCatching {
          existingPc.signalingState() != PeerConnection.SignalingState.CLOSED &&
            existingPc.iceConnectionState() != PeerConnection.IceConnectionState.CLOSED
        }.getOrDefault(false)

      if (!canRestartInPlace) {
        startFreshOfferLocked(app, owner, sendSignal, onFrame, onBinaryFrame, onP2pStateChanged, onIceDisconnected)
        return@execute
      }

      signalSender = sendSignal
      frameReceiver = onFrame
      binaryFrameReceiver = onBinaryFrame
      stateListener = onP2pStateChanged
      iceDisconnectedListener = onIceDisconnected

      val constraints = MediaConstraints().apply {
        mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
      }
      existingPc!!.createOffer(
        object : SimpleSdpObserver() {
          override fun onCreateSuccess(sdp: SessionDescription) {
            executor.execute {
              if (activeAttempt !== existingAttempt || peerConnection !== existingPc) return@execute
              existingPc.setLocalDescription(
                object : SimpleSdpObserver() {
                  override fun onSetSuccess() {
                    val payload = JSONObject()
                      .put("t", "ro")
                      .put("s", sdp.description)
                      .put("ice_re", true)
                      .toString()
                    if (activeAttempt === existingAttempt) sendSignal(payload)
                  }
                },
                sdp,
              )
            }
          }

          override fun onCreateFailure(error: String?) {
            super.onCreateFailure(error)
            executor.execute {
              if (peerOwner === owner) {
                startFreshOfferLocked(app, owner, sendSignal, onFrame, onBinaryFrame, onP2pStateChanged, onIceDisconnected)
              }
            }
          }
        },
        constraints,
      )
    }
  }

  private fun startFreshOfferLocked(
    app: Context,
    owner: Any,
    sendSignal: (String) -> Unit,
    onFrame: (String) -> Unit,
    onBinaryFrame: (ByteArray) -> Unit,
    onP2pStateChanged: (Boolean) -> Unit,
    onIceDisconnected: () -> Unit,
  ) {
    closeLocked(notifyState = false)
    signalSender = sendSignal
    frameReceiver = onFrame
    binaryFrameReceiver = onBinaryFrame
    stateListener = onP2pStateChanged
    iceDisconnectedListener = onIceDisconnected
    val attempt = Any()
    activeAttempt = attempt
    peerOwner = owner
    val pc = createPeerConnection(app, owner, attempt, sendSignal, onFrame, onBinaryFrame) ?: return
    peerConnection = pc

    val ctrlInit = DataChannel.Init().apply { ordered = true }
    val fileInit = DataChannel.Init().apply { ordered = true }
    attachChannel(pc.createDataChannel("ctrl", ctrlInit), false, owner, attempt, onFrame, onBinaryFrame)
    attachChannel(pc.createDataChannel("file", fileInit), true, owner, attempt, onFrame, onBinaryFrame)

    val constraints = MediaConstraints().apply {
      mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
    }
    pc.createOffer(
      object : SimpleSdpObserver() {
        override fun onCreateSuccess(sdp: SessionDescription) {
          executor.execute {
            if (activeAttempt !== attempt) return@execute
            val currentPc = peerConnection ?: return@execute
            currentPc.setLocalDescription(
              object : SimpleSdpObserver() {
                override fun onSetSuccess() {
                  val payload = JSONObject()
                    .put("t", "ro")
                    .put("s", sdp.description)
                    .toString()
                  if (activeAttempt === attempt) sendSignal(payload)
                }
              },
              sdp,
            )
          }
        }
      },
      constraints,
    )
  }

  fun handleOffer(
    context: Context,
    owner: Any,
    sdpText: String,
    isIceRestart: Boolean = false,
    sendSignal: (String) -> Unit,
    onFrame: (String) -> Unit,
    onBinaryFrame: (ByteArray) -> Unit = {},
    onP2pStateChanged: (Boolean) -> Unit,
    onIceDisconnected: () -> Unit = {},
  ) {
    val app = context.applicationContext
    executor.execute {
      val existingPc = peerConnection
      val existingAttempt = activeAttempt
      val canAnswerInPlace = isIceRestart &&
        existingPc != null &&
        existingAttempt != null &&
        peerOwner === owner &&
        runCatching {
          existingPc.signalingState() != PeerConnection.SignalingState.CLOSED &&
            existingPc.iceConnectionState() != PeerConnection.IceConnectionState.CLOSED
        }.getOrDefault(false)

      val attempt: Any
      val pc: PeerConnection
      if (canAnswerInPlace) {
        signalSender = sendSignal
        frameReceiver = onFrame
        binaryFrameReceiver = onBinaryFrame
        stateListener = onP2pStateChanged
        iceDisconnectedListener = onIceDisconnected
        attempt = existingAttempt!!
        pc = existingPc!!
      } else {
        closeLocked(notifyState = false)
        signalSender = sendSignal
        frameReceiver = onFrame
        binaryFrameReceiver = onBinaryFrame
        stateListener = onP2pStateChanged
        iceDisconnectedListener = onIceDisconnected
        attempt = Any()
        activeAttempt = attempt
        peerOwner = owner
        pc = createPeerConnection(app, owner, attempt, sendSignal, onFrame, onBinaryFrame) ?: return@execute
        peerConnection = pc
      }

      val offer = SessionDescription(SessionDescription.Type.OFFER, sdpText)
      pc.setRemoteDescription(
        object : SimpleSdpObserver() {
          override fun onSetSuccess() {
            executor.execute {
              if (activeAttempt !== attempt) return@execute
              val currentPc = peerConnection ?: return@execute
              currentPc.createAnswer(
                object : SimpleSdpObserver() {
                  override fun onCreateSuccess(sdp: SessionDescription) {
                    executor.execute {
                      if (activeAttempt !== attempt) return@execute
                      val p = peerConnection ?: return@execute
                      p.setLocalDescription(
                        object : SimpleSdpObserver() {
                          override fun onSetSuccess() {
                            val payload = JSONObject()
                              .put("t", "ra")
                              .put("s", sdp.description)
                              .toString()
                            if (activeAttempt === attempt) sendSignal(payload)
                          }
                        },
                        sdp,
                      )
                    }
                  }
                },
                MediaConstraints(),
              )
            }
          }
        },
        offer,
      )
    }
  }

  fun handleAnswer(owner: Any, sdpText: String) {
    executor.execute {
      if (peerOwner !== owner) return@execute
      val pc = peerConnection ?: return@execute
      val answer = SessionDescription(SessionDescription.Type.ANSWER, sdpText)
      pc.setRemoteDescription(SimpleSdpObserver(), answer)
    }
  }

  fun handleIceCandidate(owner: Any, sdpMid: String, sdpMLineIndex: Int, candidate: String) {
    executor.execute {
      if (peerOwner !== owner) return@execute
      val pc = peerConnection ?: return@execute
      runCatching {
        pc.addIceCandidate(IceCandidate(sdpMid, sdpMLineIndex, candidate))
      }
    }
  }

  fun sendCtrl(frame: String): Boolean {
    val ch = ctrlChannel ?: return false
    if (!ctrlOpen || ch.state() != DataChannel.State.OPEN) return false
    return runCatching {
      val bytes = frame.toByteArray(StandardCharsets.UTF_8)
      ch.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
    }.getOrDefault(false)
  }

  fun sendFile(frame: String): Boolean {
    val ch = fileChannel ?: return false
    if (!fileOpen || ch.state() != DataChannel.State.OPEN) return false
    return runCatching {
      val bytes = frame.toByteArray(StandardCharsets.UTF_8)
      ch.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
    }.getOrDefault(false)
  }

  fun waitForFileBuffer() {
    val ch = fileChannel ?: return
    waitForChannelBuffer(ch) { fileOpen && ch.state() == DataChannel.State.OPEN }
  }

  fun close() {
    executor.execute { closeLocked(notifyState = true) }
  }

  private fun closeLocked(notifyState: Boolean) {
    activeAttempt = null
    peerOwner = null
    fileEndpoint = null
    val wasOpen = ctrlOpen
    ctrlOpen = false
    fileOpen = false
    notifyFileBufferWaiters()
    runCatching { ctrlChannel?.close() }
    runCatching { ctrlChannel?.dispose() }
    ctrlChannel = null
    runCatching { fileChannel?.close() }
    runCatching { fileChannel?.dispose() }
    fileChannel = null
    runCatching { peerConnection?.close() }
    runCatching { peerConnection?.dispose() }
    peerConnection = null
    if (notifyState && wasOpen) {
      stateListener?.invoke(false)
    }
  }

  private fun ensureFactory(app: Context): PeerConnectionFactory? {
    if (factoryFailed.get()) return null
    factory?.let { return it }
    return try {
      if (initialized.compareAndSet(false, true)) {
        val opts = PeerConnectionFactory.InitializationOptions.builder(app)
          .setEnableInternalTracer(false)
          .createInitializationOptions()
        PeerConnectionFactory.initialize(opts)
      }
      PeerConnectionFactory.builder().createPeerConnectionFactory().also { factory = it }
    } catch (t: Throwable) {
      factoryFailed.set(true)
      Log.w(TAG, "WebRTC P2P unavailable; falling back to VPS WebSocket", t)
      null
    }
  }

  private fun createPeerConnection(
    app: Context,
    owner: Any,
    attempt: Any,
    sendSignal: (String) -> Unit,
    onFrame: (String) -> Unit,
    onBinaryFrame: (ByteArray) -> Unit,
  ): PeerConnection? {
    val f = ensureFactory(app) ?: return null
    val config = PeerConnection.RTCConfiguration(buildIceServers()).apply {
      sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
      continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
      // ALL lets ICE prefer direct host/srflx (STUN) candidates and only use TURN relay when STUN fails.
      iceTransportsType = PeerConnection.IceTransportsType.ALL
    }
    return f.createPeerConnection(
      config,
      object : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) {
          val payload = JSONObject()
            .put("t", "ri")
            .put("m", candidate.sdpMid ?: "")
            .put("i", candidate.sdpMLineIndex)
            .put("c", candidate.sdp ?: "")
            .toString()
          if (activeAttempt === attempt) sendSignal(payload)
        }

        override fun onDataChannel(dc: DataChannel) {
          val isFile = dc.label() == "file"
          attachChannel(dc, isFile, owner, attempt, onFrame, onBinaryFrame)
        }

        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState) {
          if (activeAttempt !== attempt) return
          when (newState) {
            PeerConnection.IceConnectionState.CONNECTED,
            PeerConnection.IceConnectionState.COMPLETED -> {
              val cOpen = ctrlChannel?.state() == DataChannel.State.OPEN
              val fOpen = fileChannel?.state() == DataChannel.State.OPEN
              val prevCtrl = ctrlOpen
              ctrlOpen = cOpen
              fileOpen = fOpen
              if (prevCtrl != cOpen) {
                stateListener?.invoke(cOpen)
              }
            }
            PeerConnection.IceConnectionState.DISCONNECTED -> {
              // Transient network glitch: trigger in-place ICE restart without tearing down file channel.
              iceDisconnectedListener?.invoke()
            }
            PeerConnection.IceConnectionState.FAILED,
            PeerConnection.IceConnectionState.CLOSED -> {
              val wasOpen = ctrlOpen
              ctrlOpen = false
              fileOpen = false
              notifyFileBufferWaiters()
              if (wasOpen) {
                stateListener?.invoke(false)
              }
              if (newState == PeerConnection.IceConnectionState.FAILED) {
                iceDisconnectedListener?.invoke()
              }
            }
            else -> {}
          }
        }

        override fun onSignalingChange(s: PeerConnection.SignalingState) {}
        override fun onIceConnectionReceivingChange(b: Boolean) {}
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
        override fun onAddStream(stream: MediaStream) {}
        override fun onRemoveStream(stream: MediaStream) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {}
      },
    )
  }

  private fun attachChannel(
    dc: DataChannel,
    isFile: Boolean,
    owner: Any,
    attempt: Any,
    onFrame: (String) -> Unit,
    onBinaryFrame: (ByteArray) -> Unit,
  ) {
    if (activeAttempt !== attempt) return
    if (isFile) {
      fileChannel = dc
      fileEndpoint = FileEndpoint(owner, dc)
    } else {
      ctrlChannel = dc
    }
    dc.registerObserver(
      object : DataChannel.Observer {
        override fun onBufferedAmountChange(previousAmount: Long) {
          if (!isFile || activeAttempt !== attempt || fileChannel !== dc) return
          if (runCatching { dc.bufferedAmount() <= LOW_FILE_BUFFER_BYTES }.getOrDefault(true)) {
            notifyFileBufferWaiters()
          }
        }

        override fun onStateChange() {
          if (activeAttempt !== attempt || (if (isFile) fileChannel else ctrlChannel) !== dc) return
          val open = dc.state() == DataChannel.State.OPEN
          if (isFile) {
            fileOpen = open
            if (!open) notifyFileBufferWaiters()
          } else {
            val prev = ctrlOpen
            ctrlOpen = open
            if (prev != open) {
              stateListener?.invoke(open)
            }
          }
        }

        override fun onMessage(buffer: DataChannel.Buffer) {
          if (activeAttempt !== attempt || (if (isFile) fileChannel else ctrlChannel) !== dc) return
          val data = buffer.data
          val bytes = ByteArray(data.remaining())
          data.get(bytes)
          if (buffer.binary) {
            onBinaryFrame(bytes)
          } else {
            val text = String(bytes, StandardCharsets.UTF_8)
            onFrame(text)
          }
        }
      },
    )
  }

  private open class SimpleSdpObserver : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {
      Log.w(TAG, "SDP create failure: $error")
    }
    override fun onSetFailure(error: String?) {
      Log.w(TAG, "SDP set failure: $error")
    }
  }
}
