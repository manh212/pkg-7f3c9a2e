package com.google.android.accessibility.talkback.remotecontrol

import android.content.Context
import android.util.Log
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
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
 * - "ro": SDP offer (Controller -> Host)
 * - "ra": SDP answer (Host -> Controller)
 * - "ri": Trickle ICE candidate (bidirectional)
 *
 * Opens two reliable, ordered DataChannels:
 * - "ctrl": gestures, touch exploration, speech, feedback mirror, keyboard (ultra-low latency)
 * - "file": bidirectional raw-binary file & folder transfers (isolated from control/TTS)
 *
 * Supports automatic ICE restart on network switch (Wi-Fi <-> 4G/5G) and transparent WebSocket
 * fallback if NAT/firewall blocks direct P2P or native WebRTC libraries are unavailable.
 */
object RemoteP2PTransport {
  private const val TAG = "RemoteP2PTransport"
  private const val MAX_FILE_BUFFER_BYTES = 1_500_000L

  private val executor = Executors.newSingleThreadExecutor()
  private val initialized = AtomicBoolean(false)
  private val factoryFailed = AtomicBoolean(false)

  @Volatile private var factory: PeerConnectionFactory? = null
  @Volatile private var peerConnection: PeerConnection? = null
  @Volatile private var ctrlChannel: DataChannel? = null
  @Volatile private var fileChannel: DataChannel? = null
  private data class FileEndpoint(val owner: Any, val channel: DataChannel)
  @Volatile private var fileEndpoint: FileEndpoint? = null
  @Volatile private var activeAttempt: Any? = null
  @Volatile private var peerOwner: Any? = null

  internal class FileLane(
    val send: (String) -> Boolean,
    val sendBinary: (ByteArray) -> Boolean,
    val waitForBuffer: () -> Unit,
  )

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
        var spins = 0
        while (runCatching { active() && ch.bufferedAmount() > MAX_FILE_BUFFER_BYTES }.getOrDefault(false) &&
          spins < 200) {
          runCatching { Thread.sleep(5L) }
          spins++
        }
      },
    )
  }

  @Volatile private var signalSender: ((String) -> Unit)? = null
  @Volatile private var frameReceiver: ((String) -> Unit)? = null
  @Volatile private var binaryFrameReceiver: ((ByteArray) -> Unit)? = null
  @Volatile private var stateListener: ((Boolean) -> Unit)? = null
  @Volatile private var iceDisconnectedListener: (() -> Unit)? = null
  @Volatile private var ctrlOpen: Boolean = false
  @Volatile private var fileOpen: Boolean = false

  private val iceServers = listOf(
    PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
    PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
    PeerConnection.IceServer.builder("stun:stun2.l.google.com:19302").createIceServer(),
    PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
  )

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
      closeLocked(notifyState = false)
      signalSender = sendSignal
      frameReceiver = onFrame
      binaryFrameReceiver = onBinaryFrame
      stateListener = onP2pStateChanged
      iceDisconnectedListener = onIceDisconnected
      val attempt = Any()
      activeAttempt = attempt
      peerOwner = owner
      val pc = createPeerConnection(app, owner, attempt, sendSignal, onFrame, onBinaryFrame) ?: return@execute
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
  }

  fun handleOffer(
    context: Context,
    owner: Any,
    sdpText: String,
    sendSignal: (String) -> Unit,
    onFrame: (String) -> Unit,
    onBinaryFrame: (ByteArray) -> Unit = {},
    onP2pStateChanged: (Boolean) -> Unit,
    onIceDisconnected: () -> Unit = {},
  ) {
    val app = context.applicationContext
    executor.execute {
      closeLocked(notifyState = false)
      signalSender = sendSignal
      frameReceiver = onFrame
      binaryFrameReceiver = onBinaryFrame
      stateListener = onP2pStateChanged
      iceDisconnectedListener = onIceDisconnected
      val attempt = Any()
      activeAttempt = attempt
      peerOwner = owner
      val pc = createPeerConnection(app, owner, attempt, sendSignal, onFrame, onBinaryFrame) ?: return@execute
      peerConnection = pc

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
    var spins = 0
    while (fileOpen && ch.state() == DataChannel.State.OPEN &&
      ch.bufferedAmount() > MAX_FILE_BUFFER_BYTES && spins < 200
    ) {
      runCatching { Thread.sleep(5L) }
      spins++
    }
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
    val config = PeerConnection.RTCConfiguration(iceServers).apply {
      sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
      continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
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
          if (newState == PeerConnection.IceConnectionState.FAILED ||
            newState == PeerConnection.IceConnectionState.DISCONNECTED ||
            newState == PeerConnection.IceConnectionState.CLOSED
          ) {
            val wasOpen = ctrlOpen
            ctrlOpen = false
            fileOpen = false
            if (wasOpen) {
              stateListener?.invoke(false)
            }
            if (newState == PeerConnection.IceConnectionState.FAILED ||
              newState == PeerConnection.IceConnectionState.DISCONNECTED
            ) {
              iceDisconnectedListener?.invoke()
            }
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
        override fun onBufferedAmountChange(previousAmount: Long) {}

        override fun onStateChange() {
          if (activeAttempt !== attempt || (if (isFile) fileChannel else ctrlChannel) !== dc) return
          val open = dc.state() == DataChannel.State.OPEN
          if (isFile) {
            fileOpen = open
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
