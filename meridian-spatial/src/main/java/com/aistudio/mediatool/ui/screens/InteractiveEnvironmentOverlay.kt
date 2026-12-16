package com.aistudio.mediatool.ui.screens

import android.content.Context
import androidx.compose.runtime.key
import com.aistudio.mediatool.MusicPlaybackRoom
import com.aistudio.mediatool.RoomQueueEngine
import com.aistudio.mediatool.core.spatial.environment.RoomListenerPoses
import com.aistudio.mediatool.core.spatial.environment.RoomSpeakerLayouts
import androidx.activity.result.contract.ActivityResultContracts
import com.aistudio.mediatool.core.spatial.environment.EnvironmentFileBrowser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import com.aistudio.mediatool.core.FileExportManager
import com.aistudio.mediatool.core.SettingsManager
import com.aistudio.mediatool.core.spatial.environment.EnvironmentAudioExporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import com.aistudio.mediatool.core.DocumentUtils
import com.aistudio.mediatool.core.GetContentWithMimeTypes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import com.aistudio.mediatool.core.spatial.environment.AcousticMaterialPreset
import com.aistudio.mediatool.core.spatial.environment.EnvironmentSoundEffects
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aistudio.mediatool.core.spatial.HeadTrackingController
import com.aistudio.mediatool.core.spatial.HeadphoneEqParser
import com.aistudio.mediatool.core.spatial.HeadphoneEqPreset
import com.aistudio.mediatool.core.spatial.HeadphoneEqProfile
import com.aistudio.mediatool.core.spatial.HrtfLibrary
import com.aistudio.mediatool.core.spatial.HrtfSelection
import com.aistudio.mediatool.core.spatial.environment.EnvironmentRoomPreferences
import com.aistudio.mediatool.core.spatial.environment.EnvironmentRoomUserSettings
import com.aistudio.mediatool.core.spatial.environment.EnvironmentPlaybackBuffer
import com.aistudio.mediatool.core.spatial.environment.EnvironmentAudioPlayer
import com.aistudio.mediatool.core.spatial.environment.EnvironmentGesture
import com.aistudio.mediatool.core.spatial.environment.EnvironmentGestureBindingsStore
import com.aistudio.mediatool.core.spatial.environment.EnvironmentGestureClassifier
import com.aistudio.mediatool.core.spatial.environment.EnvironmentGestureId
import com.aistudio.mediatool.core.spatial.environment.EnvironmentRoomAction
import com.aistudio.mediatool.core.spatial.environment.EnvironmentQualityTier
import com.aistudio.mediatool.core.spatial.environment.EnvironmentSimulationOptions
import com.aistudio.mediatool.core.spatial.environment.GesturePoint
import com.aistudio.mediatool.core.spatial.environment.ListenerPose
import com.aistudio.mediatool.core.spatial.environment.RoomDimensions
import com.aistudio.mediatool.core.spatial.environment.SavedEnvironmentPreset
import com.aistudio.mediatool.core.spatial.environment.EnvironmentPresetStore
import com.aistudio.mediatool.core.spatial.environment.RoomSpeakerLayout
import com.aistudio.mediatool.core.spatial.environment.SpeakerType
import com.aistudio.mediatool.core.spatial.environment.WallObstacle
import com.aistudio.mediatool.core.spatial.environment.findCollidingWallObstacleSegment
import com.aistudio.mediatool.core.spatial.environment.findSafeListenerSpawnPose
import com.aistudio.mediatool.core.spatial.environment.findSafeStandPoseNearSource
import com.aistudio.mediatool.core.spatial.environment.monoSpeakerOffsetM
import com.aistudio.mediatool.core.spatial.environment.roomPositionInFrontOf
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.launch

private class HeadOrientationRef {
    @Volatile var yawDeg: Float = 0f
    @Volatile var pitchDeg: Float = 0f
    var lastUiYawDeg: Float = 0f
    var lastUiUpdateMs: Long = 0L
}

private enum class EnvironmentMenuState {
    ROOM,
    SPEAKER_LIST,
    SPEAKER_DETAIL,
    ENVIRONMENT_SETTINGS,
    FILE_BROWSER,
    ADD_MODE_MENU,
    SAVE_MENU,
    GESTURE_GUIDE,
    GESTURE_REBIND,
    OPTION_GUIDE,
    ROOM_EDITOR,
    ENVIRONMENT_ADVANCED,
    ROOM_MATERIAL_ADVANCED,
    SPEAKER_ADVANCED,
}

private enum class AddSpeakerModeOption(val labelVi: String) {
    MONO("Loa đơn Mono"),
    STEREO_PAIR("Cặp loa Stereo"),
}

private enum class EnvironmentSettingItem(val titleVi: String) {
    REFLECTIONS_MIX("Độ vang phòng"),
    DIRECT_MIX("Âm trực tiếp"),
    ROOM_EDITOR("Chỉnh phòng và vật liệu"),
    MOVEMENT_MODE("Kiểu di chuyển"),
    HEAD_TRACKING("Xoay theo điện thoại"),
    RECENTER_HEAD_TRACKING("Căn giữa góc xoay"),
    HRTF("HRTF"),
    HEADPHONE_EQ("Bù tai nghe"),
    LIVE_QUALITY("Chất lượng"),
    IR_DURATION("Thời lượng phản xạ"),
    PLAYBACK_BUFFER("Bộ đệm phát"),
    SIMULATION_THREADS("Luồng mô phỏng"),
    DSP_THREADS("Luồng xử lý DSP Ultra"),
    DOPPLER("Doppler"),
    ADVANCED_SETTINGS("Cài đặt nâng cao"),
    HELP("Hướng dẫn"),
}

private enum class SaveMenuOption(val labelVi: String) {
    QUICK_SAVE("Lưu"),
    MANUAL_NAME("Nhập thủ công"),
    CANCEL("Hủy"),
}

private enum class SpeakerControlItem(val titleVi: String) {
    PLAY_PAUSE("Phát hoặc tạm dừng riêng"),
    SEEK("Tua thời gian"),
    LOOP("Lặp lại"),
    VOLUME("Âm lượng"),
    SPEAKER_TYPE("Loại loa"),
    MUTE("Tắt tiếng"),
    SOLO("Nghe riêng"),
    SOURCE_WIDTH("Độ rộng nguồn âm"),
    DIRECTIVITY("Tính định hướng của loa"),
    DIRECTIVITY_POWER("Độ hẹp chùm định hướng"),
    SPEAKER_YAW("Hướng quay mặt loa"),
    SPEAKER_PITCH("Góc ngẩng cúi mặt loa"),
    TELEMETRY("Thông tin âm học"),
    MOVE_SPEAKER_HERE("Đặt loa tại vị trí của tôi"),
    TELEPORT_TO_SPEAKER("Đi tới vị trí loa này"),
    SPEAKER_ADVANCED("Cài đặt nâng cao"),
    DELETE_SPEAKER("Xóa loa này"),
    HELP("Hướng dẫn"),
}

private enum class RoomEditorItem(val titleVi: String) {
    ROOM_WIDTH("Chiều rộng phòng (X)"),
    ROOM_LENGTH("Chiều dài phòng (Y)"),
    ROOM_HEIGHT("Chiều cao trần (Z)"),
    FLOOR_MATERIAL("Vật liệu sàn"),
    CEILING_TOGGLE("Trần nhà"),
    CEILING_MATERIAL("Vật liệu trần"),
    ALL_WALLS_MATERIAL("Vật liệu tường chung"),
    NORTH_WALL("Tường Bắc"),
    SOUTH_WALL("Tường Nam"),
    EAST_WALL("Tường Đông"),
    WEST_WALL("Tường Tây"),
    ADD_WALL_OBSTACLE("Thêm vách ngăn trước mặt"),
    REMOVE_LAST_WALL("Xóa vách ngăn gần nhất"),
    ABSORPTION_LOW("Hút âm trầm"),
    ABSORPTION_MID("Hút âm trung"),
    ABSORPTION_HIGH("Hút âm cao"),
    SCATTERING("Độ tán xạ bề mặt"),
    TRANSMISSION_LOW("Xuyên âm trầm"),
    TRANSMISSION_MID("Xuyên âm trung"),
    TRANSMISSION_HIGH("Xuyên âm cao"),
    RESET_MATERIAL_COEFFS("Đặt lại hệ số vật liệu"),
    MATERIAL_ADVANCED("Cài đặt nâng cao"),
    HELP("Hướng dẫn"),
}

/**
 * Full-screen eyes-free interactive 3D Acoustic Environment (Stage 2).
 *
 * Room controls:
 * - 1-finger double tap: Play / Pause all speakers.
 * - 2-finger double tap: Open per-speaker control menu.
 * - 1-finger swipes: North/South/West/East, Z up/down, coordinates, room overview, step size, exit.
 * - 2-finger swipes: Add speaker (up), Pick up/Place speaker (down), Turn head (left/right).
 *
 * Speaker menu controls:
 * - Swipe Left/Right (1 finger): Browse speakers or browse focused speaker's controls.
 * - Swipe Up/Down (1 finger): Adjust ONLY the currently focused control (seek, volume, width, etc.).
 * - 1-finger double tap: Select speaker or trigger focused toggle/action.
 * - Swipe Down then Left (↓←) or 2-finger double tap: Return directly to the room.
 */
@Composable
internal fun InteractiveEnvironmentOverlay(
    preset: SavedEnvironmentPreset,
    song: RoomSong?,
    onSongChosen: (Uri, String) -> Unit,
    onSongPosition: (String, Long, Boolean) -> Unit,
    eqForPreset: (HeadphoneEqPreset) -> HeadphoneEqProfile,
    sofaHrtfPath: String? = null,
    headphoneEq: HeadphoneEqProfile? = null,
    headphoneEqPreset: HeadphoneEqPreset = HeadphoneEqPreset.OFF,
    customEqPath: String? = null,
    exportFormat: com.aistudio.mediatool.core.spatial.SoundstageExportFormat = com.aistudio.mediatool.core.spatial.SoundstageExportFormat.DEFAULT,
    onSofaHrtfChanged: (String?) -> Unit = {},
    onHeadphoneEqPresetChanged: (HeadphoneEqPreset) -> Unit = {},
    onClose: () -> Unit,
    hrtfLabel: String? = null,
    onExportReady: (String) -> Unit = {},
    preferQueue: Boolean = false,
    listeningOnly: Boolean = false,
    roomPlaybackEnabled: Boolean = true,
) {
    val context = LocalContext.current
    val guidePrefs = remember(context) {
        context.applicationContext.getSharedPreferences("mediatool_env_gesture_bindings", Context.MODE_PRIVATE)
    }
    val musicSession = remember(preset.id, listeningOnly, guidePrefs) {
        if (listeningOnly) RoomMusicSession(guidePrefs.getBoolean("music_room_gesture_guide_v1", false)) {
            guidePrefs.edit().putBoolean("music_room_gesture_guide_v1", true).apply()
        } else null
    }
    var showRoomGuide by remember(musicSession) { mutableStateOf(musicSession?.needsGuide == true) }
    val active by MusicPlaybackRoom.active.collectAsState()
    val shared = active?.takeIf { preferQueue && it.preset?.id == preset.id && it.player != null }
    if (preferQueue && !listeningOnly && shared == null) {
        Dialog(onDismissRequest = onClose) {
            Surface(shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Phòng ảo sẽ mở khi bài đang nghe đã sẵn sàng.")
                    TextButton(onClick = onClose) { Text("Quay lại") }
                }
            }
        }
        return
    }
    if (showRoomGuide && musicSession != null) {
        fun closeGuide(accept: Boolean) {
            musicSession.closeGuide(accept)
            showRoomGuide = false
        }
        AlertDialog(
            onDismissRequest = { closeGuide(false) },
            title = { Text("Cử chỉ phòng ảo") },
            text = {
                Text(
                    "Khi vào phòng, bạn ở chế độ chỉnh sửa. Mặc định, vuốt một ngón để di chuyển. " +
                        "Vuốt hai ngón lên để thêm loa, xuống để nhấc hoặc đặt loa.\n\n" +
                        "Chạm một lần bằng ba ngón trên sơ đồ để đổi chế độ; hai ngón để phát hoặc tạm dừng. " +
                        "Trong chế độ phát nhạc, vuốt lên để tua đi, xuống để tua lại, trái về bài trước, phải sang bài sau.\n\n" +
                        "Chạm ba lần bằng hai ngón để xem bảng cử chỉ.",
                )
            },
            confirmButton = { TextButton(onClick = { closeGuide(true) }) { Text("Đã hiểu") } },
            dismissButton = { TextButton(onClick = { closeGuide(false) }) { Text("Để sau") } },
        )
        return
    }
    var edited by remember(preset.id) { mutableStateOf(preset) }
    key(shared) {
        EnvironmentEditor(edited, song, onSongChosen, onSongPosition, eqForPreset, sofaHrtfPath, headphoneEq,
            headphoneEqPreset, customEqPath, exportFormat, onSofaHrtfChanged,
            onHeadphoneEqPresetChanged, onClose, hrtfLabel, onExportReady, shared, listeningOnly, roomPlaybackEnabled, musicSession) { edited = it }
    }
}

@Composable
private fun EnvironmentEditor(
    preset: SavedEnvironmentPreset,
    song: RoomSong?,
    onSongChosen: (Uri, String) -> Unit,
    onSongPosition: (String, Long, Boolean) -> Unit,
    eqForPreset: (HeadphoneEqPreset) -> HeadphoneEqProfile,
    sofaHrtfPath: String?,
    headphoneEq: HeadphoneEqProfile?,
    headphoneEqPreset: HeadphoneEqPreset,
    customEqPath: String?,
    exportFormat: com.aistudio.mediatool.core.spatial.SoundstageExportFormat,
    onSofaHrtfChanged: (String?) -> Unit,
    onHeadphoneEqPresetChanged: (HeadphoneEqPreset) -> Unit,
    onClose: () -> Unit,
    hrtfLabel: String?,
    onExportReady: (String) -> Unit,
    shared: RoomQueueEngine?,
    listeningOnly: Boolean,
    roomPlaybackEnabled: Boolean,
    musicSession: RoomMusicSession?,
    onEdited: (SavedEnvironmentPreset) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var safePreset by remember(preset.id) { mutableStateOf(preset.normalized()) }
    val roomDims = remember(safePreset) { RoomDimensions(safePreset.widthX, safePreset.lengthY, safePreset.heightZ) }

    // Room creation can allocate large native convolution/simulation buffers.
    // Never do it in Compose's main-thread remember calculation.
    val savedRoomSettings = remember(safePreset.id) { EnvironmentRoomPreferences.load(context, safePreset.id) }
    val engineLoad = remember(safePreset.id) {
        mutableStateOf<Result<EnvironmentAudioPlayer>?>(null)
    }
    val sharedInput = shared?.input
    val layoutOnly = listeningOnly && shared == null
    val session = remember(engineLoad) {
        RoomSongSession(if (!listeningOnly && shared == null) song
            else RoomSong.from((sharedInput?.toString() ?: song?.uriText), song?.label, song?.positionMs ?: 0L, false))
    }
    DisposableEffect(session, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) session.pause()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(engineLoad) {
        if (shared != null) return@LaunchedEffect
        var owned: EnvironmentAudioPlayer? = null
        try {
            withContext(Dispatchers.IO) {
                owned = EnvironmentAudioPlayer(
                    context = context.applicationContext,
                    initialPreset = safePreset,
                    sofaHrtfPath = sofaHrtfPath,
                    headphoneEq = headphoneEq,
                    initialOptions = savedRoomSettings.simulationOptions,
                    initialPlaybackBuffer = savedRoomSettings.playbackBuffer,
                    simulationWorkerThreads = savedRoomSettings.simulationThreads,
                    dspWorkerThreads = savedRoomSettings.dspThreads,
                    queueOwned = layoutOnly,
                    layoutOnly = layoutOnly,
                )
                val local = checkNotNull(owned)
                check(layoutOnly || local.isNativeReady) { "Không thể nạp HRTF hoặc Steam Audio ở chất lượng đã chọn." }
                if (layoutOnly) {
                    local.restoreEditableRoomLayout(RoomSpeakerLayouts.load(context, safePreset.id))
                    local.queueOnLayout = { devices -> RoomSpeakerLayouts.save(context, safePreset.id, devices) }
                }
            }
            engineLoad.value = Result.success(checkNotNull(owned))
            awaitCancellation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            engineLoad.value = Result.failure(error)
        } finally {
            // Even if the room is closed during native initialization, the completed
            // engine is disposed exactly once off Main.
            owned?.let { engine ->
                withContext(NonCancellable + Dispatchers.IO) { engine.release() }
            }
        }
    }
    val engineResult = engineLoad.value
    val player = shared?.player ?: engineResult?.getOrNull()
    if (player == null) {
        Dialog(onDismissRequest = onClose) {
            Surface(shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (engineResult == null) "Đang chuẩn bị môi trường âm thanh 3D"
                        else "Không thể mở môi trường 3D",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (engineResult == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        Text(engineResult.exceptionOrNull()?.message ?: "Hãy giải phóng bộ nhớ rồi thử lại.")
                    }
                    TextButton(onClick = onClose) { Text(if (engineResult == null) "Hủy" else "Đóng") }
                }
            }
        }
        return
    }
    val onExit: () -> Unit = {
        val first = player.placedDevices.value.firstOrNull()
        val source = session.song
        if (source != null && first != null) {
            player.getDeviceTimeSeconds(first.id)?.let { (seconds, _) ->
                onSongPosition(source.uriText, (seconds * 1000.0).toLong(), player.isPlaying.value)
            }
        }
        session.pause()
        if (shared == null) player.pauseAll()
        onClose()
    }
    val initialHrtfLabel = if (!HrtfSelection.isFile(sofaHrtfPath)) "Steam Audio mặc định"
        else hrtfLabel ?: "SOFA cá nhân"
    var activeSofaPath by remember(safePreset.id) { mutableStateOf(sofaHrtfPath) }
    var activeHrtfLabel by remember(safePreset.id) { mutableStateOf(initialHrtfLabel) }
    var hrtfOptions by remember { mutableStateOf<List<Pair<String?, String>>>(listOf(null to "Steam Audio mặc định")) }
    LaunchedEffect(Unit) {
        val entries = withContext(Dispatchers.IO) { runCatching { HrtfLibrary(context).list() }.getOrDefault(emptyList()) }
        hrtfOptions = listOf<Pair<String?, String>>(null to "Steam Audio mặc định") + entries.map { it.path to it.name }
    }
    var activeEqPreset by remember(safePreset.id) { mutableStateOf(headphoneEqPreset) }
    var activeEqProfile by remember(safePreset.id) {
        mutableStateOf(headphoneEq ?: HeadphoneEqParser.resolve(headphoneEqPreset, customEqPath))
    }
    val sfx = remember { EnvironmentSoundEffects(context) }
    val hostView = LocalView.current
    val floorMat = safePreset.floorMaterial ?: safePreset.defaultMaterial
    val isSoftFloor = !safePreset.hasFloor || floorMat == AcousticMaterialPreset.CARPET || floorMat == AcousticMaterialPreset.HEAVY_CURTAIN || floorMat == AcousticMaterialPreset.ACOUSTIC_FOAM
    val placedDevices by player.placedDevices.collectAsState()
    fun roomFeedback(action: () -> Unit) {
        if (!listeningOnly || player.placedDevices.value.isNotEmpty()) action()
    }

    val isPlaying by player.isPlaying.collectAsState()
    val playbackError by player.playbackError.collectAsState()
    LaunchedEffect(playbackError) {
        playbackError?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }
    val performanceWarning by player.performanceWarning.collectAsState()
    LaunchedEffect(performanceWarning) {
        performanceWarning?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }

    var listenerPose by remember(safePreset.id) {
        mutableStateOf(
            musicSession?.listenerPose
                ?: RoomListenerPoses.load(context, safePreset.id, roomDims, safePreset.walls),
        )
    }
    SideEffect { musicSession?.listenerPose = listenerPose }
    val latestListenerPose = rememberUpdatedState(listenerPose)
    LaunchedEffect(safePreset.id, listenerPose) {
        delay(250L)
        RoomListenerPoses.save(context, safePreset.id, listenerPose)
    }
    DisposableEffect(safePreset.id) {
        onDispose { RoomListenerPoses.save(context, safePreset.id, latestListenerPose.value) }
    }
    var musicMode by remember(musicSession) { mutableStateOf(musicSession?.mode ?: RoomMusicMode.EDIT) }
    val musicTransport = remember(context) {
        context.applicationContext.getSharedPreferences("spatial_music_transport", Context.MODE_PRIVATE)
    }
    var playbackRequested by remember(musicTransport) {
        mutableStateOf(musicTransport.getBoolean("playback_requested", false))
    }
    DisposableEffect(musicTransport, listeningOnly) {
        if (!listeningOnly) return@DisposableEffect onDispose { }
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == null || key == "playback_requested")
                playbackRequested = prefs.getBoolean("playback_requested", false)
        }
        musicTransport.registerOnSharedPreferenceChangeListener(listener)
        playbackRequested = musicTransport.getBoolean("playback_requested", false)
        onDispose { musicTransport.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var roomLayout by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var canvasLayout by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var stepMeters by remember { mutableFloatStateOf(savedRoomSettings.stepMeters) }
    var heldDeviceId by remember { mutableStateOf<String?>(null) }
    var lastNearbyDeviceId by remember { mutableStateOf<String?>(null) }
    var isLoadingDevice by remember { mutableStateOf(false) }
    var lastSpokenText by remember { mutableStateOf("") }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }

    var pendingTapFingers by remember { mutableIntStateOf(0) }
    var pendingTapCount by remember { mutableIntStateOf(0) }
    var pendingTapOnCanvas by remember { mutableStateOf(false) }
    var lastTapTimeMs by remember { mutableLongStateOf(0L) }
    var pendingTapJob by remember { mutableStateOf<Job?>(null) }
    fun resetPendingTaps() {
        pendingTapJob?.cancel()
        pendingTapJob = null
        pendingTapFingers = 0
        pendingTapCount = 0
        pendingTapOnCanvas = false
        lastTapTimeMs = 0L
    }
    var roomGestureMap by remember { mutableStateOf(EnvironmentGestureBindingsStore.load(context)) }
    val rebindChoices = EnvironmentGestureId.assignableEntries
    var rebindingAction by remember { mutableStateOf<EnvironmentRoomAction?>(null) }

    var showSaveDialog by remember { mutableStateOf(false) }
    var saveFileNameInput by remember { mutableStateOf("") }
    var isExporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableFloatStateOf(0f) }
    var exportJob by remember { mutableStateOf<Job?>(null) }
    var exportStopping by remember { mutableStateOf(false) }
    var focusedGestureIdx by remember { mutableIntStateOf(0) }
    var focusedOptionGuideIdx by remember { mutableIntStateOf(0) }
    var optionGuideReturnMenu by remember { mutableStateOf(EnvironmentMenuState.SPEAKER_LIST) }
    var focusedRoomEditorIdx by remember { mutableIntStateOf(0) }
    var focusedEnvAdvancedIdx by remember { mutableIntStateOf(0) }
    var focusedRoomMatAdvancedIdx by remember { mutableIntStateOf(0) }
    var focusedSpeakerAdvancedIdx by remember { mutableIntStateOf(0) }
    var newObstacleMaterialIdx by remember { mutableIntStateOf(1) } // default CONCRETE
    var focusedRebindIdx by remember { mutableIntStateOf(0) }
    var showStoragePermissionDialog by remember { mutableStateOf(false) }

    // Internal eyes-free file browser state
    var browserFolderKey by remember { mutableStateOf<String?>(null) }
    var browserTitle by remember { mutableStateOf("Thư mục âm thanh") }
    var browserEntries by remember { mutableStateOf<List<EnvironmentFileBrowser.Entry>>(emptyList()) }
    var focusedBrowserIdx by remember { mutableIntStateOf(0) }

    // Eyes-free 3-option save menu state (Lưu / Nhập thủ công / Hủy)
    var focusedSaveOptionIdx by remember { mutableIntStateOf(0) }
    var pendingAddUri by remember { mutableStateOf<Uri?>(null) }
    var pendingAddName by remember { mutableStateOf("") }
    var focusedAddModeIdx by remember { mutableIntStateOf(0) }

    // Eyes-free per-speaker menu state
    var menuState by remember { mutableStateOf(EnvironmentMenuState.ROOM) }
    var focusedSpeakerListIdx by remember { mutableIntStateOf(0) }
    var selectedSpeakerId by remember { mutableStateOf<String?>(null) }
    var focusedControlIdx by remember { mutableIntStateOf(0) }
    var focusedEnvSettingIdx by remember { mutableIntStateOf(0) }
    var deleteConfirmArmedForId by remember { mutableStateOf<String?>(null) }
    var liveSimOptions by remember { mutableStateOf(player.currentSimulationOptions) }
    var isSwitchingQuality by remember { mutableStateOf(false) }
    var moveRelativeToFacing by remember { mutableStateOf(savedRoomSettings.moveRelativeToFacing) }
    var headTrackingEnabled by remember { mutableStateOf(savedRoomSettings.headTrackingEnabled) }
    var playbackBuffer by remember { mutableStateOf(savedRoomSettings.playbackBuffer) }
    var simulationThreads by remember { mutableIntStateOf(savedRoomSettings.simulationThreads) }
    var dspThreads by remember { mutableIntStateOf(savedRoomSettings.dspThreads) }
    LaunchedEffect(liveSimOptions, moveRelativeToFacing, headTrackingEnabled, stepMeters, playbackBuffer, simulationThreads, dspThreads) {
        withContext(Dispatchers.IO) {
            EnvironmentRoomPreferences.save(
                context,
                EnvironmentRoomUserSettings(
                    simulationOptions = liveSimOptions,
                    moveRelativeToFacing = moveRelativeToFacing,
                    headTrackingEnabled = headTrackingEnabled,
                    stepMeters = stepMeters,
                    playbackBuffer = playbackBuffer,
                    simulationThreads = simulationThreads,
                    dspThreads = dspThreads,
                ),
                roomId = safePreset.id,
            )
        }
    }
    val headOrientationRef = remember { HeadOrientationRef() }
    var uiHeadYawDeg by remember { mutableFloatStateOf(0f) }

    fun effectiveListenerPose(
        base: ListenerPose = listenerPose,
        hYaw: Float = if (headTrackingEnabled) headOrientationRef.yawDeg else 0f,
        hPitch: Float = if (headTrackingEnabled) headOrientationRef.pitchDeg else 0f,
    ): ListenerPose = base.copy(
        yawDeg = ((base.yawDeg + hYaw) + 540f) % 360f - 180f,
        pitchDeg = hPitch.coerceIn(-85f, 85f),
    )

    fun positionInFrontOf(pose: ListenerPose, distanceM: Float): Triple<Float, Float, Float> =
        roomPositionInFrontOf(roomDims, safePreset.walls, pose, distanceM)

    fun syncHeldSpeakerWithPose(pose: ListenerPose) {
        val heldId = heldDeviceId ?: return
        val (hx, hy, hz) = positionInFrontOf(pose, 0.4f)
        player.moveDevice(heldId, hx, hy, hz)
    }

    val headTracker = remember(player) {
        HeadTrackingController(context) { yawDeg, pitchDeg ->
            headOrientationRef.yawDeg = yawDeg
            headOrientationRef.pitchDeg = pitchDeg
            player.updateListenerPose(
                listenerPose.copy(
                    yawDeg = ((listenerPose.yawDeg + yawDeg) + 540f) % 360f - 180f,
                    pitchDeg = pitchDeg.coerceIn(-85f, 85f),
                ),
            )
            if (menuState == EnvironmentMenuState.ROOM) {
                val nowMs = System.currentTimeMillis()
                if (nowMs - headOrientationRef.lastUiUpdateMs >= 50L &&
                    abs(yawDeg - headOrientationRef.lastUiYawDeg) >= 1.5f
                ) {
                    headOrientationRef.lastUiUpdateMs = nowMs
                    headOrientationRef.lastUiYawDeg = yawDeg
                    uiHeadYawDeg = yawDeg
                }
            }
        }
    }

    val accessibilityManager = remember {
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    }
    var systemExploration by remember {
        mutableStateOf(accessibilityManager?.isTouchExplorationEnabled == true)
    }
    var roomGestures by remember { mutableStateOf(false) }
    val touchExplorationEnabled by remember {
        derivedStateOf { systemExploration && !roomGestures }
    }
    var announcedWelcome by remember { mutableStateOf(musicSession?.announcedWelcome == true) }

    var ttsReady by remember { mutableStateOf(false) }
    val tts = remember {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val viLocale = Locale("vi", "VN")
                val res = engine?.setLanguage(viLocale)
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine?.setLanguage(Locale.getDefault())
                }
                ttsReady = true
            }
        }
        engine
    }

    fun speak(message: String) {
        lastSpokenText = message
        if (ttsReady && !touchExplorationEnabled) {
            tts.speak(message, TextToSpeech.QUEUE_FLUSH, null, "env_${System.nanoTime()}")
        }
    }

    fun announceRoomPlayFeedback(message: String) {
        // There is no repeatable live region and no lingering hint placed in
        // the focus order. Deliver the explicit command feedback once.
        if (touchExplorationEnabled || !ttsReady) {
            @Suppress("DEPRECATION")
            hostView.announceForAccessibility(message)
        } else {
            tts.speak(message, TextToSpeech.QUEUE_FLUSH, null, "room_${System.nanoTime()}")
        }
    }

    fun sendRoomTransport(command: String) {
        val toggle = command == "toggle_play_pause"
        val state = musicTransport.getString("state", "idle")
        val hasCommand = musicTransport.getBoolean("room_commands_available", false)
        val compatibleToggle = musicTransport.getBoolean("room_play_hint_available", false)
        roomMusicFeedback(
            toggle = toggle,
            empty = placedDevices.isEmpty(),
            enabled = roomPlaybackEnabled,
            idle = state == "idle",
            receiver = hasCommand,
            supportsToggle = musicTransport.getBoolean("room_toggle_available", false),
            receiverAnnouncesEmpty = compatibleToggle,
        )?.let {
            announceRoomPlayFeedback(it)
            return
        }
        if (!roomPlaybackEnabled || state == "idle") return
        musicTransport.edit()
            .putString("room_command", command)
            .putString("room_command_seq", UUID.randomUUID().toString())
            .apply()
    }

    fun vibrate(durationMs: Long, amplitude: Int = 140) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val amp = if (vibrator.hasAmplitudeControl()) amplitude.coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
                vibrator.vibrate(VibrationEffect.createOneShot(durationMs, amp))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(durationMs)
            }
        }
    }

    DisposableEffect(accessibilityManager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled ->
            systemExploration = enabled
        }
        accessibilityManager?.addTouchExplorationStateChangeListener(listener)
        onDispose {
            accessibilityManager?.removeTouchExplorationStateChangeListener(listener)
        }
    }

    DisposableEffect(hostView) {
        val prevKeep = hostView.keepScreenOn
        hostView.keepScreenOn = true
        onDispose {
            hostView.keepScreenOn = prevKeep
        }
    }

    DisposableEffect(headTrackingEnabled, lifecycleOwner) {
        if (headTrackingEnabled) {
            headTracker.start()
        } else {
            headTracker.stop()
            headOrientationRef.yawDeg = 0f
            headOrientationRef.pitchDeg = 0f
            headOrientationRef.lastUiYawDeg = 0f
            uiHeadYawDeg = 0f
            player.updateListenerPose(effectiveListenerPose())
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    headTracker.stop()
                    if (shared == null) player.pauseAll()
                    resetPendingTaps()
                    tts.stop()
                }
                Lifecycle.Event.ON_RESUME -> if (headTrackingEnabled) headTracker.start()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            headTracker.stop()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            exportJob?.cancel()
            resetPendingTaps()
            sfx.close()
            runCatching {
                tts.stop()
                tts.shutdown()
            }
        }
    }

    LaunchedEffect(ttsReady, touchExplorationEnabled) {
        player.updateListenerPose(effectiveListenerPose())
        if (ttsReady && !touchExplorationEnabled && !announcedWelcome) {
            announcedWelcome = true
            musicSession?.announcedWelcome = true
            roomFeedback { sfx.playEnter() }
            speak(if (listeningOnly) musicMode.title else "Đã vào ${safePreset.name}.")
        }
    }

    fun alignSong(uri: Uri, name: String, devices: List<EnvironmentAudioPlayer.PlacedAudioDevice>) {
        val source = RoomSong.from(uri.toString(), name, 0L, false) ?: return
        if (session.accept(source)) onSongChosen(uri, name)
        if (shared != null) {
            player.joinQueue(devices.map { it.id })
            return
        }
        val current = session.song ?: return
        if (current.uriText != source.uriText) return
        val previous = player.placedDevices.value.firstOrNull { item -> devices.none { it.id == item.id } }
        val position = previous?.let { player.getDeviceTimeSeconds(it.id)?.first } ?: (current.positionMs / 1000f)
        val first = devices.first()
        if (position > 0f && position < first.durationSeconds) player.seekDeviceBySeconds(first.id, position)
        val foreground = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            !touchExplorationEnabled && !isExporting && !isSwitchingQuality
        if (previous == null) {
            if (session.resumeOnce() && foreground) player.toggleDevicePlayback(first.id)
        } else if (player.isPlaying.value && foreground) {
            player.toggleDevicePlayback(first.id)
        } else if (previous.isPlaying) {
            session.joinOnResume(first.id)
        }
    }

    LaunchedEffect(isPlaying) {
        if (isPlaying && player.isPlaying.value && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            session.pending().forEach { id ->
                if (player.placedDevices.value.any { it.id == id && !it.isPlaying }) player.toggleDevicePlayback(id)
            }
        }
    }

    fun loadSelectedAudioFile(uri: Uri, displayName: String, asStereoPair: Boolean) {
        if (isLoadingDevice) return
        val pos = effectiveListenerPose()
        menuState = EnvironmentMenuState.ROOM
        isLoadingDevice = true
        vibrate(35L, 160)
        speak(if (asStereoPair) "Đang nạp cặp loa Stereo $displayName." else "Đang nạp $displayName.")
        scope.launch {
            try {
            if (asStereoPair) {
                val result = player.addStereoPairAt(
                    uri = uri,
                    displayName = displayName,
                    listenerPose = pos,
                    autoPlay = false,
                )
                result.onSuccess { (devL, devR) ->
                    alignSong(uri, displayName, listOf(devL, devR))
                    vibrate(45L, 200)
                    player.play3dDeviceCue(devL.x, devL.y, devL.z, isPickup = false)
                    speak("Đã đặt cặp Stereo ${devL.slotIndex + 1} và ${devR.slotIndex + 1}.")
                }.onFailure { err ->
                    vibrate(90L, 255)
                    roomFeedback { sfx.playLimitError() }
                    speak(err.message ?: "Không nạp được cặp loa Stereo.")
                }
            } else {
                val existingCoords = player.placedDevices.value.map { Triple(it.x, it.y, it.z) }
                val monoGeom = RoomSpeakerLayout.atListener(
                    listener = pos,
                    room = roomDims,
                    walls = safePreset.walls,
                    stereo = false,
                    roomId = safePreset.id,
                    existing = existingCoords,
                ).single()
                val result = player.addDeviceAt(
                    uri = uri,
                    displayName = displayName,
                    x = monoGeom.x,
                    y = monoGeom.y,
                    z = monoGeom.z,
                    autoPlay = false,
                    yawDeg = monoGeom.yaw,
                )
                result.onSuccess { dev ->
                    alignSong(uri, displayName, listOf(dev))
                    vibrate(45L, 200)
                    player.play3dDeviceCue(dev.x, dev.y, dev.z, isPickup = false)
                    speak("Đã đặt loa ${dev.slotIndex + 1}.")
                }.onFailure { err ->
                    vibrate(90L, 255)
                    roomFeedback { sfx.playLimitError() }
                    session.failed(player.placedDevices.value.isEmpty())
                    val error = err.message ?: "Không nạp được tệp âm thanh."
                    if (ttsReady) speak(error) else Toast.makeText(context, error, Toast.LENGTH_LONG).show()
                }
            }
            } finally { isLoadingDevice = false }
        }
    }

    LaunchedEffect(player, touchExplorationEnabled) {
        if (shared != null || layoutOnly) return@LaunchedEffect
        session.takeSeed(!touchExplorationEnabled && !isLoadingDevice, player.placedDevices.value.isEmpty())?.let { source ->
            loadSelectedAudioFile(Uri.parse(source.uriText), source.label, asStereoPair = false)
        }
    }

    fun placeEditableSpeaker(asStereoPair: Boolean) {
        if (!layoutOnly || isLoadingDevice) return
        val pos = effectiveListenerPose()
        menuState = EnvironmentMenuState.ROOM
        isLoadingDevice = true
        scope.launch {
            try {
                player.placeEditableSpeaker(pos, asStereoPair).onSuccess { added ->
                    vibrate(45L, 200)
                    val labels = added.joinToString(" và ") { (it.slotIndex + 1).toString() }
                    speak(if (asStereoPair) "Đã đặt cặp Stereo $labels." else "Đã đặt loa $labels.")
                }.onFailure {
                    if (it is CancellationException) throw it
                    vibrate(90L, 255)
                    roomFeedback { sfx.playLimitError() }
                    speak("Không đặt được loa.")
                }
            } finally {
                isLoadingDevice = false
            }
        }
    }

    fun promptOrAddAudioFile(uri: Uri?, displayName: String) {
        if (uri == null && !layoutOnly) return
        val freeSlots = EnvironmentAudioPlayer.MAX_DEVICES - placedDevices.size
        if (freeSlots >= 2) {
            pendingAddUri = uri
            pendingAddName = displayName
            focusedAddModeIdx = 0
            menuState = EnvironmentMenuState.ADD_MODE_MENU
            vibrate(30L, 150)
            roomFeedback { sfx.playMenuOpen() }
            speak("Chọn kiểu đặt loa. ${AddSpeakerModeOption.entries[0].labelVi}.")
        } else if (uri != null) {
            loadSelectedAudioFile(uri, displayName, asStereoPair = false)
        } else {
            placeEditableSpeaker(asStereoPair = false)
        }
    }

    val audioPickerLauncher = rememberLauncherForActivityResult(
        GetContentWithMimeTypes(),
    ) { uri: Uri? ->
        if (uri == null) {
            speak("Đã hủy chọn tệp.")
            return@rememberLauncherForActivityResult
        }
        DocumentUtils.persistReadPermission(context, uri)
        val displayName = DocumentUtils.displayName(context, uri).substringBeforeLast('.').ifBlank { "Loa" }
        promptOrAddAudioFile(uri, displayName)
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            showStoragePermissionDialog = false
            speak("Đã cấp quyền.")
        } else {
            speak("Chưa cấp quyền đọc âm thanh.")
        }
    }

    fun cancelExport() {
        if (!isExporting || exportStopping) return
        exportStopping = true
        exportJob?.cancel()
        speak("Đang dừng lưu.")
    }

    fun startExportWithName(customName: String?) {
        showSaveDialog = false
        if (isSwitchingQuality || isExporting || exportJob?.isCompleted == false) return
        exportStopping = false
        isExporting = true
        exportProgress = 0f
        speak("Đang lưu.")
        exportJob = scope.launch {
            try {
                if (liveSimOptions.qualityTier.fullConvolution) player.pauseForUltraExport()
                val result = EnvironmentAudioExporter.exportFromListenerPose(
                    context = context,
                    preset = safePreset,
                    listenerPose = effectiveListenerPose(),
                    devices = placedDevices,
                    customFileName = customName,
                    simulationOptions = liveSimOptions,
                    sofaHrtfPath = activeSofaPath,
                    headphoneEq = activeEqProfile,
                    exportFormat = exportFormat,
                    simulationThreads = player.simulationWorkerThreads,
                    dspThreads = player.dspWorkerThreads,
                    onProgress = { exportProgress = it },
                )
                result.onSuccess { res ->
                    onExportReady(res.outputPathOrUri)
                    roomFeedback { sfx.playDevicePlace() }
                    Toast.makeText(context, "Đã lưu: ${res.savedDisplayName}", Toast.LENGTH_LONG).show()
                    speak("Đã lưu ${res.savedDisplayName}.")
                }.onFailure { err ->
                    roomFeedback { sfx.playLimitError() }
                    Toast.makeText(context, err.message ?: "Lưu thất bại", Toast.LENGTH_LONG).show()
                    speak(err.message ?: "Lưu thất bại.")
                }
            } catch (cancelled: CancellationException) {
                roomFeedback { sfx.playMenuClose() }
                speak("Đã hủy lưu.")
                throw cancelled
            } catch (error: Exception) {
                Toast.makeText(context, error.message ?: "Lưu thất bại", Toast.LENGTH_LONG).show()
                speak(error.message ?: "Lưu thất bại.")
            } finally {
                isExporting = false
                exportStopping = false
                exportJob = null
            }
        }
    }

    fun announceBrowserEntry(entry: EnvironmentFileBrowser.Entry) {
        if (entry.isParent) {
            speak("Thư mục cha")
        } else if (entry.isFolder) {
            speak("Thư mục ${entry.displayName}")
        } else {
            speak(entry.displayName.substringBeforeLast('.'))
        }
    }

    fun openBrowserFolder(folderKey: String?, announceTitle: Boolean) {
        scope.launch {
            val (title, items) = withContext(Dispatchers.IO) {
                EnvironmentFileBrowser.listEntries(context, folderKey)
            }
            browserFolderKey = folderKey
            browserTitle = title
            browserEntries = items
            focusedBrowserIdx = 0
            menuState = EnvironmentMenuState.FILE_BROWSER
            if (items.isEmpty()) {
                speak("Không có tệp âm thanh nào.")
            } else {
                val first = items[0]
                val firstLabel = when {
                    first.isParent -> "Thư mục cha"
                    first.isFolder -> "Thư mục ${first.displayName}"
                    else -> first.displayName.substringBeforeLast('.')
                }
                if (announceTitle) {
                    speak("$title. $firstLabel.")
                } else {
                    speak(firstLabel)
                }
            }
        }
    }

    fun formatFacingVi(yawDeg: Float): String {
        val norm = ((yawDeg % 360f) + 360f) % 360f
        return when {
            norm < 22.5f || norm >= 337.5f -> "Bắc"
            norm < 67.5f -> "Đông Bắc"
            norm < 112.5f -> "Đông"
            norm < 157.5f -> "Đông Nam"
            norm < 202.5f -> "Nam"
            norm < 247.5f -> "Tây Nam"
            norm < 292.5f -> "Tây"
            else -> "Tây Bắc"
        }
    }

    fun announceFocusedSpeakerItem(list: List<EnvironmentAudioPlayer.PlacedAudioDevice>, idx: Int) {
        val total = list.size + 2
        val safeIdx = idx.coerceIn(0, total - 1)
        if (safeIdx == list.size) {
            speak("Thiết lập môi trường.")
            return
        }
        if (safeIdx == list.size + 1) {
            speak("Hướng dẫn.")
            return
        }
        val dev = list[safeIdx]
        val state = when {
            dev.muted -> "đang tắt tiếng"
            !dev.isPlaying -> "đang tạm dừng"
            dev.solo -> "đang nghe riêng"
            else -> "đang phát"
        }
        speak("Loa ${dev.slotIndex + 1}, ${dev.displayName}, $state.")
    }

    fun describeEnvSetting(item: EnvironmentSettingItem): String = when (item) {
        EnvironmentSettingItem.REFLECTIONS_MIX ->
            "Độ vang phòng: ${(liveSimOptions.reflectionsMix * 100f).roundToInt()}%"
        EnvironmentSettingItem.DIRECT_MIX ->
            "Âm trực tiếp: ${(liveSimOptions.directMix * 100f).roundToInt()}%"
        EnvironmentSettingItem.ROOM_EDITOR ->
            "Chỉnh phòng và vật liệu (${safePreset.walls.size} vách ngăn)"
        EnvironmentSettingItem.MOVEMENT_MODE ->
            "Kiểu di chuyển: ${if (moveRelativeToFacing) "Hướng mặt" else "La bàn"}"
        EnvironmentSettingItem.HEAD_TRACKING ->
            if (!headTracker.isAvailable) {
                "Xoay theo điện thoại: Không hỗ trợ"
            } else {
                "Xoay theo điện thoại: ${if (headTrackingEnabled) "Bật" else "Tắt"}"
            }
        EnvironmentSettingItem.RECENTER_HEAD_TRACKING -> "Căn giữa góc xoay"
        EnvironmentSettingItem.HRTF -> "HRTF: $activeHrtfLabel"
        EnvironmentSettingItem.HEADPHONE_EQ -> "Bù tai nghe: ${activeEqPreset.label}"
        EnvironmentSettingItem.DSP_THREADS -> "Luồng DSP Ultra: $dspThreads (hiện tại ${player.dspWorkerThreads})"
        EnvironmentSettingItem.SIMULATION_THREADS -> "Luồng mô phỏng: $simulationThreads (hiện tại ${player.simulationWorkerThreads})"
        EnvironmentSettingItem.PLAYBACK_BUFFER -> "Bộ đệm phát: ${playbackBuffer.label}"
        EnvironmentSettingItem.DOPPLER -> "Doppler: ${if (liveSimOptions.enableDoppler) "Bật" else "Tắt"}"
        EnvironmentSettingItem.LIVE_QUALITY -> "Chất lượng: " + when (liveSimOptions.qualityTier) {
            EnvironmentQualityTier.MOBILE_BALANCED -> "Cân bằng"
            EnvironmentQualityTier.HIGH_FIDELITY -> "Chi tiết cao"
            EnvironmentQualityTier.ULTRA_OFFLINE -> "Ultra"
        }
        EnvironmentSettingItem.IR_DURATION -> {
            val mode = if (liveSimOptions.qualityTier.fullConvolution || liveSimOptions.longRoomIr) "Tự nhiên" else "Tiêu chuẩn"
            "Thời lượng phản xạ: $mode"
        }
        EnvironmentSettingItem.ADVANCED_SETTINGS -> "Cài đặt nâng cao"
        EnvironmentSettingItem.HELP -> "Hướng dẫn"
    }

    fun applyMix(next: EnvironmentSimulationOptions): Boolean {
        if (!player.updateSimulationOptions(next)) {
            speak("Chưa áp dụng được cài đặt. Vui lòng thử lại.")
            return false
        }
        liveSimOptions = player.currentSimulationOptions
        return true
    }

    fun handleEnvSettingAdjust(item: EnvironmentSettingItem, isUp: Boolean) {
        if (isSwitchingQuality || isExporting) return
        val sign = if (isUp) 1f else -1f
        when (item) {
            EnvironmentSettingItem.REFLECTIONS_MIX -> {
                val nextVal = (round((liveSimOptions.reflectionsMix + sign * 0.10f) * 10f) / 10f).coerceIn(0.0f, 1.5f)
                val nextOpts = liveSimOptions.copy(reflectionsMix = nextVal, enableReflections = nextVal > 0.001f)
                if (!applyMix(nextOpts)) return
                vibrate(20L, 120)
                roomFeedback { sfx.playAdjustTick(isUp) }
                speak("Độ vang phòng ${(nextVal * 100f).roundToInt()} phần trăm.")
            }
            EnvironmentSettingItem.DIRECT_MIX -> {
                val nextVal = (round((liveSimOptions.directMix + sign * 0.10f) * 10f) / 10f).coerceIn(0.5f, 1.5f)
                val nextOpts = liveSimOptions.copy(directMix = nextVal)
                if (!applyMix(nextOpts)) return
                vibrate(20L, 120)
                roomFeedback { sfx.playAdjustTick(isUp) }
                speak("Âm trực tiếp ${(nextVal * 100f).roundToInt()} phần trăm.")
            }
            EnvironmentSettingItem.MOVEMENT_MODE -> {
                moveRelativeToFacing = !moveRelativeToFacing
                vibrate(25L, 140)
                roomFeedback { sfx.playAdjustTick(moveRelativeToFacing) }
                speak(describeEnvSetting(item))
            }
            EnvironmentSettingItem.HEAD_TRACKING -> {
                if (!headTracker.isAvailable) {
                    vibrate(60L, 200)
                    roomFeedback { sfx.playLimitError() }
                    speak("Không có cảm biến xoay.")
                } else {
                    val next = !headTrackingEnabled
                    headTrackingEnabled = next
                    if (next) {
                        headTracker.start()
                        headTracker.recenter()
                    }
                    vibrate(25L, 140)
                    roomFeedback { sfx.playAdjustTick(next) }
                    speak("Xoay theo điện thoại: ${if (next) "Bật" else "Tắt"}.")
                }
            }
            EnvironmentSettingItem.RECENTER_HEAD_TRACKING -> {
                if (!headTrackingEnabled) {
                    vibrate(60L, 200)
                    roomFeedback { sfx.playLimitError() }
                    speak("Chưa bật xoay.")
                } else {
                    headTracker.recenter()
                    headOrientationRef.yawDeg = 0f
                    headOrientationRef.pitchDeg = 0f
                    headOrientationRef.lastUiYawDeg = 0f
                    uiHeadYawDeg = 0f
                    player.updateListenerPose(effectiveListenerPose())
                    vibrate(25L, 140)
                    roomFeedback { sfx.playTurnTick() }
                    speak("Đã căn giữa.")
                }
            }
            EnvironmentSettingItem.HRTF -> {
                if (isLoadingDevice) {
                    speak("Đang nạp loa.")
                    return
                }
                val options = hrtfOptions
                if (options.size <= 1) {
                    vibrate(60L, 200)
                    roomFeedback { sfx.playLimitError() }
                    speak("Không có HRTF khác.")
                    return
                }
                val currentKey = activeSofaPath.takeIf { HrtfSelection.isFile(it) }
                val curIdx = options.indexOfFirst { it.first == currentKey }.let { if (it < 0) 0 else it }
                val nextIdx = (curIdx + if (isUp) 1 else options.size - 1) % options.size
                val (nextPath, nextLabel) = options[nextIdx]
                isSwitchingQuality = true
                speak("Đang nạp HRTF $nextLabel.")
                scope.launch {
                    try {
                        player.changeSofaHrtf(nextPath)
                        activeSofaPath = nextPath
                        activeHrtfLabel = nextLabel
                        onSofaHrtfChanged(nextPath)
                        vibrate(25L, 140)
                        roomFeedback { sfx.playAdjustTick(isUp) }
                        speak("HRTF: $nextLabel.")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        roomFeedback { sfx.playLimitError() }
                        speak(error.message ?: "Không thể nạp HRTF.")
                        Toast.makeText(context, error.message ?: "Không thể nạp HRTF.", Toast.LENGTH_LONG).show()
                    } finally {
                        isSwitchingQuality = false
                    }
                }
            }
            EnvironmentSettingItem.HEADPHONE_EQ -> {
                val available = HeadphoneEqPreset.entries.filter {
                    it != HeadphoneEqPreset.CUSTOM_AUTOEQ || customEqPath != null
                }
                val curIdx = available.indexOf(activeEqPreset).coerceAtLeast(0)
                val nextPreset = available[(curIdx + if (isUp) 1 else available.size - 1) % available.size]
                val profile = eqForPreset(nextPreset)
                player.updateHeadphoneEq(profile)
                activeEqPreset = nextPreset
                activeEqProfile = profile
                onHeadphoneEqPresetChanged(nextPreset)
                vibrate(25L, 140)
                roomFeedback { sfx.playAdjustTick(isUp) }
                speak("Bù tai nghe: ${nextPreset.label}.")
            }
            EnvironmentSettingItem.DOPPLER -> {
                val next = liveSimOptions.copy(enableDoppler = !liveSimOptions.enableDoppler)
                if (!applyMix(next)) return
                vibrate(25L, 140)
                roomFeedback { sfx.playAdjustTick(next.enableDoppler) }
                speak(describeEnvSetting(item))
            }
            EnvironmentSettingItem.DSP_THREADS -> {
                dspThreads = 1 + (dspThreads - 1 + if (isUp) 1 else 3) % 4
                vibrate(25L, 140)
                speak(describeEnvSetting(item))
            }
            EnvironmentSettingItem.SIMULATION_THREADS -> {
                simulationThreads = 2 + (simulationThreads - 2 + if (isUp) 1 else 2) % 3
                vibrate(25L, 140)
                speak(describeEnvSetting(item))
            }
            EnvironmentSettingItem.PLAYBACK_BUFFER -> {
                val choices = EnvironmentPlaybackBuffer.entries
                playbackBuffer = choices[(playbackBuffer.ordinal + if (isUp) 1 else choices.size - 1) % choices.size]
                player.setPlaybackBuffer(playbackBuffer)
                vibrate(25L, 140)
                speak(describeEnvSetting(item))
            }
            EnvironmentSettingItem.LIVE_QUALITY, EnvironmentSettingItem.IR_DURATION -> {
                if (item == EnvironmentSettingItem.IR_DURATION && liveSimOptions.qualityTier.fullConvolution) {
                    speak(describeEnvSetting(item))
                    return
                }
                if (isLoadingDevice) {
                    speak("Đang nạp loa.")
                    return
                }
                val tiers = EnvironmentQualityTier.entries
                val nextTier = tiers[(liveSimOptions.qualityTier.ordinal + if (isUp) 1 else tiers.size - 1) % tiers.size]
                val nextOpts = if (item == EnvironmentSettingItem.IR_DURATION)
                    liveSimOptions.copy(longRoomIr = !liveSimOptions.longRoomIr)
                else liveSimOptions.copy(qualityTier = nextTier)
                isSwitchingQuality = true
                speak("Đang đổi chất lượng.")
                scope.launch {
                    try {
                        player.changeQuality(nextOpts)
                        liveSimOptions = nextOpts
                        vibrate(25L, 140)
                        roomFeedback { sfx.playAdjustTick(isUp) }
                        speak(describeEnvSetting(item))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        roomFeedback { sfx.playLimitError() }
                        speak(error.message ?: "Không thể chuyển chất lượng.")
                        Toast.makeText(context, error.message ?: "Không thể chuyển chất lượng.", Toast.LENGTH_LONG).show()
                    } finally {
                        isSwitchingQuality = false
                    }
                }
            }
            EnvironmentSettingItem.ROOM_EDITOR -> {
                vibrate(15L, 80)
                speak("Chỉnh phòng và vật liệu. Chạm đúp để mở.")
            }
            EnvironmentSettingItem.ADVANCED_SETTINGS -> {
                vibrate(15L, 80)
                speak("Cài đặt nâng cao. Chạm đúp để mở.")
            }
            EnvironmentSettingItem.HELP -> {
                vibrate(15L, 80)
                speak("Hướng dẫn")
            }
        }
    }

    fun describeSpeakerControl(
        dev: EnvironmentAudioPlayer.PlacedAudioDevice,
        item: SpeakerControlItem,
    ): String = when (item) {
        SpeakerControlItem.PLAY_PAUSE ->
            "${if (dev.isPlaying) "Đang phát" else "Đang tạm dừng"}"
        SpeakerControlItem.SEEK -> {
            val pair = player.getDeviceTimeSeconds(dev.id)
            if (pair != null) {
                "Tua: ${formatTimeVi(pair.first)} / ${formatTimeVi(pair.second)}"
            } else {
                "Tua thời gian"
            }
        }
        SpeakerControlItem.LOOP ->
            "Lặp lại: ${if (dev.looping) "Bật" else "Tắt"}"
        SpeakerControlItem.VOLUME ->
            "Âm lượng: ${(dev.gain * 100f).roundToInt()}%"
        SpeakerControlItem.SPEAKER_TYPE ->
            "Loại loa: ${dev.speakerType.displayNameVi}"
        SpeakerControlItem.MUTE ->
            "Tắt tiếng: ${if (dev.muted) "Bật" else "Tắt"}"
        SpeakerControlItem.SOLO ->
            "Nghe riêng: ${if (dev.solo) "Bật" else "Tắt"}"
        SpeakerControlItem.SOURCE_WIDTH ->
            "Độ rộng: ${formatCoord(dev.radiusM)} mét"
        SpeakerControlItem.DIRECTIVITY ->
            "Định hướng: ${(dev.directivityWeight * 100f).roundToInt()}%"
        SpeakerControlItem.DIRECTIVITY_POWER ->
            "Độ hẹp chùm định hướng: ${formatCoord(dev.directivityPower)}"
        SpeakerControlItem.SPEAKER_YAW ->
            "Hướng loa: ${formatFacingVi(dev.yawDeg)}"
        SpeakerControlItem.SPEAKER_PITCH -> {
            val p = dev.pitchDeg.roundToInt()
            when {
                p > 0 -> "Góc ngẩng cúi: Ngẩng $p độ"
                p < 0 -> "Góc ngẩng cúi: Cúi ${-p} độ"
                else -> "Góc ngẩng cúi: Ngang 0 độ"
            }
        }
        SpeakerControlItem.TELEMETRY ->
            "Thông tin âm học"
        SpeakerControlItem.MOVE_SPEAKER_HERE ->
            "Đặt loa tại vị trí của tôi"
        SpeakerControlItem.TELEPORT_TO_SPEAKER ->
            "Đi tới loa này"
        SpeakerControlItem.SPEAKER_ADVANCED ->
            "Cài đặt nâng cao"
        SpeakerControlItem.DELETE_SPEAKER ->
            "Xóa loa này"
        SpeakerControlItem.HELP ->
            "Hướng dẫn"
    }

    val optionGuideItems = remember {
        listOf(
            "Âm lượng: Chỉnh to nhỏ riêng cho từng loa.",
            "Loại loa: Chọn 1 trong 13 kiểu loa thật (Toàn dải, Kiểm âm, Bookshelf, Cột, Mành, 360 độ, Kèn, Line Array, Trung tâm, Treo trần, Siêu trầm, Siêu Treble, Radio cổ), tự chỉnh chất âm và hướng phủ mà vẫn đặt tự do mọi vị trí.",
            "Tắt tiếng: Tắt tạm loa này mà không xóa.",
            "Nghe riêng: Chỉ nghe một mình loa này, tạm tắt các loa khác.",
            "Độ rộng nguồn âm: Nhỏ thì vị trí sắc nét, lớn thì tiếng tỏa rộng hơn.",
            "Tính định hướng: 0% tỏa đều mọi hướng, 50% hướng ra trước rõ nhất, 100% dội hai chiều trước sau.",
            "Độ hẹp chùm định hướng: Từ 0.5 đến 8.0, số càng cao chùm âm phía trước càng gom hẹp.",
            "Hướng quay mặt loa: Xoay mặt loa hướng về phía bạn để nghe rõ nhất.",
            "Góc ngẩng cúi mặt loa: Chúc mặt loa xuống khi treo cao hoặc ngẩng lên khi đặt thấp.",
            "Chỉnh phòng và vật liệu: Đổi kích thước Rộng Dài Cao, vật liệu sàn, trần, 4 mặt tường, thêm hoặc xóa vách ngăn ngay trong phòng.",
            "Hệ số vật liệu chi tiết: Tinh chỉnh mức hút âm trầm trung cao, độ tán xạ và độ xuyên âm qua tường.", 
            "Thông tin âm học: Đọc khoảng cách, mức bị tường chắn và độ vang của loa.",
            "Đặt loa tại vị trí của tôi: Đưa loa về ngay trước mặt bạn.",
            "Đi tới vị trí loa này: Dịch chuyển bạn tới đứng trước loa.",
            "Độ vang phòng: Tăng để phòng vang hơn, giảm để tiếng gọn hơn.",
            "Âm trực tiếp: Tăng để nghe rõ tiếng đi thẳng từ loa tới tai.",
            "Kiểu di chuyển: Hướng mặt đi theo hướng nhìn, La bàn đi cố định Đông Tây Nam Bắc.",
            "Xoay theo điện thoại: Xoay điện thoại để xoay đầu trong phòng ảo.",
            "HRTF: Đổi bộ mô phỏng tai nghe 3D.",
            "Chất lượng và Thời lượng phản xạ: Mức cao vang thật hơn nhưng tốn pin hơn; Tự nhiên giữ đuôi vang dài cho phòng lớn.",
            "Bộ đệm phát: Lớn hơn ít giật tiếng, nhỏ hơn phản hồi nhanh hơn.",
            "Doppler: Đổi cao độ nhẹ khi bạn đi nhanh ngang qua loa.",
        )
    }

    fun openOptionGuide(returnTo: EnvironmentMenuState) {
        optionGuideReturnMenu = returnTo
        focusedOptionGuideIdx = 0
        menuState = EnvironmentMenuState.OPTION_GUIDE
        vibrate(35L, 160)
        roomFeedback { sfx.playMenuOpen() }
        speak("Hướng dẫn. ${optionGuideItems[0]}")
    }

    val roomSelectableMaterials = EnvironmentPresetStore.selectableMaterials

    fun applyRoomPresetEdit(updated: SavedEnvironmentPreset, spoken: String) {
        val norm = updated.normalized()
        if (!player.updateRoomPreset(norm)) {
            speak("Không thể cập nhật phòng.")
            return
        }
        safePreset = norm
        onEdited(norm)
        val nextDims = RoomDimensions(norm.widthX, norm.lengthY, norm.heightZ)
        val clampedListener = listenerPose.clampedTo(nextDims)
        if (clampedListener != listenerPose) {
            listenerPose = clampedListener
            player.updateListenerPose(effectiveListenerPose(clampedListener))
        }
        EnvironmentPresetStore.saveEdit(context, norm)
        vibrate(25L, 130)
        speak(spoken)
    }

    fun cycleWallSurface(
        enabled: Boolean,
        current: AcousticMaterialPreset?,
        fallback: AcousticMaterialPreset,
        isUp: Boolean,
    ): Pair<Boolean, AcousticMaterialPreset?> {
        // Order: OPEN (false) -> selectableMaterials...
        val idx = if (!enabled) 0 else (roomSelectableMaterials.indexOf(current ?: fallback).coerceAtLeast(0) + 1)
        val total = roomSelectableMaterials.size + 1
        val nextIdx = (idx + if (isUp) 1 else total - 1) % total
        return if (nextIdx == 0) false to null else true to roomSelectableMaterials[nextIdx - 1]
    }

    fun formatPctOrDefault(v: Float?): String =
        if (v == null) "Mặc định theo vật liệu" else "${(v * 100f).roundToInt()}%"

    fun describeRoomEditorItem(item: RoomEditorItem): String = when (item) {
        RoomEditorItem.ROOM_WIDTH -> "Chiều rộng phòng: ${formatCoord(safePreset.widthX)} mét"
        RoomEditorItem.ROOM_LENGTH -> "Chiều dài phòng: ${formatCoord(safePreset.lengthY)} mét"
        RoomEditorItem.ROOM_HEIGHT -> "Chiều cao trần: ${formatCoord(safePreset.heightZ)} mét"
        RoomEditorItem.FLOOR_MATERIAL ->
            "Vật liệu sàn: ${if (!safePreset.hasFloor) "Mở (không sàn)" else (safePreset.floorMaterial ?: safePreset.defaultMaterial).displayNameVi}"
        RoomEditorItem.CEILING_TOGGLE ->
            "Trần nhà: ${if (safePreset.hasCeiling) "Kín" else "Mở trần"}"
        RoomEditorItem.CEILING_MATERIAL ->
            "Vật liệu trần: ${if (!safePreset.hasCeiling) "Đang mở trần" else (safePreset.ceilingMaterial ?: safePreset.defaultMaterial).displayNameVi}"
        RoomEditorItem.ALL_WALLS_MATERIAL ->
            "Vật liệu tường chung: ${safePreset.defaultMaterial.displayNameVi}"
        RoomEditorItem.NORTH_WALL ->
            "Tường Bắc: ${if (!safePreset.hasNorthWall) "Mở" else (safePreset.northMaterial ?: safePreset.defaultMaterial).displayNameVi}"
        RoomEditorItem.SOUTH_WALL ->
            "Tường Nam: ${if (!safePreset.hasSouthWall) "Mở" else (safePreset.southMaterial ?: safePreset.defaultMaterial).displayNameVi}"
        RoomEditorItem.EAST_WALL ->
            "Tường Đông: ${if (!safePreset.hasEastWall) "Mở" else (safePreset.eastMaterial ?: safePreset.defaultMaterial).displayNameVi}"
        RoomEditorItem.WEST_WALL ->
            "Tường Tây: ${if (!safePreset.hasWestWall) "Mở" else (safePreset.westMaterial ?: safePreset.defaultMaterial).displayNameVi}"
        RoomEditorItem.ADD_WALL_OBSTACLE -> {
            val mat = roomSelectableMaterials[newObstacleMaterialIdx.coerceIn(0, roomSelectableMaterials.lastIndex)]
            "Thêm vách ngăn trước mặt: ${mat.displayNameVi} (hiện có ${safePreset.walls.size})"
        }
        RoomEditorItem.REMOVE_LAST_WALL ->
            if (safePreset.walls.isEmpty()) "Xóa vách ngăn gần nhất: Chưa có vách ngăn"
            else "Xóa vách ngăn gần nhất: ${safePreset.walls.last().label} (${safePreset.walls.size} vách)"
        RoomEditorItem.ABSORPTION_LOW -> "Hút âm trầm: ${formatPctOrDefault(safePreset.absorptionLowOverride)}"
        RoomEditorItem.ABSORPTION_MID -> "Hút âm trung: ${formatPctOrDefault(safePreset.absorptionMidOverride)}"
        RoomEditorItem.ABSORPTION_HIGH -> "Hút âm cao: ${formatPctOrDefault(safePreset.absorptionHighOverride)}"
        RoomEditorItem.SCATTERING -> "Độ tán xạ bề mặt: ${formatPctOrDefault(safePreset.scatteringOverride)}"
        RoomEditorItem.TRANSMISSION_LOW -> "Xuyên âm trầm: ${formatPctOrDefault(safePreset.transmissionLowOverride)}"
        RoomEditorItem.TRANSMISSION_MID -> "Xuyên âm trung: ${formatPctOrDefault(safePreset.transmissionMidOverride)}"
        RoomEditorItem.TRANSMISSION_HIGH -> "Xuyên âm cao: ${formatPctOrDefault(safePreset.transmissionHighOverride)}"
        RoomEditorItem.RESET_MATERIAL_COEFFS -> "Đặt lại hệ số vật liệu về mặc định"
        RoomEditorItem.MATERIAL_ADVANCED -> "Cài đặt nâng cao"
        RoomEditorItem.HELP -> "Hướng dẫn"
    }

    fun stepOptionalCoeff(current: Float?, fallback: Float, isUp: Boolean, minVal: Float, maxVal: Float): Float {
        val base = current ?: fallback
        val delta = if (isUp) 0.05f else -0.05f
        return (round((base + delta) * 20f) / 20f).coerceIn(minVal, maxVal)
    }

    fun handleRoomEditorAdjust(item: RoomEditorItem, isUp: Boolean) {
        val baseMat = safePreset.defaultMaterial
        val dimDelta = if (isUp) 0.5f else -0.5f
        when (item) {
            RoomEditorItem.ROOM_WIDTH -> {
                val nextW = (round((safePreset.widthX + dimDelta) * 2f) / 2f).coerceIn(2.0f, 40.0f)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(safePreset.copy(widthX = nextW), "Chiều rộng ${formatCoord(nextW)} mét.")
            }
            RoomEditorItem.ROOM_LENGTH -> {
                val nextL = (round((safePreset.lengthY + dimDelta) * 2f) / 2f).coerceIn(2.0f, 50.0f)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(safePreset.copy(lengthY = nextL), "Chiều dài ${formatCoord(nextL)} mét.")
            }
            RoomEditorItem.ROOM_HEIGHT -> {
                val nextH = (round((safePreset.heightZ + dimDelta) * 2f) / 2f).coerceIn(2.0f, 20.0f)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(safePreset.copy(heightZ = nextH), "Chiều cao trần ${formatCoord(nextH)} mét.")
            }
            RoomEditorItem.FLOOR_MATERIAL -> {
                val (en, mat) = cycleWallSurface(safePreset.hasFloor, safePreset.floorMaterial, baseMat, isUp)
                val next = safePreset.copy(hasFloor = en, floorMaterial = mat)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(next, "Sàn: ${if (!en) "Mở" else (mat ?: baseMat).displayNameVi}.")
            }
            RoomEditorItem.CEILING_TOGGLE -> {
                val next = safePreset.copy(hasCeiling = !safePreset.hasCeiling)
                roomFeedback { sfx.playAdjustTick(next.hasCeiling) }
                applyRoomPresetEdit(next, "Trần nhà: ${if (next.hasCeiling) "Kín" else "Mở trần"}.")
            }
            RoomEditorItem.CEILING_MATERIAL -> {
                val (en, mat) = cycleWallSurface(safePreset.hasCeiling, safePreset.ceilingMaterial, baseMat, isUp)
                val next = safePreset.copy(hasCeiling = en, ceilingMaterial = mat)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(next, "Trần: ${if (!en) "Mở trần" else (mat ?: baseMat).displayNameVi}.")
            }
            RoomEditorItem.ALL_WALLS_MATERIAL -> {
                val curIdx = roomSelectableMaterials.indexOf(baseMat).coerceAtLeast(0)
                val nextMat = roomSelectableMaterials[(curIdx + if (isUp) 1 else roomSelectableMaterials.size - 1) % roomSelectableMaterials.size]
                val next = safePreset.copy(
                    defaultMaterial = nextMat,
                    northMaterial = null, southMaterial = null, eastMaterial = null, westMaterial = null,
                )
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(next, "Vật liệu tường chung: ${nextMat.displayNameVi}.")
            }
            RoomEditorItem.NORTH_WALL -> {
                val (en, mat) = cycleWallSurface(safePreset.hasNorthWall, safePreset.northMaterial, baseMat, isUp)
                val next = safePreset.copy(hasNorthWall = en, northMaterial = mat)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(next, "Tường Bắc: ${if (!en) "Mở" else (mat ?: baseMat).displayNameVi}.")
            }
            RoomEditorItem.SOUTH_WALL -> {
                val (en, mat) = cycleWallSurface(safePreset.hasSouthWall, safePreset.southMaterial, baseMat, isUp)
                val next = safePreset.copy(hasSouthWall = en, southMaterial = mat)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(next, "Tường Nam: ${if (!en) "Mở" else (mat ?: baseMat).displayNameVi}.")
            }
            RoomEditorItem.EAST_WALL -> {
                val (en, mat) = cycleWallSurface(safePreset.hasEastWall, safePreset.eastMaterial, baseMat, isUp)
                val next = safePreset.copy(hasEastWall = en, eastMaterial = mat)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(next, "Tường Đông: ${if (!en) "Mở" else (mat ?: baseMat).displayNameVi}.")
            }
            RoomEditorItem.WEST_WALL -> {
                val (en, mat) = cycleWallSurface(safePreset.hasWestWall, safePreset.westMaterial, baseMat, isUp)
                val next = safePreset.copy(hasWestWall = en, westMaterial = mat)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(next, "Tường Tây: ${if (!en) "Mở" else (mat ?: baseMat).displayNameVi}.")
            }
            RoomEditorItem.ADD_WALL_OBSTACLE -> {
                newObstacleMaterialIdx = (newObstacleMaterialIdx + if (isUp) 1 else roomSelectableMaterials.size - 1) % roomSelectableMaterials.size
                vibrate(20L, 120)
                roomFeedback { sfx.playAdjustTick(isUp) }
                speak("Vật liệu vách mới: ${roomSelectableMaterials[newObstacleMaterialIdx].displayNameVi}. Chạm đúp để đặt.")
            }
            RoomEditorItem.ABSORPTION_LOW -> {
                val nextVal = stepOptionalCoeff(safePreset.absorptionLowOverride, baseMat.absorptionLow, isUp, 0.05f, 0.95f)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(safePreset.copy(absorptionLowOverride = nextVal), "Hút âm trầm ${(nextVal * 100f).roundToInt()} phần trăm.")
            }
            RoomEditorItem.ABSORPTION_MID -> {
                val nextVal = stepOptionalCoeff(safePreset.absorptionMidOverride, baseMat.absorptionMid, isUp, 0.05f, 0.95f)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(safePreset.copy(absorptionMidOverride = nextVal), "Hút âm trung ${(nextVal * 100f).roundToInt()} phần trăm.")
            }
            RoomEditorItem.ABSORPTION_HIGH -> {
                val nextVal = stepOptionalCoeff(safePreset.absorptionHighOverride, baseMat.absorptionHigh, isUp, 0.05f, 0.95f)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(safePreset.copy(absorptionHighOverride = nextVal), "Hút âm cao ${(nextVal * 100f).roundToInt()} phần trăm.")
            }
            RoomEditorItem.SCATTERING -> {
                val nextVal = stepOptionalCoeff(safePreset.scatteringOverride, baseMat.scattering, isUp, 0.0f, 1.0f)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(safePreset.copy(scatteringOverride = nextVal), "Độ tán xạ ${(nextVal * 100f).roundToInt()} phần trăm.")
            }
            RoomEditorItem.TRANSMISSION_LOW -> {
                val nextVal = stepOptionalCoeff(safePreset.transmissionLowOverride, baseMat.transmissionLow, isUp, 0.0f, 1.0f)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(safePreset.copy(transmissionLowOverride = nextVal), "Xuyên âm trầm ${(nextVal * 100f).roundToInt()} phần trăm.")
            }
            RoomEditorItem.TRANSMISSION_MID -> {
                val nextVal = stepOptionalCoeff(safePreset.transmissionMidOverride, baseMat.transmissionMid, isUp, 0.0f, 1.0f)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(safePreset.copy(transmissionMidOverride = nextVal), "Xuyên âm trung ${(nextVal * 100f).roundToInt()} phần trăm.")
            }
            RoomEditorItem.TRANSMISSION_HIGH -> {
                val nextVal = stepOptionalCoeff(safePreset.transmissionHighOverride, baseMat.transmissionHigh, isUp, 0.0f, 1.0f)
                roomFeedback { sfx.playAdjustTick(isUp) }
                applyRoomPresetEdit(safePreset.copy(transmissionHighOverride = nextVal), "Xuyên âm cao ${(nextVal * 100f).roundToInt()} phần trăm.")
            }
            else -> {
                vibrate(15L, 80)
                speak(describeRoomEditorItem(item))
            }
        }
    }

    val roomMaterialAdvancedItems = listOf(
        RoomEditorItem.ABSORPTION_LOW,
        RoomEditorItem.ABSORPTION_MID,
        RoomEditorItem.ABSORPTION_HIGH,
        RoomEditorItem.SCATTERING,
        RoomEditorItem.TRANSMISSION_LOW,
        RoomEditorItem.TRANSMISSION_MID,
        RoomEditorItem.TRANSMISSION_HIGH,
        RoomEditorItem.RESET_MATERIAL_COEFFS,
        RoomEditorItem.HELP,
    )

    fun handleRoomEditorActivate(item: RoomEditorItem) {
        when (item) {
            RoomEditorItem.CEILING_TOGGLE -> handleRoomEditorAdjust(item, isUp = true)
            RoomEditorItem.ADD_WALL_OBSTACLE -> {
                if (safePreset.walls.size >= 32) {
                    roomFeedback { sfx.playLimitError() }
                    speak("Đã đạt tối đa 32 vách ngăn.")
                    return
                }
                val pose = effectiveListenerPose()
                val rad = Math.toRadians(pose.yawDeg.toDouble())
                val dist = minOf(1.4f, minOf(roomDims.widthX, roomDims.lengthY) * 0.28f).coerceAtLeast(0.75f)
                val cx = (pose.x + sin(rad).toFloat() * dist).coerceIn(-roomDims.widthX * 0.44f, roomDims.widthX * 0.44f)
                val cy = (pose.y + cos(rad).toFloat() * dist).coerceIn(-roomDims.lengthY * 0.44f, roomDims.lengthY * 0.44f)
                val matPreset = roomSelectableMaterials[newObstacleMaterialIdx.coerceIn(0, roomSelectableMaterials.lastIndex)]
                val wallH = minOf(2.6f, roomDims.heightZ * 0.92f).coerceAtLeast(1.0f)
                val wallW = minOf(2.0f, minOf(roomDims.widthX, roomDims.lengthY) * 0.45f).coerceAtLeast(0.8f)
                val newWall = WallObstacle(
                    id = "wall_${java.util.UUID.randomUUID().toString().take(8)}",
                    label = "Vách ${matPreset.displayNameVi} ${safePreset.walls.size + 1}",
                    centerX = cx,
                    centerY = cy,
                    centerZ = wallH * 0.5f,
                    width = wallW,
                    height = wallH,
                    thickness = 0.2f,
                    yawDeg = pose.yawDeg,
                    material = matPreset.toMaterial(),
                ).clampedTo(roomDims)
                val next = safePreset.copy(walls = safePreset.walls + newWall)
                roomFeedback { sfx.playAdjustTick(true) }
                applyRoomPresetEdit(next, "Đã đặt ${newWall.label} trước mặt.")
            }
            RoomEditorItem.REMOVE_LAST_WALL -> {
                if (safePreset.walls.isEmpty()) {
                    roomFeedback { sfx.playLimitError() }
                    speak("Chưa có vách ngăn nào.")
                    return
                }
                val removed = safePreset.walls.last()
                val next = safePreset.copy(walls = safePreset.walls.dropLast(1))
                roomFeedback { sfx.playAdjustTick(false) }
                applyRoomPresetEdit(next, "Đã xóa ${removed.label}.")
            }
            RoomEditorItem.RESET_MATERIAL_COEFFS -> {
                val next = safePreset.copy(
                    absorptionLowOverride = null,
                    absorptionMidOverride = null,
                    absorptionHighOverride = null,
                    scatteringOverride = null,
                    transmissionLowOverride = null,
                    transmissionMidOverride = null,
                    transmissionHighOverride = null,
                )
                roomFeedback { sfx.playAdjustTick(true) }
                applyRoomPresetEdit(next, "Đã đặt lại hệ số vật liệu theo mặc định.")
            }
            RoomEditorItem.MATERIAL_ADVANCED -> {
                focusedRoomMatAdvancedIdx = 0
                menuState = EnvironmentMenuState.ROOM_MATERIAL_ADVANCED
                vibrate(35L, 160)
                roomFeedback { sfx.playMenuOpen() }
                speak("Cài đặt nâng cao. ${describeRoomEditorItem(roomMaterialAdvancedItems[0])}")
            }
            RoomEditorItem.HELP -> openOptionGuide(menuState)
            else -> speak(describeRoomEditorItem(item))
        }
    }

    val fixedGestureGuides = remember(listeningOnly) {
        listOf(
            "Bảng cử chỉ. ${EnvironmentGestureId.TAP_2_3.labelVi}.",
            "Chuyển mục menu. Vuốt trái hoặc phải.",
            "Chỉnh giá trị. Vuốt lên hoặc xuống.",
            "Chọn mục. Chạm đúp 1 ngón.",
            "Quay lại. Vuốt xuống rồi trái.",
            "Về phòng. Chạm đúp 2 ngón.",
        ) + if (listeningOnly) listOf(
            "Đổi chế độ. Chạm một lần bằng ba ngón trên sơ đồ phòng.",
            "Phát hoặc tạm dừng. Chạm một lần bằng hai ngón trên sơ đồ phòng.",
            "Chế độ phát nhạc. Vuốt lên tua đi, xuống tua lại, trái về bài trước, phải sang bài sau.",
        ) else emptyList()
    }

    fun gestureGuideTotalCount(): Int =
        EnvironmentRoomAction.entries.size +
            (if (roomGestureMap.hasAnyCustomBinding()) 1 else 0) +
            fixedGestureGuides.size

    fun describeGestureGuideItem(index: Int): String {
        val actions = EnvironmentRoomAction.entries
        val hasReset = roomGestureMap.hasAnyCustomBinding()
        return when {
            index in actions.indices -> {
                val action = actions[index]
                val bound = roomGestureMap.gestureFor(action)
                if (listeningOnly && bound != null && isRoomMusicTap(bound)) {
                    "${action.labelVi}. ${bound.labelVi} ngoài sơ đồ phòng khi chỉnh sửa."
                } else if (bound != null) "${action.labelVi}. ${bound.labelVi}." else "${action.labelVi}. Chưa gán."
            }
            hasReset && index == actions.size -> "Đặt lại cử chỉ mặc định."
            else -> {
                val fixedIdx = index - actions.size - (if (hasReset) 1 else 0)
                fixedGestureGuides.getOrElse(fixedIdx) { "" }
            }
        }
    }

    fun describeRebindCandidate(action: EnvironmentRoomAction, candidate: EnvironmentGestureId): String {
        val current = roomGestureMap.gestureFor(action)
        val owner = roomGestureMap.actionFor(candidate)?.takeIf { it != action }
        return when {
            candidate == current -> "${candidate.labelVi}. Đang dùng."
            owner != null -> "${candidate.labelVi}. ${owner.labelVi}."
            else -> "${candidate.labelVi}."
        }
    }

    fun closeMenuToRoom() {
        menuState = EnvironmentMenuState.ROOM
        deleteConfirmArmedForId = null
        rebindingAction = null
        vibrate(30L, 140)
        roomFeedback { sfx.playMenuClose() }
        speak("Về phòng.")
    }

    fun openSpeakerMenu() {
        menuState = EnvironmentMenuState.SPEAKER_LIST
        val total = placedDevices.size + 2
        focusedSpeakerListIdx = focusedSpeakerListIdx.coerceIn(0, total - 1)
        deleteConfirmArmedForId = null
        vibrate(35L, 160)
        roomFeedback { sfx.playMenuOpen() }
        when (focusedSpeakerListIdx) {
            placedDevices.size -> speak("Menu. Thiết lập môi trường.")
            placedDevices.size + 1 -> speak("Menu. Hướng dẫn.")
            else -> {
                val dev = placedDevices[focusedSpeakerListIdx]
                speak("Menu loa. Loa ${dev.slotIndex + 1}, ${dev.displayName}.")
            }
        }
    }

    fun moveListener(dx: Float, dy: Float, dz: Float, dirName: String) {
        val halfX = roomDims.widthX * 0.48f
        val halfY = roomDims.lengthY * 0.48f
        val minZ = 0.25f
        val maxZ = roomDims.heightZ - 0.15f

        val rawX = listenerPose.x + dx
        val rawY = listenerPose.y + dy
        val rawZ = listenerPose.z + dz

        val hitWall = rawX < -halfX || rawX > halfX || rawY < -halfY || rawY > halfY || rawZ < minZ || rawZ > maxZ
        val candidate = listenerPose.copy(
            x = rawX.coerceIn(-halfX, halfX),
            y = rawY.coerceIn(-halfY, halfY),
            z = rawZ.coerceIn(minZ, maxZ),
        )
        val hitObstacle = findCollidingWallObstacleSegment(
            walls = safePreset.walls,
            fromX = listenerPose.x,
            fromY = listenerPose.y,
            fromZ = listenerPose.z,
            toX = candidate.x,
            toY = candidate.y,
            toZ = candidate.z,
        )
        if (hitObstacle != null) {
            vibrate(75L, 240)
            if (!player.play3dWallBump(hitObstacle.impactX, hitObstacle.impactY, hitObstacle.impactZ)) {
                sfx.playWallBump()
            }
            speak("Chạm ${hitObstacle.wall.label}")
            return
        }
        val next = candidate
        listenerPose = next
        val effNext = effectiveListenerPose(next)
        player.updateListenerPose(effNext)
        syncHeldSpeakerWithPose(effNext)

        if (hitWall) {
            val isSolidBoundary = when {
                rawY > halfY -> safePreset.hasNorthWall
                rawY < -halfY -> safePreset.hasSouthWall
                rawX > halfX -> safePreset.hasEastWall
                rawX < -halfX -> safePreset.hasWestWall
                rawZ > maxZ -> safePreset.hasCeiling
                else -> safePreset.hasFloor
            }
            if (isSolidBoundary) {
                vibrate(75L, 240)
                val impactX = when {
                    rawX > halfX -> next.x + 0.55f
                    rawX < -halfX -> next.x - 0.55f
                    else -> next.x
                }
                val impactY = when {
                    rawY > halfY -> next.y + 0.55f
                    rawY < -halfY -> next.y - 0.55f
                    else -> next.y
                }
                val impactZ = when {
                    rawZ > maxZ -> next.z + 0.55f
                    rawZ < minZ -> 0.10f
                    else -> next.z
                }
                if (!player.play3dWallBump(impactX, impactY, impactZ)) {
                    sfx.playWallBump()
                }
            } else {
                vibrate(40L, 150)
                roomFeedback { sfx.playLimitError() }
            }
            val wallLabel = when {
                rawY > halfY -> if (safePreset.hasNorthWall) "Chạm tường Bắc" else "Chạm mép Bắc"
                rawY < -halfY -> if (safePreset.hasSouthWall) "Chạm tường Nam" else "Chạm mép Nam"
                rawX > halfX -> if (safePreset.hasEastWall) "Chạm tường Đông" else "Chạm mép Đông"
                rawX < -halfX -> if (safePreset.hasWestWall) "Chạm tường Tây" else "Chạm mép Tây"
                rawZ > maxZ -> if (safePreset.hasCeiling) "Chạm trần" else "Đạt độ cao tối đa"
                else -> if (safePreset.hasFloor) "Chạm sàn" else "Đạt độ cao tối thiểu"
            }
            speak(wallLabel)
        } else {
            vibrate(32L, 175)
            if (dz != 0f) {
                if (!player.play3dElevate(next, dz > 0f)) {
                    sfx.playElevate(dz > 0f)
                }
            } else {
                if (!player.play3dFootstep(next, isSoftFloor)) {
                    sfx.playFootstep(isSoftFloor)
                }
            }
            val nearby = if (heldDeviceId == null) player.findNearestDevice(next.x, next.y, next.z, 0.75f) else null
            if (nearby != null && nearby.id != lastNearbyDeviceId) {
                lastNearbyDeviceId = nearby.id
                speak("Gần loa ${nearby.slotIndex + 1}: ${nearby.displayName}")
            } else if (nearby == null) {
                lastNearbyDeviceId = null
            }
        }
    }

    val speakerAdvancedItems = listOf(
        SpeakerControlItem.DIRECTIVITY_POWER,
        SpeakerControlItem.TELEMETRY,
        SpeakerControlItem.HELP,
    )
    val speakerItems = buildList {
        if (!listeningOnly) {
            add(SpeakerControlItem.PLAY_PAUSE)
            add(SpeakerControlItem.SEEK)
            add(SpeakerControlItem.LOOP)
        }
        add(SpeakerControlItem.VOLUME)
        add(SpeakerControlItem.SPEAKER_TYPE)
        add(SpeakerControlItem.MUTE)
        add(SpeakerControlItem.SOLO)
        add(SpeakerControlItem.SOURCE_WIDTH)
        add(SpeakerControlItem.DIRECTIVITY)
        add(SpeakerControlItem.SPEAKER_YAW)
        add(SpeakerControlItem.SPEAKER_PITCH)
        add(SpeakerControlItem.MOVE_SPEAKER_HERE)
        add(SpeakerControlItem.TELEPORT_TO_SPEAKER)
        add(SpeakerControlItem.SPEAKER_ADVANCED)
        add(SpeakerControlItem.DELETE_SPEAKER)
        add(SpeakerControlItem.HELP)
    }

    val environmentItems = listOf(
        EnvironmentSettingItem.REFLECTIONS_MIX,
        EnvironmentSettingItem.DIRECT_MIX,
        EnvironmentSettingItem.ROOM_EDITOR,
        EnvironmentSettingItem.MOVEMENT_MODE,
        EnvironmentSettingItem.HEAD_TRACKING,
        EnvironmentSettingItem.RECENTER_HEAD_TRACKING,
        EnvironmentSettingItem.LIVE_QUALITY,
        EnvironmentSettingItem.ADVANCED_SETTINGS,
        EnvironmentSettingItem.HELP,
    )
    val environmentAdvancedItems = buildList {
        add(EnvironmentSettingItem.HRTF)
        if (!listeningOnly) add(EnvironmentSettingItem.HEADPHONE_EQ)
        add(EnvironmentSettingItem.IR_DURATION)
        add(EnvironmentSettingItem.PLAYBACK_BUFFER)
        add(EnvironmentSettingItem.SIMULATION_THREADS)
        add(EnvironmentSettingItem.DSP_THREADS)
        add(EnvironmentSettingItem.DOPPLER)
        add(EnvironmentSettingItem.HELP)
    }

    val roomEditorItems = listOf(
        RoomEditorItem.ROOM_WIDTH,
        RoomEditorItem.ROOM_LENGTH,
        RoomEditorItem.ROOM_HEIGHT,
        RoomEditorItem.FLOOR_MATERIAL,
        RoomEditorItem.CEILING_TOGGLE,
        RoomEditorItem.CEILING_MATERIAL,
        RoomEditorItem.ALL_WALLS_MATERIAL,
        RoomEditorItem.NORTH_WALL,
        RoomEditorItem.SOUTH_WALL,
        RoomEditorItem.EAST_WALL,
        RoomEditorItem.WEST_WALL,
        RoomEditorItem.ADD_WALL_OBSTACLE,
        RoomEditorItem.REMOVE_LAST_WALL,
        RoomEditorItem.MATERIAL_ADVANCED,
        RoomEditorItem.HELP,
    )
    fun handleSpeakerDetailAdjust(dev: EnvironmentAudioPlayer.PlacedAudioDevice, item: SpeakerControlItem, isUp: Boolean) {
        deleteConfirmArmedForId = null
        val sign = if (isUp) 1f else -1f
        when (item) {
            SpeakerControlItem.PLAY_PAUSE -> {
                val updated = player.toggleDevicePlayback(dev.id) ?: return
                vibrate(25L, 140)
                roomFeedback { sfx.playAdjustTick(updated.isPlaying) }
                speak(if (updated.isPlaying) "Đang phát loa ${updated.slotIndex + 1}." else "Đã tạm dừng loa ${updated.slotIndex + 1}.")
            }
            SpeakerControlItem.SEEK -> {
                val pair = player.seekDeviceBySeconds(dev.id, sign * 5f) ?: return
                vibrate(20L, 120)
                roomFeedback { sfx.playAdjustTick(isUp) }
                speak("${if (isUp) "Tua tới" else "Tua lùi"}: ${formatTimeVi(pair.first)} trên ${formatTimeVi(pair.second)}.")
            }
            SpeakerControlItem.LOOP -> {
                val updated = player.toggleDeviceLoop(dev.id) ?: return
                vibrate(25L, 130)
                roomFeedback { sfx.playAdjustTick(updated.looping) }
                speak("Lặp lại: ${if (updated.looping) "Bật" else "Tắt"}.")
            }
            SpeakerControlItem.VOLUME -> {
                val updated = player.adjustDeviceGain(dev.id, sign * 0.10f) ?: return
                vibrate(20L, 120)
                roomFeedback { sfx.playAdjustTick(isUp) }
                speak("Âm lượng ${(updated.gain * 100f).roundToInt()} phần trăm.")
            }
            SpeakerControlItem.SPEAKER_TYPE -> {
                val types = SpeakerType.entries
                val nextType = types[(dev.speakerType.ordinal + if (isUp) 1 else types.size - 1) % types.size]
                val updated = player.setDeviceSpeakerType(dev.id, nextType) ?: return
                vibrate(25L, 140)
                roomFeedback { sfx.playAdjustTick(isUp) }
                speak("Loại loa: ${updated.speakerType.displayNameVi}.")
            }
            SpeakerControlItem.MUTE -> {
                val updated = player.toggleDeviceMute(dev.id) ?: return
                vibrate(25L, 130)
                roomFeedback { sfx.playAdjustTick(!updated.muted) }
                speak("Tắt tiếng: ${if (updated.muted) "Bật" else "Tắt"}.")
            }
            SpeakerControlItem.SOLO -> {
                val updated = player.toggleDeviceSolo(dev.id) ?: return
                vibrate(25L, 130)
                roomFeedback { sfx.playAdjustTick(updated.solo) }
                speak("Nghe riêng: ${if (updated.solo) "Bật" else "Tắt"}.")
            }
            SpeakerControlItem.SOURCE_WIDTH -> {
                val updated = player.adjustDeviceRadius(dev.id, sign * 0.15f) ?: return
                vibrate(20L, 120)
                roomFeedback { sfx.playAdjustTick(isUp) }
                speak("Độ rộng nguồn âm ${formatCoord(updated.radiusM)} mét.")
            }
            SpeakerControlItem.DIRECTIVITY -> {
                val updated = player.adjustDeviceDirectivity(dev.id, sign * 0.10f) ?: return
                vibrate(20L, 120)
                roomFeedback { sfx.playAdjustTick(isUp) }
                speak("Tính định hướng ${(updated.directivityWeight * 100f).roundToInt()} phần trăm.")
            }
            SpeakerControlItem.DIRECTIVITY_POWER -> {
                val updated = player.adjustDeviceDirectivityPower(dev.id, sign * 0.5f) ?: return
                vibrate(20L, 120)
                roomFeedback { sfx.playAdjustTick(isUp) }
                speak("Độ hẹp chùm định hướng ${formatCoord(updated.directivityPower)}.")
            }
            SpeakerControlItem.SPEAKER_YAW -> {
                val updated = player.rotateDeviceYaw(dev.id, sign * 45f) ?: return
                vibrate(20L, 120)
                roomFeedback { sfx.playTurnTick() }
                speak("Hướng quay loa: ${formatFacingVi(updated.yawDeg)}.")
            }
            SpeakerControlItem.SPEAKER_PITCH -> {
                val updated = player.adjustDevicePitch(dev.id, sign * 15f) ?: return
                vibrate(20L, 120)
                roomFeedback { sfx.playAdjustTick(isUp) }
                val p = updated.pitchDeg.roundToInt()
                val label = when {
                    p > 0 -> "Ngẩng $p độ"
                    p < 0 -> "Cúi ${-p} độ"
                    else -> "Ngang 0 độ"
                }
                speak("Góc ngẩng cúi mặt loa: $label.")
            }
            else -> {
                // Non-adjustable action items ignore up/down swipes to avoid accidental changes.
                vibrate(15L, 80)
                speak("${item.titleVi}")
            }
        }
    }

    fun handleSpeakerDetailActivate(dev: EnvironmentAudioPlayer.PlacedAudioDevice, item: SpeakerControlItem) {
        when (item) {
            SpeakerControlItem.PLAY_PAUSE,
            SpeakerControlItem.LOOP,
            SpeakerControlItem.MUTE,
            SpeakerControlItem.SOLO,
            -> handleSpeakerDetailAdjust(dev, item, isUp = true)

            SpeakerControlItem.TELEMETRY -> {
                vibrate(25L, 130)
                val t = player.readDeviceTelemetry(dev.id)
                if (t == null) {
                    speak("Loa ${dev.slotIndex + 1} ở X ${formatCoord(dev.x)}, Y ${formatCoord(dev.y)}, cao ${formatCoord(dev.z)} mét.")
                } else {
                    val occPct = ((1f - t.occlusionFactor) * 100f).roundToInt().coerceIn(0, 100)
                    speak("Cách ${formatCoord(t.distanceMeters)} mét, chắn $occPct%, vang ${formatCoord(t.averageRt60Seconds)} giây.")
                }
            }

            SpeakerControlItem.MOVE_SPEAKER_HERE -> {
                val (px, py, pz) = positionInFrontOf(effectiveListenerPose(), 0.45f)
                val moved = player.moveDevice(dev.id, px, py, pz)
                menuState = EnvironmentMenuState.ROOM
                deleteConfirmArmedForId = null
                if (moved != null) {
                    vibrate(50L, 210)
                    player.play3dDeviceCue(moved.x, moved.y, moved.z, isPickup = false)
                    speak("Đặt loa ${moved.slotIndex + 1} tại X ${formatCoord(moved.x)}, Y ${formatCoord(moved.y)}.")
                }
            }

            SpeakerControlItem.TELEPORT_TO_SPEAKER -> {
                val targetPose = findSafeStandPoseNearSource(
                    room = roomDims,
                    walls = safePreset.walls,
                    sourceX = dev.x,
                    sourceY = dev.y,
                    sourceZ = dev.z,
                    fromPose = listenerPose,
                )
                listenerPose = targetPose
                val effTarget = effectiveListenerPose(targetPose)
                player.updateListenerPose(effTarget)
                syncHeldSpeakerWithPose(effTarget)
                menuState = EnvironmentMenuState.ROOM
                deleteConfirmArmedForId = null
                vibrate(40L, 180)
                speak("Đứng trước loa ${dev.slotIndex + 1}, hướng ${formatFacingVi(targetPose.yawDeg)}.")
            }

            SpeakerControlItem.DELETE_SPEAKER -> {
                if (deleteConfirmArmedForId != dev.id) {
                    deleteConfirmArmedForId = dev.id
                    vibrate(40L, 180)
                    val delMsg = if (dev.stereoGroupId != null) "Chạm đúp lần nữa để xóa cả cặp loa Stereo ${dev.displayName}." else "Chạm đúp lần nữa để xóa loa ${dev.slotIndex + 1}."
                    speak(delMsg)
                } else {
                    deleteConfirmArmedForId = null
                    player.removeDevice(dev.id)
                    val remaining = player.placedDevices.value
                    if (heldDeviceId != null && remaining.none { it.id == heldDeviceId }) {
                        heldDeviceId = null
                    }
                    vibrate(60L, 220)
                    roomFeedback { sfx.playLimitError() }
                    val deletedLabel = if (dev.stereoGroupId != null) "cặp loa Stereo" else "loa ${dev.slotIndex + 1}"
                    if (remaining.isEmpty()) {
                        menuState = EnvironmentMenuState.ROOM
                        speak("Đã xóa $deletedLabel. Về phòng.")
                    } else {
                        menuState = EnvironmentMenuState.SPEAKER_LIST
                        focusedSpeakerListIdx = focusedSpeakerListIdx.coerceIn(0, remaining.lastIndex)
                        speak("Đã xóa $deletedLabel.")
                    }
                }
            }

            SpeakerControlItem.SPEAKER_ADVANCED -> {
                focusedSpeakerAdvancedIdx = 0
                menuState = EnvironmentMenuState.SPEAKER_ADVANCED
                vibrate(35L, 160)
                roomFeedback { sfx.playMenuOpen() }
                speak("Cài đặt nâng cao. ${describeSpeakerControl(dev, speakerAdvancedItems[0])}")
            }

            SpeakerControlItem.HELP -> {
                openOptionGuide(menuState)
            }

            else -> {
                speak(describeSpeakerControl(dev, item))
            }
        }
    }

    fun handleMenuGesture(gesture: EnvironmentGesture) {
        if (menuState == EnvironmentMenuState.SPEAKER_LIST) {
            val list = placedDevices
            val total = list.size + 2
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    focusedSpeakerListIdx = (focusedSpeakerListIdx + 1) % total
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    announceFocusedSpeakerItem(list, focusedSpeakerListIdx)
                }
                EnvironmentGesture.MOVE_WEST -> {
                    focusedSpeakerListIdx = (focusedSpeakerListIdx - 1 + total) % total
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    announceFocusedSpeakerItem(list, focusedSpeakerListIdx)
                }
                EnvironmentGesture.EXIT_ENVIRONMENT -> closeMenuToRoom()
                else -> Unit
            }
        } else if (menuState == EnvironmentMenuState.ENVIRONMENT_SETTINGS) {
            val items = environmentItems
            val currentItem = items[focusedEnvSettingIdx.coerceIn(0, items.lastIndex)]
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    focusedEnvSettingIdx = (focusedEnvSettingIdx + 1) % items.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeEnvSetting(items[focusedEnvSettingIdx]))
                }
                EnvironmentGesture.MOVE_WEST -> {
                    focusedEnvSettingIdx = (focusedEnvSettingIdx - 1 + items.size) % items.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeEnvSetting(items[focusedEnvSettingIdx]))
                }
                EnvironmentGesture.MOVE_NORTH -> handleEnvSettingAdjust(currentItem, isUp = true)
                EnvironmentGesture.MOVE_SOUTH -> handleEnvSettingAdjust(currentItem, isUp = false)
                EnvironmentGesture.EXIT_ENVIRONMENT -> {
                    menuState = EnvironmentMenuState.SPEAKER_LIST
                    vibrate(25L, 130)
                    roomFeedback { sfx.playMenuTick() }
                    announceFocusedSpeakerItem(placedDevices, focusedSpeakerListIdx)
                }
                else -> Unit
            }
        } else if (menuState == EnvironmentMenuState.ENVIRONMENT_ADVANCED) {
            val items = environmentAdvancedItems
            val currentItem = items[focusedEnvAdvancedIdx.coerceIn(0, items.lastIndex)]
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    focusedEnvAdvancedIdx = (focusedEnvAdvancedIdx + 1) % items.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeEnvSetting(items[focusedEnvAdvancedIdx]))
                }
                EnvironmentGesture.MOVE_WEST -> {
                    focusedEnvAdvancedIdx = (focusedEnvAdvancedIdx - 1 + items.size) % items.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeEnvSetting(items[focusedEnvAdvancedIdx]))
                }
                EnvironmentGesture.MOVE_NORTH -> handleEnvSettingAdjust(currentItem, isUp = true)
                EnvironmentGesture.MOVE_SOUTH -> handleEnvSettingAdjust(currentItem, isUp = false)
                EnvironmentGesture.EXIT_ENVIRONMENT -> {
                    menuState = EnvironmentMenuState.ENVIRONMENT_SETTINGS
                    vibrate(25L, 130)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeEnvSetting(environmentItems[focusedEnvSettingIdx.coerceIn(0, environmentItems.lastIndex)]))
                }
                else -> Unit
            }
        } else if (menuState == EnvironmentMenuState.FILE_BROWSER) {
            val list = browserEntries
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    if (list.isNotEmpty()) {
                        focusedBrowserIdx = (focusedBrowserIdx + 1) % list.size
                        vibrate(20L, 110)
                        roomFeedback { sfx.playMenuTick() }
                        announceBrowserEntry(list[focusedBrowserIdx])
                    }
                }
                EnvironmentGesture.MOVE_WEST -> {
                    if (list.isNotEmpty()) {
                        focusedBrowserIdx = (focusedBrowserIdx - 1 + list.size) % list.size
                        vibrate(20L, 110)
                        roomFeedback { sfx.playMenuTick() }
                        announceBrowserEntry(list[focusedBrowserIdx])
                    }
                }
                EnvironmentGesture.EXIT_ENVIRONMENT -> {
                    if (browserFolderKey != null) {
                        vibrate(25L, 130)
                        roomFeedback { sfx.playMenuTick() }
                        openBrowserFolder(null, announceTitle = true)
                    } else {
                        closeMenuToRoom()
                    }
                }
                else -> Unit
            }
        } else if (menuState == EnvironmentMenuState.ADD_MODE_MENU) {
            val options = AddSpeakerModeOption.entries
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    focusedAddModeIdx = (focusedAddModeIdx + 1) % options.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(options[focusedAddModeIdx].labelVi)
                }
                EnvironmentGesture.MOVE_WEST -> {
                    focusedAddModeIdx = (focusedAddModeIdx - 1 + options.size) % options.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(options[focusedAddModeIdx].labelVi)
                }
                EnvironmentGesture.EXIT_ENVIRONMENT -> {
                    pendingAddUri = null
                    closeMenuToRoom()
                }
                else -> Unit
            }
        } else if (menuState == EnvironmentMenuState.SAVE_MENU) {
            val options = SaveMenuOption.entries
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    focusedSaveOptionIdx = (focusedSaveOptionIdx + 1) % options.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(options[focusedSaveOptionIdx].labelVi)
                }
                EnvironmentGesture.MOVE_WEST -> {
                    focusedSaveOptionIdx = (focusedSaveOptionIdx - 1 + options.size) % options.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(options[focusedSaveOptionIdx].labelVi)
                }
                EnvironmentGesture.EXIT_ENVIRONMENT -> closeMenuToRoom()
                else -> Unit
            }
        } else if (menuState == EnvironmentMenuState.GESTURE_GUIDE) {
            val total = gestureGuideTotalCount()
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    focusedGestureIdx = (focusedGestureIdx + 1) % total
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeGestureGuideItem(focusedGestureIdx))
                }
                EnvironmentGesture.MOVE_WEST -> {
                    focusedGestureIdx = (focusedGestureIdx - 1 + total) % total
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeGestureGuideItem(focusedGestureIdx))
                }
                EnvironmentGesture.EXIT_ENVIRONMENT -> closeMenuToRoom()
                else -> Unit
            }
        } else if (menuState == EnvironmentMenuState.ROOM_EDITOR) {
            val items = roomEditorItems
            val currentItem = items[focusedRoomEditorIdx.coerceIn(0, items.lastIndex)]
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    focusedRoomEditorIdx = (focusedRoomEditorIdx + 1) % items.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeRoomEditorItem(items[focusedRoomEditorIdx]))
                }
                EnvironmentGesture.MOVE_WEST -> {
                    focusedRoomEditorIdx = (focusedRoomEditorIdx - 1 + items.size) % items.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeRoomEditorItem(items[focusedRoomEditorIdx]))
                }
                EnvironmentGesture.MOVE_NORTH -> handleRoomEditorAdjust(currentItem, isUp = true)
                EnvironmentGesture.MOVE_SOUTH -> handleRoomEditorAdjust(currentItem, isUp = false)
                EnvironmentGesture.EXIT_ENVIRONMENT -> {
                    menuState = EnvironmentMenuState.ENVIRONMENT_SETTINGS
                    vibrate(25L, 130)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeEnvSetting(environmentItems[focusedEnvSettingIdx.coerceIn(0, environmentItems.lastIndex)]))
                }
                else -> Unit
            }
        } else if (menuState == EnvironmentMenuState.ROOM_MATERIAL_ADVANCED) {
            val items = roomMaterialAdvancedItems
            val currentItem = items[focusedRoomMatAdvancedIdx.coerceIn(0, items.lastIndex)]
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    focusedRoomMatAdvancedIdx = (focusedRoomMatAdvancedIdx + 1) % items.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeRoomEditorItem(items[focusedRoomMatAdvancedIdx]))
                }
                EnvironmentGesture.MOVE_WEST -> {
                    focusedRoomMatAdvancedIdx = (focusedRoomMatAdvancedIdx - 1 + items.size) % items.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeRoomEditorItem(items[focusedRoomMatAdvancedIdx]))
                }
                EnvironmentGesture.MOVE_NORTH -> handleRoomEditorAdjust(currentItem, isUp = true)
                EnvironmentGesture.MOVE_SOUTH -> handleRoomEditorAdjust(currentItem, isUp = false)
                EnvironmentGesture.EXIT_ENVIRONMENT -> {
                    menuState = EnvironmentMenuState.ROOM_EDITOR
                    vibrate(25L, 130)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeRoomEditorItem(roomEditorItems[focusedRoomEditorIdx.coerceIn(0, roomEditorItems.lastIndex)]))
                }
                else -> Unit
            }
        } else if (menuState == EnvironmentMenuState.OPTION_GUIDE) {
            val total = optionGuideItems.size
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    focusedOptionGuideIdx = (focusedOptionGuideIdx + 1) % total
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(optionGuideItems[focusedOptionGuideIdx])
                }
                EnvironmentGesture.MOVE_WEST -> {
                    focusedOptionGuideIdx = (focusedOptionGuideIdx - 1 + total) % total
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(optionGuideItems[focusedOptionGuideIdx])
                }
                EnvironmentGesture.EXIT_ENVIRONMENT -> {
                    menuState = optionGuideReturnMenu
                    vibrate(25L, 130)
                    roomFeedback { sfx.playMenuTick() }
                    when (optionGuideReturnMenu) {
                        EnvironmentMenuState.SPEAKER_DETAIL -> {
                            val dev = placedDevices.firstOrNull { it.id == selectedSpeakerId }
                            if (dev != null) speak(describeSpeakerControl(dev, speakerItems[focusedControlIdx.coerceIn(0, speakerItems.lastIndex)]))
                            else announceFocusedSpeakerItem(placedDevices, focusedSpeakerListIdx)
                        }
                        EnvironmentMenuState.ENVIRONMENT_SETTINGS -> {
                            speak(describeEnvSetting(environmentItems[focusedEnvSettingIdx.coerceIn(0, environmentItems.lastIndex)]))
                        }
                        EnvironmentMenuState.ENVIRONMENT_ADVANCED -> {
                            speak(describeEnvSetting(environmentAdvancedItems[focusedEnvAdvancedIdx.coerceIn(0, environmentAdvancedItems.lastIndex)]))
                        }
                        EnvironmentMenuState.ROOM_EDITOR -> {
                            speak(describeRoomEditorItem(roomEditorItems[focusedRoomEditorIdx.coerceIn(0, roomEditorItems.lastIndex)]))
                        }
                        EnvironmentMenuState.ROOM_MATERIAL_ADVANCED -> {
                            speak(describeRoomEditorItem(roomMaterialAdvancedItems[focusedRoomMatAdvancedIdx.coerceIn(0, roomMaterialAdvancedItems.lastIndex)]))
                        }
                        EnvironmentMenuState.SPEAKER_ADVANCED -> {
                            val dev = placedDevices.firstOrNull { it.id == selectedSpeakerId }
                            if (dev != null) speak(describeSpeakerControl(dev, speakerAdvancedItems[focusedSpeakerAdvancedIdx.coerceIn(0, speakerAdvancedItems.lastIndex)]))
                            else announceFocusedSpeakerItem(placedDevices, focusedSpeakerListIdx)
                        }
                        else -> announceFocusedSpeakerItem(placedDevices, focusedSpeakerListIdx)
                    }
                }
                else -> Unit
            }
        } else if (menuState == EnvironmentMenuState.GESTURE_REBIND) {
            val targetAction = rebindingAction ?: run {
                menuState = EnvironmentMenuState.GESTURE_GUIDE
                return
            }
            val candidates = rebindChoices
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    focusedRebindIdx = (focusedRebindIdx + 1) % candidates.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeRebindCandidate(targetAction, candidates[focusedRebindIdx]))
                }
                EnvironmentGesture.MOVE_WEST -> {
                    focusedRebindIdx = (focusedRebindIdx - 1 + candidates.size) % candidates.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeRebindCandidate(targetAction, candidates[focusedRebindIdx]))
                }
                EnvironmentGesture.EXIT_ENVIRONMENT -> {
                    rebindingAction = null
                    menuState = EnvironmentMenuState.GESTURE_GUIDE
                    vibrate(25L, 130)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeGestureGuideItem(focusedGestureIdx))
                }
                else -> Unit
            }
        } else if (menuState == EnvironmentMenuState.SPEAKER_DETAIL) {
            val dev = placedDevices.firstOrNull { it.id == selectedSpeakerId }
            if (dev == null) {
                closeMenuToRoom()
                return
            }
            val items = speakerItems
            val currentItem = items[focusedControlIdx.coerceIn(0, items.lastIndex)]
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    deleteConfirmArmedForId = null
                    focusedControlIdx = (focusedControlIdx + 1) % items.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeSpeakerControl(dev, items[focusedControlIdx]))
                }
                EnvironmentGesture.MOVE_WEST -> {
                    deleteConfirmArmedForId = null
                    focusedControlIdx = (focusedControlIdx - 1 + items.size) % items.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeSpeakerControl(dev, items[focusedControlIdx]))
                }
                EnvironmentGesture.MOVE_NORTH -> handleSpeakerDetailAdjust(dev, currentItem, isUp = true)
                EnvironmentGesture.MOVE_SOUTH -> handleSpeakerDetailAdjust(dev, currentItem, isUp = false)
                EnvironmentGesture.EXIT_ENVIRONMENT -> {
                    deleteConfirmArmedForId = null
                    menuState = EnvironmentMenuState.SPEAKER_LIST
                    vibrate(25L, 130)
                    speak("Quay lại danh sách loa.")
                    announceFocusedSpeakerItem(placedDevices, focusedSpeakerListIdx)
                }
                else -> Unit
            }
        } else if (menuState == EnvironmentMenuState.SPEAKER_ADVANCED) {
            val dev = placedDevices.firstOrNull { it.id == selectedSpeakerId }
            if (dev == null) {
                closeMenuToRoom()
                return
            }
            val items = speakerAdvancedItems
            val currentItem = items[focusedSpeakerAdvancedIdx.coerceIn(0, items.lastIndex)]
            when (gesture) {
                EnvironmentGesture.MOVE_EAST -> {
                    focusedSpeakerAdvancedIdx = (focusedSpeakerAdvancedIdx + 1) % items.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeSpeakerControl(dev, items[focusedSpeakerAdvancedIdx]))
                }
                EnvironmentGesture.MOVE_WEST -> {
                    focusedSpeakerAdvancedIdx = (focusedSpeakerAdvancedIdx - 1 + items.size) % items.size
                    vibrate(20L, 110)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeSpeakerControl(dev, items[focusedSpeakerAdvancedIdx]))
                }
                EnvironmentGesture.MOVE_NORTH -> handleSpeakerDetailAdjust(dev, currentItem, isUp = true)
                EnvironmentGesture.MOVE_SOUTH -> handleSpeakerDetailAdjust(dev, currentItem, isUp = false)
                EnvironmentGesture.EXIT_ENVIRONMENT -> {
                    menuState = EnvironmentMenuState.SPEAKER_DETAIL
                    vibrate(25L, 130)
                    roomFeedback { sfx.playMenuTick() }
                    speak(describeSpeakerControl(dev, speakerItems[focusedControlIdx.coerceIn(0, speakerItems.lastIndex)]))
                }
                else -> Unit
            }
        }
    }

    fun handleSingleFingerDoubleTap() {
        when (menuState) {
            EnvironmentMenuState.ROOM -> {
                if (listeningOnly) {
                    speak("Dùng nút phát hoặc dừng của Nghe nhạc.")
                } else if (placedDevices.isEmpty()) {
                    speak("Chưa có loa nào.")
                } else {
                    val nowPlaying = player.toggleAllPlayback()
                    vibrate(30L, 150)
                    speak(if (nowPlaying) "Phát tất cả." else "Tạm dừng tất cả.")
                }
            }
            EnvironmentMenuState.SPEAKER_LIST -> {
                val list = placedDevices
                val total = list.size + 2
                val safeIdx = focusedSpeakerListIdx.coerceIn(0, total - 1)
                if (safeIdx == list.size) {
                    focusedEnvSettingIdx = 0
                    menuState = EnvironmentMenuState.ENVIRONMENT_SETTINGS
                    vibrate(35L, 160)
                    roomFeedback { sfx.playMenuOpen() }
                    speak("Thiết lập môi trường. ${describeEnvSetting(environmentItems[0])}")
                    return
                }
                if (safeIdx == list.size + 1) {
                    openOptionGuide(EnvironmentMenuState.SPEAKER_LIST)
                    return
                }
                val dev = list[safeIdx]
                selectedSpeakerId = dev.id
                focusedControlIdx = 0
                deleteConfirmArmedForId = null
                menuState = EnvironmentMenuState.SPEAKER_DETAIL
                vibrate(35L, 160)
                speak("Loa ${dev.slotIndex + 1}. ${describeSpeakerControl(dev, speakerItems[0])}")
            }
            EnvironmentMenuState.ENVIRONMENT_SETTINGS -> {
                val items = environmentItems
                val currentItem = items[focusedEnvSettingIdx.coerceIn(0, items.lastIndex)]
                if (currentItem == EnvironmentSettingItem.MOVEMENT_MODE ||
                    currentItem == EnvironmentSettingItem.HEAD_TRACKING ||
                    currentItem == EnvironmentSettingItem.RECENTER_HEAD_TRACKING ||
                    currentItem == EnvironmentSettingItem.HRTF ||
                    currentItem == EnvironmentSettingItem.HEADPHONE_EQ ||
                    currentItem == EnvironmentSettingItem.LIVE_QUALITY ||
                    currentItem == EnvironmentSettingItem.IR_DURATION ||
                    currentItem == EnvironmentSettingItem.PLAYBACK_BUFFER ||
                    currentItem == EnvironmentSettingItem.SIMULATION_THREADS ||
                    currentItem == EnvironmentSettingItem.DSP_THREADS ||
                    currentItem == EnvironmentSettingItem.DOPPLER
                ) {
                    handleEnvSettingAdjust(currentItem, isUp = true)
                } else if (currentItem == EnvironmentSettingItem.ROOM_EDITOR) {
                    focusedRoomEditorIdx = 0
                    menuState = EnvironmentMenuState.ROOM_EDITOR
                    vibrate(35L, 160)
                    roomFeedback { sfx.playMenuOpen() }
                    speak("Chỉnh phòng và vật liệu. ${describeRoomEditorItem(roomEditorItems[0])}")
                } else if (currentItem == EnvironmentSettingItem.ADVANCED_SETTINGS) {
                    focusedEnvAdvancedIdx = 0
                    menuState = EnvironmentMenuState.ENVIRONMENT_ADVANCED
                    vibrate(35L, 160)
                    roomFeedback { sfx.playMenuOpen() }
                    speak("Cài đặt nâng cao. ${describeEnvSetting(environmentAdvancedItems[0])}")
                } else if (currentItem == EnvironmentSettingItem.HELP) {
                    openOptionGuide(EnvironmentMenuState.ENVIRONMENT_SETTINGS)
                } else {
                    speak(describeEnvSetting(currentItem))
                }
            }
            EnvironmentMenuState.ENVIRONMENT_ADVANCED -> {
                val items = environmentAdvancedItems
                val currentItem = items[focusedEnvAdvancedIdx.coerceIn(0, items.lastIndex)]
                if (currentItem == EnvironmentSettingItem.HELP) {
                    openOptionGuide(EnvironmentMenuState.ENVIRONMENT_ADVANCED)
                } else {
                    handleEnvSettingAdjust(currentItem, isUp = true)
                }
            }
            EnvironmentMenuState.FILE_BROWSER -> {
                val list = browserEntries
                if (list.isEmpty()) {
                    closeMenuToRoom()
                    return
                }
                val entry = list[focusedBrowserIdx.coerceIn(0, list.lastIndex)]
                if (entry.isFolder) {
                    vibrate(25L, 130)
                    roomFeedback { sfx.playMenuOpen() }
                    openBrowserFolder(if (entry.isParent) null else entry.folderKey, announceTitle = true)
                } else {
                    val chosenUri = entry.contentUri ?: return
                    val displayName = entry.displayName.substringBeforeLast('.').ifBlank { "Loa" }
                    promptOrAddAudioFile(chosenUri, displayName)
                }
            }
            EnvironmentMenuState.ADD_MODE_MENU -> {
                val uri = pendingAddUri
                val name = pendingAddName
                pendingAddUri = null
                val option = AddSpeakerModeOption.entries[focusedAddModeIdx.coerceIn(0, AddSpeakerModeOption.entries.lastIndex)]
                val stereo = option == AddSpeakerModeOption.STEREO_PAIR
                if (uri != null) {
                    loadSelectedAudioFile(uri, name, asStereoPair = stereo)
                } else if (layoutOnly) {
                    placeEditableSpeaker(asStereoPair = stereo)
                } else {
                    closeMenuToRoom()
                }
            }
            EnvironmentMenuState.SAVE_MENU -> {
                val option = SaveMenuOption.entries[focusedSaveOptionIdx.coerceIn(0, SaveMenuOption.entries.lastIndex)]
                when (option) {
                    SaveMenuOption.QUICK_SAVE -> {
                        menuState = EnvironmentMenuState.ROOM
                        vibrate(40L, 180)
                        startExportWithName(null)
                    }
                    SaveMenuOption.MANUAL_NAME -> {
                        menuState = EnvironmentMenuState.ROOM
                        vibrate(35L, 160)
                        roomFeedback { sfx.playMenuOpen() }
                        saveFileNameInput = ""
                        showSaveDialog = true
                        speak("Nhập tên tệp.")
                    }
                    SaveMenuOption.CANCEL -> closeMenuToRoom()
                }
            }
            EnvironmentMenuState.SPEAKER_DETAIL -> {
                val dev = placedDevices.firstOrNull { it.id == selectedSpeakerId } ?: run {
                    closeMenuToRoom()
                    return
                }
                val item = speakerItems[focusedControlIdx.coerceIn(0, speakerItems.lastIndex)]
                handleSpeakerDetailActivate(dev, item)
            }
            EnvironmentMenuState.SPEAKER_ADVANCED -> {
                val dev = placedDevices.firstOrNull { it.id == selectedSpeakerId } ?: run {
                    closeMenuToRoom()
                    return
                }
                val item = speakerAdvancedItems[focusedSpeakerAdvancedIdx.coerceIn(0, speakerAdvancedItems.lastIndex)]
                handleSpeakerDetailActivate(dev, item)
            }
            EnvironmentMenuState.ROOM_EDITOR -> {
                handleRoomEditorActivate(roomEditorItems[focusedRoomEditorIdx.coerceIn(0, roomEditorItems.lastIndex)])
            }
            EnvironmentMenuState.ROOM_MATERIAL_ADVANCED -> {
                handleRoomEditorActivate(roomMaterialAdvancedItems[focusedRoomMatAdvancedIdx.coerceIn(0, roomMaterialAdvancedItems.lastIndex)])
            }
            EnvironmentMenuState.OPTION_GUIDE -> {
                speak(optionGuideItems[focusedOptionGuideIdx.coerceIn(0, optionGuideItems.lastIndex)])
            }
            EnvironmentMenuState.GESTURE_GUIDE -> {
                val actions = EnvironmentRoomAction.entries
                val hasReset = roomGestureMap.hasAnyCustomBinding()
                when {
                    focusedGestureIdx in actions.indices -> {
                        val action = actions[focusedGestureIdx]
                        val candidates = rebindChoices
                        val current = roomGestureMap.gestureFor(action)
                        rebindingAction = action
                        focusedRebindIdx = candidates.indexOf(current).coerceAtLeast(0)
                        menuState = EnvironmentMenuState.GESTURE_REBIND
                        vibrate(35L, 160)
                        roomFeedback { sfx.playMenuOpen() }
                        speak("${action.labelVi}. ${describeRebindCandidate(action, candidates[focusedRebindIdx])}")
                    }
                    hasReset && focusedGestureIdx == actions.size -> {
                        roomGestureMap = EnvironmentGestureBindingsStore.resetAll(context)
                        focusedGestureIdx = 0
                        vibrate(30L, 150)
                        roomFeedback { sfx.playAdjustTick(false) }
                        speak("Đã đặt lại cử chỉ.")
                    }
                    else -> speak(describeGestureGuideItem(focusedGestureIdx))
                }
            }
            EnvironmentMenuState.GESTURE_REBIND -> {
                val targetAction = rebindingAction ?: run {
                    menuState = EnvironmentMenuState.GESTURE_GUIDE
                    return
                }
                val candidates = rebindChoices
                val candidate = candidates[focusedRebindIdx.coerceIn(0, candidates.lastIndex)]
                val res = roomGestureMap.assign(targetAction, candidate)
                roomGestureMap = res.map
                EnvironmentGestureBindingsStore.save(context, res.map)
                rebindingAction = null
                menuState = EnvironmentMenuState.GESTURE_GUIDE
                vibrate(30L, 150)
                roomFeedback { sfx.playAdjustTick(true) }
                val swapped = res.swappedAction
                if (swapped != null) {
                    speak("Đã đổi ${targetAction.labelVi} và ${swapped.labelVi}.")
                } else {
                    speak("Đã gán ${candidate.labelVi}.")
                }
            }
        }
    }

    fun executeRoomAction(action: EnvironmentRoomAction) {
        when (action) {
            EnvironmentRoomAction.MOVE_NORTH -> {
                if (moveRelativeToFacing) {
                    val yawRad = Math.toRadians(effectiveListenerPose().yawDeg.toDouble())
                    moveListener((sin(yawRad) * stepMeters).toFloat(), (cos(yawRad) * stepMeters).toFloat(), 0f, "Tiến")
                } else {
                    moveListener(0f, stepMeters, 0f, "Bắc")
                }
            }
            EnvironmentRoomAction.MOVE_SOUTH -> {
                if (moveRelativeToFacing) {
                    val yawRad = Math.toRadians(effectiveListenerPose().yawDeg.toDouble())
                    moveListener((-sin(yawRad) * stepMeters).toFloat(), (-cos(yawRad) * stepMeters).toFloat(), 0f, "Lùi")
                } else {
                    moveListener(0f, -stepMeters, 0f, "Nam")
                }
            }
            EnvironmentRoomAction.MOVE_WEST -> {
                if (moveRelativeToFacing) {
                    val yawRad = Math.toRadians(effectiveListenerPose().yawDeg.toDouble())
                    moveListener((-cos(yawRad) * stepMeters).toFloat(), (sin(yawRad) * stepMeters).toFloat(), 0f, "Sang trái")
                } else {
                    moveListener(-stepMeters, 0f, 0f, "Tây")
                }
            }
            EnvironmentRoomAction.MOVE_EAST -> {
                if (moveRelativeToFacing) {
                    val yawRad = Math.toRadians(effectiveListenerPose().yawDeg.toDouble())
                    moveListener((cos(yawRad) * stepMeters).toFloat(), (-sin(yawRad) * stepMeters).toFloat(), 0f, "Sang phải")
                } else {
                    moveListener(stepMeters, 0f, 0f, "Đông")
                }
            }
            EnvironmentRoomAction.MOVE_Z_UP -> moveListener(0f, 0f, stepMeters, "Lên cao")
            EnvironmentRoomAction.MOVE_Z_DOWN -> moveListener(0f, 0f, -stepMeters, "Xuống thấp")

            EnvironmentRoomAction.READ_COORDINATES -> {
                vibrate(25L, 120)
                val held = heldDeviceId?.let { id -> placedDevices.firstOrNull { it.id == id } }
                val nearby = player.findNearestDevice(listenerPose.x, listenerPose.y, listenerPose.z, 0.85f)
                val extra = when {
                    held != null -> " Đang cầm loa ${held.slotIndex + 1}, ${held.displayName}."
                    nearby != null -> " Tại đây có loa ${nearby.slotIndex + 1}, ${nearby.displayName}."
                    else -> ""
                }
                speak("X ${formatCoord(listenerPose.x)}, Y ${formatCoord(listenerPose.y)}, Z ${formatCoord(listenerPose.z)}, trước mặt hướng ${formatFacingVi(effectiveListenerPose().yawDeg)}.$extra")
            }

            EnvironmentRoomAction.READ_ENVIRONMENT_INFO -> {
                vibrate(25L, 120)
                val rt60 = player.readAverageRt60Seconds()
                val rt60Text = if (rt60 != null) " Độ vang trung bình ${formatCoord(rt60)} giây." else ""
                speak("${safePreset.name}, ${placedDevices.size} loa, HRTF $activeHrtfLabel.$rt60Text")
            }

            EnvironmentRoomAction.TOGGLE_STEP_SIZE -> {
                stepMeters = if (stepMeters < 0.75f) 1.0f else 0.5f
                vibrate(30L, 140)
                speak("Cỡ bước ${formatCoord(stepMeters)} mét.")
            }

            EnvironmentRoomAction.EXIT_ENVIRONMENT -> {
                vibrate(40L, 180)
                roomFeedback { sfx.playExit() }
                onExit()
            }

            EnvironmentRoomAction.TOGGLE_PLAY_ALL -> {
                if (listeningOnly) {
                    sendRoomTransport("toggle_play_pause")
                } else if (placedDevices.isEmpty()) {
                    speak("Chưa có loa nào.")
                } else {
                    val nowPlaying = player.toggleAllPlayback()
                    vibrate(30L, 150)
                    speak(if (nowPlaying) "Phát tất cả." else "Tạm dừng tất cả.")
                }
            }

            EnvironmentRoomAction.ADD_AUDIO_DEVICE -> {
                if (isLoadingDevice) {
                    speak("Đang nạp tệp.")
                } else if (placedDevices.size >= EnvironmentAudioPlayer.MAX_DEVICES) {
                    vibrate(80L, 240)
                    roomFeedback { sfx.playLimitError() }
                    speak("Đã đủ ${EnvironmentAudioPlayer.MAX_DEVICES} loa.")
                } else if (layoutOnly) {
                    promptOrAddAudioFile(null, "Loa")
                } else if (sharedInput != null) {
                    promptOrAddAudioFile(sharedInput, session.song?.label ?: "Bài đang nghe")
                } else if (session.song != null) {
                    session.song?.let { promptOrAddAudioFile(Uri.parse(it.uriText), it.label) }
                } else if (listeningOnly) {
                    speak("Chưa có bài đang nghe.")
                } else if (EnvironmentFileBrowser.hasAudioStoragePermission(context)) {
                    vibrate(35L, 160)
                    roomFeedback { sfx.playMenuOpen() }
                    openBrowserFolder(EnvironmentFileBrowser.loadLastFolder(context), announceTitle = true)
                } else {
                    vibrate(35L, 160)
                    roomFeedback { sfx.playMenuOpen() }
                    showStoragePermissionDialog = true
                    speak("Cần cấp quyền truy cập tệp.")
                }
            }

            EnvironmentRoomAction.PICK_OR_PLACE_DEVICE -> {
                val currentlyHeldId = heldDeviceId
                if (currentlyHeldId == null) {
                    val target = player.findNearestDevice(listenerPose.x, listenerPose.y, listenerPose.z, 0.85f)
                    if (target == null) {
                        vibrate(70L, 220)
                        roomFeedback { sfx.playLimitError() }
                        speak("Không có loa nào ở tọa độ này.")
                    } else {
                        heldDeviceId = target.id
                        val (hx, hy, hz) = positionInFrontOf(effectiveListenerPose(), 0.4f)
                        player.moveDevice(target.id, hx, hy, hz)
                        vibrate(40L, 180)
                        player.play3dDeviceCue(hx, hy, hz, isPickup = true)
                        speak("Nhấc loa ${target.slotIndex + 1}: ${target.displayName}.")
                    }
                } else {
                    val (px, py, pz) = positionInFrontOf(effectiveListenerPose(), 0.45f)
                    val moved = player.moveDevice(currentlyHeldId, px, py, pz)
                    heldDeviceId = null
                    if (moved != null) {
                        vibrate(50L, 210)
                        player.play3dDeviceCue(moved.x, moved.y, moved.z, isPickup = false)
                        speak("Đặt loa ${moved.slotIndex + 1} tại X ${formatCoord(moved.x)}, Y ${formatCoord(moved.y)}.")
                    } else {
                        speak("Không tìm thấy loa đang cầm.")
                    }
                }
            }

            EnvironmentRoomAction.OPEN_SAVE_MENU -> {
                if (listeningOnly) return
                if (placedDevices.isEmpty()) {
                    vibrate(70L, 220)
                    roomFeedback { sfx.playLimitError() }
                    speak("Chưa có loa nào để lưu.")
                } else {
                    player.pauseAll()
                    focusedSaveOptionIdx = 0
                    menuState = EnvironmentMenuState.SAVE_MENU
                    vibrate(40L, 180)
                    roomFeedback { sfx.playMenuOpen() }
                    speak("Lưu tệp. ${SaveMenuOption.entries[0].labelVi}.")
                }
            }

            EnvironmentRoomAction.OPEN_SPEAKER_MENU -> openSpeakerMenu()

            EnvironmentRoomAction.TURN_LEFT -> {
                val nextYaw = ((listenerPose.yawDeg - 45f) + 540f) % 360f - 180f
                val nextPose = listenerPose.copy(yawDeg = nextYaw)
                listenerPose = nextPose
                val effNext = effectiveListenerPose(nextPose)
                player.updateListenerPose(effNext)
                syncHeldSpeakerWithPose(effNext)
                vibrate(25L, 120)
                roomFeedback { sfx.playTurnTick() }
                speak("Hướng ${formatFacingVi(nextYaw)}")
            }

            EnvironmentRoomAction.TURN_RIGHT -> {
                val nextYaw = ((listenerPose.yawDeg + 45f) + 540f) % 360f - 180f
                val nextPose = listenerPose.copy(yawDeg = nextYaw)
                listenerPose = nextPose
                val effNext = effectiveListenerPose(nextPose)
                player.updateListenerPose(effNext)
                syncHeldSpeakerWithPose(effNext)
                vibrate(25L, 120)
                roomFeedback { sfx.playTurnTick() }
                speak("Hướng ${formatFacingVi(nextYaw)}")
            }

            EnvironmentRoomAction.SCAN_NEARBY_SPEAKERS -> {
                val list = placedDevices
                if (list.isEmpty()) {
                    vibrate(50L, 180)
                    speak("Chưa có loa nào.")
                } else {
                    val pose = effectiveListenerPose()
                    val summary = list.map { dev ->
                        val dx = dev.x - pose.x
                        val dy = dev.y - pose.y
                        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        val absAz = Math.toDegrees(atan2(dx.toDouble(), dy.toDouble())).toFloat()
                        val relAz = ((absAz - pose.yawDeg) + 540f) % 360f - 180f
                        val relDir = when {
                            abs(relAz) < 35f -> "trước mặt"
                            abs(relAz) > 145f -> "sau lưng"
                            relAz > 0f -> "bên phải"
                            else -> "bên trái"
                        }
                        dist to "Loa ${dev.slotIndex + 1} $relDir ${formatCoord(dist)} mét"
                    }.sortedBy { it.first }.joinToString(". ") { it.second }
                    vibrate(25L, 130)
                    speak("$summary.")
                }
            }

            EnvironmentRoomAction.RESET_LISTENER_POSITION -> {
                val resetPose = findSafeListenerSpawnPose(roomDims, safePreset.walls)
                listenerPose = resetPose
                val effNext = effectiveListenerPose(resetPose)
                player.updateListenerPose(effNext)
                syncHeldSpeakerWithPose(effNext)
                vibrate(30L, 150)
                roomFeedback { sfx.playTurnTick() }
                speak("Về giữa phòng.")
            }

            EnvironmentRoomAction.RECENTER_HEAD_TRACKING -> {
                if (!headTracker.isAvailable) {
                    vibrate(60L, 200)
                    roomFeedback { sfx.playLimitError() }
                    speak("Không có cảm biến xoay.")
                } else {
                    if (!headTrackingEnabled) {
                        headTrackingEnabled = true
                        headTracker.start()
                    }
                    headTracker.recenter()
                    headOrientationRef.yawDeg = 0f
                    headOrientationRef.pitchDeg = 0f
                    headOrientationRef.lastUiYawDeg = 0f
                    uiHeadYawDeg = 0f
                    player.updateListenerPose(effectiveListenerPose())
                    vibrate(25L, 140)
                    roomFeedback { sfx.playTurnTick() }
                    speak("Đã căn giữa.")
                }
            }

            EnvironmentRoomAction.SEEK_ALL_BACKWARD, EnvironmentRoomAction.SEEK_ALL_FORWARD -> {
                if (listeningOnly) return
                val list = placedDevices
                if (list.isEmpty()) {
                    vibrate(50L, 180)
                    speak("Chưa có loa nào.")
                } else {
                    val isFwd = action == EnvironmentRoomAction.SEEK_ALL_FORWARD
                    val delta = if (isFwd) 10f else -10f
                    val seenGroups = HashSet<String>()
                    for (dev in list) {
                        val gid = dev.stereoGroupId
                        if (gid == null || seenGroups.add(gid)) {
                            player.seekDeviceBySeconds(dev.id, delta)
                        }
                    }
                    vibrate(25L, 130)
                    roomFeedback { sfx.playAdjustTick(isFwd) }
                    speak(if (isFwd) "Tua tới 10 giây." else "Tua lùi 10 giây.")
                }
            }

            EnvironmentRoomAction.TURN_AROUND -> {
                val nextYaw = ((listenerPose.yawDeg + 180f) + 540f) % 360f - 180f
                val nextPose = listenerPose.copy(yawDeg = nextYaw)
                listenerPose = nextPose
                val effNext = effectiveListenerPose(nextPose)
                player.updateListenerPose(effNext)
                syncHeldSpeakerWithPose(effNext)
                vibrate(25L, 120)
                roomFeedback { sfx.playTurnTick() }
                speak("Hướng ${formatFacingVi(effNext.yawDeg)}")
            }

            EnvironmentRoomAction.RESTART_ALL_SPEAKERS -> {
                if (listeningOnly) return
                val list = placedDevices
                if (list.isEmpty()) {
                    vibrate(50L, 180)
                    speak("Chưa có loa nào.")
                } else {
                    val seenGroups = HashSet<String>()
                    for (dev in list) {
                        val gid = dev.stereoGroupId
                        if (gid == null || seenGroups.add(gid)) {
                            player.seekDeviceBySeconds(dev.id, -(dev.durationSeconds + 1f))
                        }
                    }
                    vibrate(25L, 140)
                    roomFeedback { sfx.playAdjustTick(false) }
                    speak("Về đầu bài.")
                }
            }

            EnvironmentRoomAction.TOGGLE_HEAD_TRACKING -> {
                handleEnvSettingAdjust(EnvironmentSettingItem.HEAD_TRACKING, isUp = true)
            }

            EnvironmentRoomAction.TOGGLE_MOVEMENT_MODE -> {
                handleEnvSettingAdjust(EnvironmentSettingItem.MOVEMENT_MODE, isUp = true)
            }

            EnvironmentRoomAction.OPEN_ENVIRONMENT_SETTINGS -> {
                focusedEnvSettingIdx = 0
                menuState = EnvironmentMenuState.ENVIRONMENT_SETTINGS
                vibrate(35L, 160)
                roomFeedback { sfx.playMenuOpen() }
                speak("Thiết lập môi trường. ${describeEnvSetting(environmentItems[0])}")
            }
        }
    }

    fun dispatchPhysicalGesture(gestureId: EnvironmentGestureId, onCanvas: Boolean) {
        if (gestureId == EnvironmentGestureId.TAP_2_3) {
            focusedGestureIdx = 0
            rebindingAction = null
            menuState = EnvironmentMenuState.GESTURE_GUIDE
            vibrate(35L, 160)
            roomFeedback { sfx.playMenuOpen() }
            speak("Bảng cử chỉ. ${describeGestureGuideItem(0)}")
            return
        }

        if (menuState != EnvironmentMenuState.ROOM) {
            when (gestureId) {
                EnvironmentGestureId.TAP_1_2 -> handleSingleFingerDoubleTap()
                EnvironmentGestureId.TAP_2_2 -> closeMenuToRoom()
                EnvironmentGestureId.SWIPE_DOWN_LEFT,
                EnvironmentGestureId.SWIPE_UP_LEFT,
                -> handleMenuGesture(EnvironmentGesture.EXIT_ENVIRONMENT)
                EnvironmentGestureId.SWIPE_RIGHT -> handleMenuGesture(EnvironmentGesture.MOVE_EAST)
                EnvironmentGestureId.SWIPE_LEFT -> handleMenuGesture(EnvironmentGesture.MOVE_WEST)
                EnvironmentGestureId.SWIPE_UP -> handleMenuGesture(EnvironmentGesture.MOVE_NORTH)
                EnvironmentGestureId.SWIPE_DOWN -> handleMenuGesture(EnvironmentGesture.MOVE_SOUTH)
                else -> Unit
            }
            return
        }

        val action = roomGestureMap.actionFor(gestureId)
        if (musicSession != null) {
            val routed = RoomMusicGesture.resolve(musicMode, gestureId, onCanvas, action)
            if (routed == RoomMusicGesture.SWITCH) {
                musicMode = musicMode.toggle()
                musicSession.mode = musicMode
                vibrate(30L, 150)
                speak(musicMode.title)
                return
            }
            if (routed == RoomMusicGesture.IGNORE) return
            val command = routed.command
            if (command != null) {
                sendRoomTransport(command)
                return
            }
        }
        if (action != null) executeRoomAction(action)
    }

    fun handleRawGestureId(
        raw: EnvironmentGestureId,
        onCanvas: Boolean,
        downMs: Long,
        upMs: Long,
        canDispatch: () -> Boolean,
    ) {
        if (!canDispatch()) {
            resetPendingTaps()
            return
        }
        val tapFingers = when (raw) {
            EnvironmentGestureId.TAP_1_1 -> 1
            EnvironmentGestureId.TAP_2_1 -> 2
            EnvironmentGestureId.TAP_3_1 -> 3
            EnvironmentGestureId.TAP_4_1 -> 4
            else -> 0
        }
        if (tapFingers > 0) {
            val effectiveOnCanvas = if (tapFingers == 1 && menuState == EnvironmentMenuState.ROOM) true else onCanvas
            if (canJoinRoomTapSeries(tapFingers, effectiveOnCanvas, downMs, pendingTapFingers, pendingTapOnCanvas, lastTapTimeMs)) {
                pendingTapCount += 1
            } else {
                pendingTapFingers = tapFingers
                pendingTapCount = 1
                pendingTapOnCanvas = effectiveOnCanvas
            }
            lastTapTimeMs = upMs
            pendingTapJob?.cancel()

            val needWaitForTriple = tapFingers >= 2 ||
                musicSession != null ||
                roomGestureMap.actionFor(EnvironmentGestureId.TAP_1_3) != null
            val immediate = pendingTapCount >= 3 ||
                (pendingTapCount == 2 && tapFingers == 1 && (menuState != EnvironmentMenuState.ROOM || !needWaitForTriple))
            val resolved = EnvironmentGestureId.tapFor(tapFingers, pendingTapCount)
            if (immediate) {
                resetPendingTaps()
                if (resolved != null) dispatchPhysicalGesture(resolved, onCanvas)
                return
            }

            pendingTapJob = scope.launch {
                delay(ROOM_MULTI_TAP_WINDOW_MS)
                pendingTapJob = null
                resetPendingTaps()
                if (resolved != null && canDispatch()) dispatchPhysicalGesture(resolved, onCanvas)
            }
            return
        }

        resetPendingTaps()
        dispatchPhysicalGesture(raw, onCanvas)
    }

    val minFirstLegPx = with(density) { 48.dp.toPx() }
    val minSecondLegPx = with(density) { 44.dp.toPx() }
    val minTwoFingerSwipePx = with(density) { 56.dp.toPx() }
    val maxTapMovePx = with(density) { 24.dp.toPx() }

    Dialog(
        onDismissRequest = { if (!isSwitchingQuality) onExit() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val dialogView = LocalView.current
        val canDispatch = {
            dialogView.hasWindowFocus() && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                !isSwitchingQuality && !showSaveDialog && !showStoragePermissionDialog && !isExporting &&
                (!systemExploration || roomGestures)
        }
        val currentCanDispatch by rememberUpdatedState(canDispatch)
        val currentGestureHandler by rememberUpdatedState(::handleRawGestureId)
        BindRoomGestures(
            enabled = systemExploration && !showSaveDialog && !showStoragePermissionDialog &&
                !isExporting && !isSwitchingQuality,
        ) { active ->
            if (roomGestures && !active) {
                resetPendingTaps()
                tts.stop()
            }
            roomGestures = active
        }
        BackHandler {
            resetPendingTaps()
            if (isSwitchingQuality) return@BackHandler
            if (touchExplorationEnabled && !showSaveDialog && !showStoragePermissionDialog && !isExporting) {
                onExit()
            } else if (menuState != EnvironmentMenuState.ROOM) {
                closeMenuToRoom()
            } else {
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs <= 2000L) {
                    onExit()
                } else {
                    lastBackPressMs = now
                    speak("Nhấn lại để thoát.")
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0D1117),
            contentColor = Color(0xFFF0F6FC),
        ) {
            if (touchExplorationEnabled) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = safePreset.name,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "Tạm tắt TalkBack để điều khiển bằng cử chỉ và giọng đọc riêng.",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    OutlinedButton(
                        onClick = onExit,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Thoát môi trường")
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (listeningOnly) Modifier else Modifier.clearAndSetSemantics {
                            contentDescription = safePreset.name
                            onClick(label = "Thoát môi trường") {
                                onExit()
                                true
                            }
                        })
                        .onGloballyPositioned { roomLayout = it }
                        .pointerInput(listeningOnly) {
                            awaitEachGesture {
                                val firstDown = awaitFirstDown(requireUnconsumed = false)
                                if (firstDown.isConsumed) {
                                    resetPendingTaps()
                                    return@awaitEachGesture
                                }
                                val downChanges = currentEvent.changes.filter { it.pressed && !it.isConsumed }
                                val onCanvas = listeningOnly && menuState == EnvironmentMenuState.ROOM &&
                                    isOnRoomCanvas(roomLayout, canvasLayout, firstDown.position)
                                if (!currentCanDispatch() || downChanges.isEmpty()) return@awaitEachGesture
                                val startTimeMs = firstDown.uptimeMillis
                                if (onCanvas && pendingTapCount in 1..2 && pendingTapFingers in 2..3 &&
                                    pendingTapOnCanvas && startTimeMs - lastTapTimeMs in 0L..ROOM_MULTI_TAP_WINDOW_MS
                                ) {
                                    pendingTapJob?.cancel()
                                    pendingTapJob = null
                                }
                                var peakConcurrentFingers = downChanges.size
                                var lastPointerDownTimeMs = startTimeMs
                                var allStartedOnCanvas = onCanvas && downChanges.all {
                                    isOnRoomCanvas(roomLayout, canvasLayout, it.position)
                                }
                                var maximumTravelSquared = 0f
                                val pointerStarts = LinkedHashMap<PointerId, Offset>()
                                val pointerLasts = LinkedHashMap<PointerId, Offset>()
                                val singlePath = ArrayList<GesturePoint>(64)

                                for (c in downChanges) {
                                    pointerStarts[c.id] = c.position
                                    pointerLasts[c.id] = c.position
                                    c.consume()
                                }
                                if (pointerStarts.size == 1) {
                                    val p = downChanges.first().position
                                    singlePath.add(GesturePoint(p.x, p.y))
                                }

                                var maxPointers = pointerStarts.size
                                var endTimeMs: Long

                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (event.changes.any { it.isConsumed } || !currentCanDispatch()) {
                                        resetPendingTaps()
                                        return@awaitEachGesture
                                    }
                                    val active = event.changes.filter { it.pressed }
                                    peakConcurrentFingers = maxOf(peakConcurrentFingers, active.size)
                                    for (c in event.changes) {
                                        if (c.pressed && !pointerStarts.containsKey(c.id)) {
                                            pointerStarts[c.id] = c.position
                                            lastPointerDownTimeMs = maxOf(lastPointerDownTimeMs, c.uptimeMillis)
                                            if (allStartedOnCanvas && !isOnRoomCanvas(roomLayout, canvasLayout, c.position)) {
                                                allStartedOnCanvas = false
                                            }
                                        }
                                        if (onCanvas) {
                                            pointerStarts[c.id]?.let { start ->
                                                val dx = c.position.x - start.x
                                                val dy = c.position.y - start.y
                                                maximumTravelSquared = maxOf(maximumTravelSquared, dx * dx + dy * dy)
                                            }
                                        }
                                        pointerLasts[c.id] = c.position
                                        c.consume()
                                    }
                                    if (pointerStarts.size > maxPointers) {
                                        maxPointers = pointerStarts.size
                                    }
                                    if (maxPointers == 1) {
                                        val p = pointerLasts[firstDown.id] ?: firstDown.position
                                        singlePath.add(GesturePoint(p.x, p.y))
                                    }
                                    if (active.isEmpty()) {
                                        endTimeMs = event.changes.maxOf { it.uptimeMillis }
                                        break
                                    }
                                }

                                val durationMs = (endTimeMs - startTimeMs).coerceAtLeast(0L)
                                val recognized = if (maxPointers >= 2) {
                                    var sumDx = 0f
                                    var sumDy = 0f
                                    var count = 0
                                    for ((id, startPos) in pointerStarts) {
                                        val endPos = pointerLasts[id] ?: continue
                                        sumDx += (endPos.x - startPos.x)
                                        sumDy += (endPos.y - startPos.y)
                                        count++
                                    }
                                    if (count > 0) {
                                        EnvironmentGestureClassifier.classifyMultiFingerId(
                                            fingerCount = maxPointers.coerceIn(2, 4),
                                            dxAvg = sumDx / count,
                                            dyAvg = sumDy / count,
                                            durationMs = durationMs,
                                            minSwipePx = minTwoFingerSwipePx,
                                            maxTapMovePx = maxTapMovePx,
                                        )
                                    } else {
                                        null
                                    }
                                } else {
                                    EnvironmentGestureClassifier.classifySingleFingerId(
                                        points = singlePath,
                                        minFirstLegPx = minFirstLegPx,
                                        minSecondLegPx = minSecondLegPx,
                                        durationMs = durationMs,
                                        maxTapMovePx = maxTapMovePx,
                                    )
                                }

                                val invalidRoomTap = onCanvas && recognized != null && isRoomMusicTap(recognized) &&
                                    !isRoomMusicTapChord(
                                        maxPointers,
                                        peakConcurrentFingers,
                                        allStartedOnCanvas,
                                        lastPointerDownTimeMs - startTimeMs,
                                        durationMs,
                                        maximumTravelSquared,
                                        maxTapMovePx,
                                    )
                                if (recognized != null && !invalidRoomTap) {
                                    currentGestureHandler(recognized, onCanvas, startTimeMs, endTimeMs, currentCanDispatch)
                                } else {
                                    resetPendingTaps()
                                }
                            }
                        },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val modeTag = when (menuState) {
                                EnvironmentMenuState.ROOM -> safePreset.name
                                EnvironmentMenuState.SPEAKER_LIST -> "Menu loa (${placedDevices.size}/${EnvironmentAudioPlayer.MAX_DEVICES})"
                                EnvironmentMenuState.SPEAKER_DETAIL -> {
                                    val dev = placedDevices.firstOrNull { it.id == selectedSpeakerId }
                                    if (dev != null) "Loa ${dev.slotIndex + 1} · ${dev.displayName}" else "Điều khiển loa"
                                }
                                EnvironmentMenuState.ENVIRONMENT_SETTINGS -> "Thiết lập môi trường"
                                EnvironmentMenuState.FILE_BROWSER -> "Chọn tệp · $browserTitle"
                                EnvironmentMenuState.ADD_MODE_MENU -> "Chọn kiểu đặt loa"
                                EnvironmentMenuState.SAVE_MENU -> "Lưu âm thanh 3D"
                                EnvironmentMenuState.GESTURE_GUIDE -> "Bảng cử chỉ"
                                EnvironmentMenuState.GESTURE_REBIND -> rebindingAction?.labelVi ?: "Đổi cử chỉ"
                                EnvironmentMenuState.OPTION_GUIDE -> "Hướng dẫn"
                                EnvironmentMenuState.ROOM_EDITOR -> "Chỉnh phòng & vật liệu"
                                EnvironmentMenuState.ENVIRONMENT_ADVANCED -> "Cài đặt nâng cao · Môi trường"
                                EnvironmentMenuState.ROOM_MATERIAL_ADVANCED -> "Cài đặt nâng cao · Vật liệu"
                                EnvironmentMenuState.SPEAKER_ADVANCED -> "Cài đặt nâng cao · Loa"
                            }
                            Text(
                                text = modeTag,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            if (listeningOnly && menuState == EnvironmentMenuState.ROOM) {
                                Text(musicMode.title, style = MaterialTheme.typography.titleSmall)
                            }
                            Text(
                                text = "X: ${formatCoord(listenerPose.x)}m · Y: ${formatCoord(listenerPose.y)}m · Z: ${formatCoord(listenerPose.z)}m · Trước mặt: ${formatFacingVi(effectiveListenerPose(hYaw = if (headTrackingEnabled) uiHeadYawDeg else 0f).yawDeg)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF8B949E),
                            )
                            Text(
                                text = "Loa: ${placedDevices.size}/${EnvironmentAudioPlayer.MAX_DEVICES} · ${if (isPlaying) "Đang phát" else "Tạm dừng"} · Bước ${formatCoord(stepMeters)}m",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF58A6FF),
                            )
                            Text("HRTF: $activeHrtfLabel", style = MaterialTheme.typography.bodySmall, color = Color(0xFF8B949E))
                        }

                        if (menuState == EnvironmentMenuState.ROOM) {
                            Canvas(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(vertical = 20.dp)
                                    .onGloballyPositioned { canvasLayout = it },
                            ) {
                                val pad = 32f
                                val availW = (size.width - pad * 2f).coerceAtLeast(10f)
                                val availH = (size.height - pad * 2f).coerceAtLeast(10f)
                                val scale = minOf(availW / roomDims.widthX, availH / roomDims.lengthY)
                                val rectW = roomDims.widthX * scale
                                val rectH = roomDims.lengthY * scale
                                val left = (size.width - rectW) / 2f
                                val top = (size.height - rectH) / 2f
                                val right = left + rectW
                                val bottom = top + rectH

                                val solidColor = Color(0xFF58A6FF)
                                val openColor = Color(0xFF30363D)
                                val dash = PathEffect.dashPathEffect(floatArrayOf(14f, 12f), 0f)

                                drawLine(if (safePreset.hasNorthWall) solidColor else openColor, Offset(left, top), Offset(right, top), strokeWidth = 6f, pathEffect = if (safePreset.hasNorthWall) null else dash)
                                drawLine(if (safePreset.hasSouthWall) solidColor else openColor, Offset(left, bottom), Offset(right, bottom), strokeWidth = 6f, pathEffect = if (safePreset.hasSouthWall) null else dash)
                                drawLine(if (safePreset.hasWestWall) solidColor else openColor, Offset(left, top), Offset(left, bottom), strokeWidth = 6f, pathEffect = if (safePreset.hasWestWall) null else dash)
                                drawLine(if (safePreset.hasEastWall) solidColor else openColor, Offset(right, top), Offset(right, bottom), strokeWidth = 6f, pathEffect = if (safePreset.hasEastWall) null else dash)

                                fun toCanvas(ax: Float, ay: Float): Offset {
                                    val cx = left + (ax + roomDims.widthX * 0.5f) * scale
                                    val cy = bottom - (ay + roomDims.lengthY * 0.5f) * scale
                                    return Offset(cx, cy)
                                }

                                safePreset.walls.forEach { wall ->
                                    val rad = Math.toRadians(wall.yawDeg.toDouble())
                                    val halfW = wall.width * 0.5f
                                    val dxW = (cos(rad) * halfW).toFloat()
                                    val dyW = (sin(rad) * halfW).toFloat()
                                    val p1 = toCanvas(wall.centerX - dxW, wall.centerY - dyW)
                                    val p2 = toCanvas(wall.centerX + dxW, wall.centerY + dyW)
                                    drawLine(
                                        color = Color(0xFFD29922),
                                        start = p1,
                                        end = p2,
                                        strokeWidth = (wall.thickness * scale).coerceIn(5f, 16f),
                                    )
                                }

                                placedDevices.forEach { dev ->
                                    val pt = toCanvas(dev.x, dev.y)
                                    val isHeld = dev.id == heldDeviceId
                                    val color = when {
                                        isHeld -> Color(0xFFF0883E)
                                        dev.muted || !dev.isPlaying -> Color(0xFF6E7681)
                                        else -> Color(0xFF3FB950)
                                    }
                                    drawCircle(
                                        color = color,
                                        radius = if (isHeld) 16f else 12f,
                                        center = pt,
                                    )
                                }

                                val lp = toCanvas(listenerPose.x, listenerPose.y)
                                val displayYawDeg = listenerPose.yawDeg + if (headTrackingEnabled) uiHeadYawDeg else 0f
                                val yawRad = Math.toRadians(displayYawDeg.toDouble())
                                val arrowEnd = Offset(
                                    lp.x + (sin(yawRad) * 28.0).toFloat(),
                                    lp.y - (cos(yawRad) * 28.0).toFloat(),
                                )
                                drawCircle(color = Color(0xFFFFFFFF), radius = 13f, center = lp)
                                drawCircle(color = Color(0xFF58A6FF), radius = 22f, center = lp, style = Stroke(width = 3f))
                                drawLine(color = Color(0xFFFFFFFF), start = lp, end = arrowEnd, strokeWidth = 5f)
                            }
                        } else {
                            // Visual readout of current eyes-free menu focus
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(vertical = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                            ) {
                                if (menuState == EnvironmentMenuState.FILE_BROWSER) {
                                    val startIdx = (focusedBrowserIdx - 3).coerceAtLeast(0)
                                    val endIdx = (startIdx + 7).coerceAtMost(browserEntries.size)
                                    for (i in startIdx until endIdx) {
                                        val entry = browserEntries[i]
                                        val focused = i == focusedBrowserIdx
                                        val prefix = if (entry.isFolder) "📁 " else "🎵 "
                                        Text(
                                            text = "${if (focused) "▶ " else "   "}$prefix${entry.displayName}",
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal,
                                            color = if (focused) Color(0xFF58A6FF) else Color(0xFF8B949E),
                                        )
                                    }
                                } else if (menuState == EnvironmentMenuState.ADD_MODE_MENU) {
                                    AddSpeakerModeOption.entries.forEachIndexed { idx, opt ->
                                        val focused = idx == focusedAddModeIdx
                                        Text(
                                            text = "${if (focused) "▶ " else "   "}${opt.labelVi}",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal,
                                            color = if (focused) Color(0xFF58A6FF) else Color(0xFF8B949E),
                                        )
                                    }
                                } else if (menuState == EnvironmentMenuState.SAVE_MENU) {
                                    SaveMenuOption.entries.forEachIndexed { idx, opt ->
                                        val focused = idx == focusedSaveOptionIdx
                                        Text(
                                            text = "${if (focused) "▶ " else "   "}${opt.labelVi}",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal,
                                            color = if (focused) Color(0xFF58A6FF) else Color(0xFF8B949E),
                                        )
                                    }
                                } else if (menuState == EnvironmentMenuState.SPEAKER_LIST) {
                                    placedDevices.forEachIndexed { idx, dev ->
                                        val focused = idx == focusedSpeakerListIdx
                                        Text(
                                            text = "${if (focused) "▶ " else "   "}Loa ${dev.slotIndex + 1}: ${dev.displayName} (${(dev.gain * 100f).roundToInt()}%)",
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal,
                                            color = if (focused) Color(0xFF58A6FF) else Color(0xFF8B949E),
                                        )
                                    }
                                    val envFocused = focusedSpeakerListIdx == placedDevices.size
                                    Text(
                                        text = "${if (envFocused) "▶ " else "   "}Thiết lập môi trường",
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (envFocused) FontWeight.Bold else FontWeight.Normal,
                                        color = if (envFocused) Color(0xFF58A6FF) else Color(0xFF8B949E),
                                    )
                                    val guideFocused = focusedSpeakerListIdx == placedDevices.size + 1
                                    Text(
                                        text = "${if (guideFocused) "▶ " else "   "}Hướng dẫn",
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (guideFocused) FontWeight.Bold else FontWeight.Normal,
                                        color = if (guideFocused) Color(0xFF58A6FF) else Color(0xFF8B949E),
                                    )
                                } else if (menuState == EnvironmentMenuState.ENVIRONMENT_SETTINGS) {
                                    val items = environmentItems
                                    val focusedItem = items[focusedEnvSettingIdx.coerceIn(0, items.lastIndex)]
                                    Text(
                                        text = "Mục ${focusedEnvSettingIdx + 1}/${items.size}: ${focusedItem.titleVi}",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF58A6FF),
                                    )
                                    Text(
                                        text = describeEnvSetting(focusedItem),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color(0xFFC9D1D9),
                                    )
                                } else if (menuState == EnvironmentMenuState.ENVIRONMENT_ADVANCED) {
                                    val items = environmentAdvancedItems
                                    val safeIdx = focusedEnvAdvancedIdx.coerceIn(0, items.lastIndex)
                                    val focusedItem = items[safeIdx]
                                    Text(
                                        text = "Mục ${safeIdx + 1}/${items.size}: ${focusedItem.titleVi}",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF58A6FF),
                                    )
                                    Text(
                                        text = describeEnvSetting(focusedItem),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color(0xFFC9D1D9),
                                    )
                                } else if (menuState == EnvironmentMenuState.ROOM_EDITOR) {
                                    val items = roomEditorItems
                                    val safeIdx = focusedRoomEditorIdx.coerceIn(0, items.lastIndex)
                                    val focusedItem = items[safeIdx]
                                    Text(
                                        text = "Mục ${safeIdx + 1}/${items.size}: ${focusedItem.titleVi}",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF58A6FF),
                                    )
                                    Text(
                                        text = describeRoomEditorItem(focusedItem),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color(0xFFC9D1D9),
                                    )
                                } else if (menuState == EnvironmentMenuState.ROOM_MATERIAL_ADVANCED) {
                                    val items = roomMaterialAdvancedItems
                                    val safeIdx = focusedRoomMatAdvancedIdx.coerceIn(0, items.lastIndex)
                                    val focusedItem = items[safeIdx]
                                    Text(
                                        text = "Mục ${safeIdx + 1}/${items.size}: ${focusedItem.titleVi}",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF58A6FF),
                                    )
                                    Text(
                                        text = describeRoomEditorItem(focusedItem),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color(0xFFC9D1D9),
                                    )
                                } else if (menuState == EnvironmentMenuState.SPEAKER_ADVANCED) {
                                    val dev = placedDevices.firstOrNull { it.id == selectedSpeakerId }
                                    val items = speakerAdvancedItems
                                    val safeIdx = focusedSpeakerAdvancedIdx.coerceIn(0, items.lastIndex)
                                    val focusedItem = items[safeIdx]
                                    Text(
                                        text = "Mục ${safeIdx + 1}/${items.size}: ${focusedItem.titleVi}",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF58A6FF),
                                    )
                                    if (dev != null) {
                                        Text(
                                            text = describeSpeakerControl(dev, focusedItem),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Color(0xFFC9D1D9),
                                        )
                                    }
                                } else if (menuState == EnvironmentMenuState.OPTION_GUIDE) {
                                    val safeIdx = focusedOptionGuideIdx.coerceIn(0, optionGuideItems.lastIndex)
                                    Text(
                                        text = "Mục ${safeIdx + 1}/${optionGuideItems.size}",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF58A6FF),
                                    )
                                    Text(
                                        text = optionGuideItems[safeIdx],
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color(0xFFC9D1D9),
                                    )
                                } else if (menuState == EnvironmentMenuState.GESTURE_GUIDE) {
                                    val total = gestureGuideTotalCount()
                                    val safeIdx = focusedGestureIdx.coerceIn(0, (total - 1).coerceAtLeast(0))
                                    Text(
                                        text = "Mục ${safeIdx + 1}/$total",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF58A6FF),
                                    )
                                    Text(
                                        text = describeGestureGuideItem(safeIdx),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color(0xFFC9D1D9),
                                    )
                                } else if (menuState == EnvironmentMenuState.GESTURE_REBIND) {
                                    val targetAction = rebindingAction
                                    val candidates = rebindChoices
                                    val safeIdx = focusedRebindIdx.coerceIn(0, candidates.lastIndex)
                                    if (targetAction != null) {
                                        Text(
                                            text = "Cử chỉ ${safeIdx + 1}/${candidates.size}",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFF58A6FF),
                                        )
                                        Text(
                                            text = describeRebindCandidate(targetAction, candidates[safeIdx]),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Color(0xFFC9D1D9),
                                        )
                                    }
                                } else {
                                    val dev = placedDevices.firstOrNull { it.id == selectedSpeakerId }
                                    val items = speakerItems
                                    val focusedItem = items[focusedControlIdx.coerceIn(0, items.lastIndex)]
                                    Text(
                                        text = "Mục ${focusedControlIdx + 1}/${items.size}: ${focusedItem.titleVi}",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF58A6FF),
                                    )
                                    if (dev != null) {
                                        Text(
                                            text = describeSpeakerControl(dev, focusedItem),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Color(0xFFC9D1D9),
                                        )
                                    }
                                }
                            }
                        }

                        if (listeningOnly) {
                            if (menuState == EnvironmentMenuState.ROOM) {
                                TextButton(onClick = {
                                    resetPendingTaps()
                                    sendRoomTransport("toggle_play_pause")
                                }) { Text(if (roomPlaybackEnabled && playbackRequested) "Tạm dừng" else "Phát") }
                            }
                            TextButton(onClick = {
                                resetPendingTaps()
                                onExit()
                            }) { Text("Đóng phòng") }
                        }

                        if (lastSpokenText.isNotBlank() && (!listeningOnly || lastSpokenText != musicMode.title)) {
                            Text(
                                text = lastSpokenText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFFD2A8FF),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF161B22), MaterialTheme.shapes.medium)
                                    .padding(12.dp),
                            )
                        }
                    }
                }
            }

            if (showSaveDialog) {
                val ext = remember { SettingsManager.getAudioFormatExt(context) }
                val defaultStem = remember(safePreset.name) {
                    FileExportManager.buildSaveFileName(safePreset.name, ext).substringBeforeLast('.')
                }
                AlertDialog(
                    onDismissRequest = { showSaveDialog = false },
                    title = { Text("Lưu âm thanh 3D") },
                    text = {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .swipeDownLeftToExit(minFirstLegPx, minSecondLegPx) {
                                    showSaveDialog = false
                                    roomFeedback { sfx.playMenuClose() }
                                    speak("Về phòng.")
                                },
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = saveFileNameInput,
                                onValueChange = { saveFileNameInput = it },
                                label = { Text("Tên tệp (.$ext)") },
                                placeholder = { Text(defaultStem) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { contentDescription = "Tên tệp lưu, để trống sẽ tự dùng tên mặc định" },
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { startExportWithName(saveFileNameInput) }) { Text("Lưu") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showSaveDialog = false }) { Text("Hủy") }
                    },
                )
            }

            if (showStoragePermissionDialog) {
                AlertDialog(
                    onDismissRequest = { showStoragePermissionDialog = false },
                    title = { Text("Cần quyền truy cập tệp") },
                    text = {
                        Text(
                            "Cấp quyền truy cập tệp một lần để duyệt thư mục và chọn nhạc trực tiếp trong môi trường 3D mà không cần bật tắt TalkBack.",
                            modifier = Modifier.swipeDownLeftToExit(minFirstLegPx, minSecondLegPx) {
                                showStoragePermissionDialog = false
                                roomFeedback { sfx.playMenuClose() }
                                speak("Về phòng.")
                            },
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showStoragePermissionDialog = false
                                audioPermissionLauncher.launch(EnvironmentFileBrowser.requiredAudioPermission())
                            },
                        ) { Text("Cấp quyền") }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                showStoragePermissionDialog = false
                                audioPickerLauncher.launch(arrayOf("audio/*", "video/*"))
                            },
                        ) { Text("Bộ chọn hệ thống") }
                    },
                )
            }

            if (isSwitchingQuality) {
                AlertDialog(
                    onDismissRequest = {},
                    properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                    title = { Text("Đang chuẩn bị chất lượng âm thanh") },
                    text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
                    confirmButton = {},
                )
            }

            if (isExporting) {
                AlertDialog(
                    onDismissRequest = { cancelExport() },
                    title = { Text(if (exportStopping) "Đang dừng lưu" else "Đang lưu âm thanh 3D") },
                    text = {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Tiến độ: ${(exportProgress * 100f).roundToInt()}%")
                            LinearProgressIndicator(
                                progress = { exportProgress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    },
                    confirmButton = {},
                    dismissButton = {
                        TextButton(onClick = { cancelExport() }, enabled = !exportStopping) { Text("Hủy") }
                    },
                )
            }

        }
    }
}

private fun isOnRoomCanvas(room: LayoutCoordinates?, canvas: LayoutCoordinates?, point: Offset): Boolean {
    if (room?.isAttached != true || canvas?.isAttached != true) return false
    val local = canvas.localPositionOf(room, point)
    return local.x >= 0 && local.y >= 0 && local.x < canvas.size.width && local.y < canvas.size.height
}

private fun formatCoord(value: Float): String {
    val r = round(value * 10f) / 10f
    return if (r == r.toInt().toFloat()) r.toInt().toString() else r.toString().replace('.', ',')
}

private fun formatTimeVi(seconds: Float): String {
    val total = seconds.roundToInt().coerceAtLeast(0)
    val mins = total / 60
    val secs = total % 60
    return if (mins > 0) "$mins phút $secs giây" else "$secs giây"
}

/**
 * Universal sub-screen exit gesture: single-finger swipe Down then Left (↓←) exits back out.
 */
private fun Modifier.swipeDownLeftToExit(
    minFirstLegPx: Float,
    minSecondLegPx: Float,
    onExit: () -> Unit,
): Modifier = pointerInput(minFirstLegPx, minSecondLegPx) {
    awaitPointerEventScope {
        while (true) {
            var event = awaitPointerEvent()
            val down = event.changes.filter { it.pressed }
            if (down.size != 1) continue
            val path = ArrayList<GesturePoint>(48)
            path.add(GesturePoint(down.first().position.x, down.first().position.y))
            var multiTouch = false
            while (true) {
                event = awaitPointerEvent()
                val active = event.changes.filter { it.pressed }
                if (active.size > 1) multiTouch = true
                if (!multiTouch && active.size == 1) {
                    path.add(GesturePoint(active.first().position.x, active.first().position.y))
                }
                if (active.isEmpty()) break
            }
            if (!multiTouch) {
                val g = EnvironmentGestureClassifier.classifySingleFinger(
                    points = path,
                    minFirstLegPx = minFirstLegPx,
                    minSecondLegPx = minSecondLegPx,
                )
                if (g == EnvironmentGesture.READ_COORDINATES) {
                    onExit()
                }
            }
        }
    }
}

