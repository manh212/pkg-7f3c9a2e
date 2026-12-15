package com.aistudio.mediatool.ui.screens

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aistudio.mediatool.core.ml.DownloadState
import com.aistudio.mediatool.core.ml.SeparationState
import com.aistudio.mediatool.core.ml.StemModelRegistry
import com.aistudio.mediatool.core.ml.StemService
import com.aistudio.mediatool.core.spatial.AcousticRoomPreset
import com.aistudio.mediatool.core.spatial.BrirRoomStore
import com.aistudio.mediatool.core.spatial.BundledBrirPreset
import com.aistudio.mediatool.core.spatial.LayerSpatialPose
import com.aistudio.mediatool.core.spatial.SavedBrirRoom
import com.aistudio.mediatool.core.spatial.SoundstageConfig
import com.aistudio.mediatool.core.spatial.SoundstageLayer
import com.aistudio.mediatool.core.spatial.SoundstageMode
import com.aistudio.mediatool.core.spatial.SoundstageMotionMode
import com.aistudio.mediatool.core.spatial.SoundstagePreferences
import com.aistudio.mediatool.core.spatial.SpeakerPositionPreset
import com.aistudio.mediatool.core.spatial.resolveHeadphoneEq
import com.aistudio.mediatool.core.spatial.environment.SavedEnvironmentPreset
import com.aistudio.mediatool.ui.components.AccessibleSwitchRow
import com.aistudio.mediatool.ui.components.AccessibleValueSlider
import com.aistudio.mediatool.ui.components.ToolScaffold
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private typealias UpdateMusicConfig = ((SoundstageConfig) -> SoundstageConfig) -> Unit

internal data class MusicQueueSnapshot(
    val source: String?,
    val title: String?,
    val state: String,
    val effect: String,
    val note: String?,
    val layers: List<SoundstageLayer>,
) {
    companion object {
        fun from(prefs: SharedPreferences) = MusicQueueSnapshot(
            source = prefs.getString("source", null)
                ?.takeIf { it.startsWith("/") || it.startsWith("file://") || it.startsWith("content://") },
            title = prefs.getString("label", null),
            state = prefs.getString("state", "idle").orEmpty(),
            effect = prefs.getString("effect_state", "off").orEmpty(),
            note = prefs.getString("effect_note", null)?.takeIf(String::isNotBlank),
            layers = prefs.getString("effect_layers", null).orEmpty().split(",")
                .mapNotNull { name -> SoundstageLayer.entries.firstOrNull { it.name == name } }
                .filterNot { it == SoundstageLayer.FULL_MIX }.distinct(),
        )
    }
}

/** Settings only: this screen never owns, seeks, replaces or stops the Music queue. */
@Composable
internal fun MusicListeningSettingsScreen(audioSettings: Boolean, onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    val transport = remember(context) { context.getSharedPreferences("spatial_music_transport", Context.MODE_PRIVATE) }
    var queue by remember(transport) { mutableStateOf(MusicQueueSnapshot.from(transport)) }
    var config by remember(context) { mutableStateOf(SoundstagePreferences.load(context)) }
    var activeRoom by remember { mutableStateOf<SavedEnvironmentPreset?>(null) }
    val scroll = rememberScrollState()
    val update: UpdateMusicConfig = { transform ->
        val current = SoundstagePreferences.load(context)
        val next = transform(current).normalized()
        if (current != next) SoundstagePreferences.save(context, next)
        config = next
    }
    DisposableEffect(transport) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key == null || key in setOf("source", "label", "state", "effect_state", "effect_note", "effect_layers")) {
                queue = MusicQueueSnapshot.from(p)
            }
        }
        transport.registerOnSharedPreferenceChangeListener(listener)
        queue = MusicQueueSnapshot.from(transport)
        transport.edit().putBoolean("watching", true).apply()
        onDispose {
            transport.unregisterOnSharedPreferenceChangeListener(listener)
            transport.edit().putBoolean("watching", false).apply()
        }
    }
    if (activeRoom != null) {
        MusicQueueRoom(checkNotNull(activeRoom), config, update) { activeRoom = null }
        return
    }

    ToolScaffold(title = if (audioSettings) "Bộ chỉnh âm" else "Không gian 3D", onNavigateBack = onNavigateBack) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (audioSettings) {
                MusicToneSettings(config, update)
            } else {
                QueueChoice("Chế độ", SoundstageMode.entries.map { it.label }, config.mode.ordinal) { index ->
                    update { current ->
                        current.copy(mode = SoundstageMode.entries[index])
                    }
                }
                AccessibleSwitchRow(label = "Bật hiệu ứng 3D", checked = config.enabled, onCheckedChange = { on -> update { it.copy(enabled = on) } })
                if (config.enabled) {
                    val status = when {
                        queue.state == "idle" && queue.source == null && queue.title == null -> "Chưa có bài đang phát."
                        queue.effect == "waiting_stems" -> "Bài hiện tại chưa có lớp nhạc."
                        queue.state == "preparing" || queue.effect == "buffering" || queue.effect == "buffering_room" -> "Đang nạp âm thanh."
                        queue.effect == "fallback" -> queue.note ?: "Hiệu ứng chưa dùng được với bài này. Đang giữ âm thanh gốc."
                        queue.effect == "active" -> null
                        queue.source == null && queue.title != null -> "Hiệu ứng này cần bài có sẵn trên máy."
                        else -> null
                    }
                    if (status != null) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                when (config.mode) {
                    SoundstageMode.FULL_MIX -> QueueMixSettings(config, update)
                    SoundstageMode.BRIR_ROOM -> QueueBrirSettings(config, update)
                    SoundstageMode.MULTI_LAYER -> QueueLayerSettings(config, queue, update)
                    SoundstageMode.MULTI_SPEAKER -> QueueSpeakerSettings(config, update)
                    SoundstageMode.ENVIRONMENT_3D -> EnvironmentModeSection(
                        selectedPresetId = config.selectedEnvironmentPresetId,
                        onSelectedPresetIdChange = { id -> update { it.copy(selectedEnvironmentPresetId = id) } },
                        onEnterEnvironment = { room ->
                            update { it.copy(selectedEnvironmentPresetId = room.id) }
                            activeRoom = room
                        },
                        listeningLayout = true,
                        allowEnter = config.enabled,
                    )
                }
            }
        }
    }
}

@Composable
private fun MusicQueueRoom(
    preset: SavedEnvironmentPreset,
    config: SoundstageConfig,
    update: UpdateMusicConfig,
    onClose: () -> Unit,
) {
    // The queue renderer remains the single audio authority. Neither leaving
    // nor opening this editor changes the selected media or its play state.
    BackHandler(onBack = onClose)
    InteractiveEnvironmentOverlay(
        preset = preset,
        song = null,
        onSongChosen = { _, _ -> },
        onSongPosition = { _, _, _ -> },
        eqForPreset = { name -> config.copy(headphoneEqPreset = name, graphicEqEnabled = false).resolveHeadphoneEq() },
        sofaHrtfPath = config.customSofaPath,
        headphoneEq = config.resolveHeadphoneEq(),
        headphoneEqPreset = config.headphoneEqPreset,
        customEqPath = config.customEqPath,
        onSofaHrtfChanged = { path -> update { it.copy(customSofaPath = path) } },
        preferQueue = true,
        listeningOnly = true,
        onClose = onClose,
    )
}

@Composable
private fun QueueMixSettings(config: SoundstageConfig, update: UpdateMusicConfig) {
    val rooms = AcousticRoomPreset.entries
    val motion = SoundstageMotionMode.entries
    QueueChoice("Phòng nghe", rooms.map { it.label }, config.roomPreset.ordinal) { i ->
        update { it.copy(roomPreset = rooms[i]) }
    }
    val context = LocalContext.current
    val carriesHeadMotion = remember(context) {
        context.getSystemService(android.hardware.SensorManager::class.java)
            ?.getDefaultSensor(android.hardware.Sensor.TYPE_GAME_ROTATION_VECTOR) != null
    }
    val visibleMotion = motion.filter { it != SoundstageMotionMode.HEAD_TRACKING || carriesHeadMotion }
    QueueChoice("Chuyển động âm thanh", visibleMotion.map { it.label }, visibleMotion.indexOf(config.motionMode)) { i ->
        update { it.copy(motionMode = visibleMotion[i]) }
    }
    PoseSlider("Độ rộng", config.widthPercent, 0f..150f, "phần trăm") { v -> update { it.copy(widthPercent = v) } }
    PoseSlider("Góc ngang", config.azimuthDeg, -180f..180f, "độ") { v -> update { it.copy(azimuthDeg = v) } }
    PoseSlider("Chiều cao", config.elevationDeg, -60f..90f, "độ") { v -> update { it.copy(elevationDeg = v) } }
    PoseSlider("Khoảng cách", config.distanceM, 0.8f..5.0f, "mét") { v -> update { it.copy(distanceM = v) } }
    if (config.roomPreset != AcousticRoomPreset.OFF) {
        PoseSlider("Độ vang", config.roomWet * 100, 0f..100f, "phần trăm") { v -> update { it.copy(roomWet = v / 100f) } }
    }
}

@Composable
private fun QueueBrirSettings(config: SoundstageConfig, update: UpdateMusicConfig) {
    val context = LocalContext.current
    val rooms by produceState<List<SavedBrirRoom>?>(null, context) {
        value = withContext(Dispatchers.IO) { BrirRoomStore.loadAll(context) }
    }
    val options = rooms.orEmpty()
    LaunchedEffect(options, config.selectedBrirRoomId, config.brirPreset) {
        val first = options.firstOrNull() ?: return@LaunchedEffect
        if (config.selectedBrirRoomId == null && config.brirPreset == BundledBrirPreset.NONE) {
            update { current ->
                if (current.mode == SoundstageMode.BRIR_ROOM &&
                    current.selectedBrirRoomId == null && current.brirPreset == BundledBrirPreset.NONE
                ) current.copy(selectedBrirRoomId = first.id) else current
            }
        }
    }
    val activeId = config.selectedBrirRoomId ?: BrirRoomStore.defaultRooms()
        .firstOrNull { it.assetFileName == config.brirPreset.assetFileName }?.id
    if (options.isNotEmpty()) {
        QueueChoice("Phòng đo thật", options.map { it.name }, options.indexOfFirst { it.id == activeId },
            unset = if (config.customBrirPath != null) "Phòng tùy chỉnh đã lưu" else "Chọn phòng") { i ->
            update { it.copy(selectedBrirRoomId = options[i].id) }
        }
    }
    if (activeId != null || config.brirPreset != BundledBrirPreset.NONE) {
        AccessibleSwitchRow(
            label = "Giữ âm trầm gốc",
            checked = config.effectivePreserveBass(),
            onCheckedChange = { value -> update { it.copy(brirPreserveBass = value) } },
        )
        PoseSlider("Mức hiệu ứng phòng", config.brirWet * 100, 0f..100f, "phần trăm") { v ->
            update { it.copy(brirWet = v / 100f) }
        }
    }
}

@Composable
private fun QueueSpeakerSettings(config: SoundstageConfig, update: UpdateMusicConfig) {
    val poses = config.queueSpeakerPoses
    if (poses.isEmpty()) return
    var selected by rememberSaveable { mutableStateOf(0) }
    val index = selected.coerceIn(0, poses.lastIndex)
    fun edit(transform: (LayerSpatialPose) -> LayerSpatialPose) = update { current ->
        current.copy(queueSpeakerPoses = current.queueSpeakerPoses.mapIndexed { i, pose ->
            if (i == index) transform(pose) else pose
        })
    }
    QueueChoice("Loa đang chỉnh", poses.indices.map { "Loa " + (it + 1) }, index) { selected = it }
    val presets = SpeakerPositionPreset.entries
    QueueChoice("Vị trí loa nhanh", presets.map { it.label }, presets.indexOfFirst { p ->
        p.toPose(poses[index]) == poses[index]
    }, unset = "Tùy chỉnh") { i -> edit { presets[i].toPose(it) } }
    QueuePoseSettings(poses[index], ::edit)
    if (poses.size < 6) TextButton(onClick = {
        update { current ->
            val existing = current.queueSpeakerPoses
            if (existing.size >= 6) current else current.copy(
                queueSpeakerPoses = existing + SpeakerPositionPreset.defaultForIndex(existing.size).toPose(),
            )
        }
        selected = poses.size
    }) { Text("Thêm loa") }
    if (poses.size > 1) TextButton(onClick = {
        update { current ->
            if (current.queueSpeakerPoses.size <= 1) current
            else current.copy(queueSpeakerPoses = current.queueSpeakerPoses.filterIndexed { i, _ -> i != index })
        }
        selected = (index - 1).coerceAtLeast(0)
    }) { Text("Bỏ loa " + (index + 1)) }
}

@Composable
private fun QueueLayerSettings(config: SoundstageConfig, queue: MusicQueueSnapshot, update: UpdateMusicConfig) {
    if (queue.layers.isNotEmpty()) {
        var selectedName by rememberSaveable { mutableStateOf(SoundstageLayer.VOCALS.name) }
        val index = queue.layers.indexOfFirst { it.name == selectedName }.coerceAtLeast(0)
        val selected = queue.layers[index]
        QueueChoice("Lớp đang chỉnh", queue.layers.map { it.label }, index) { i -> selectedName = queue.layers[i].name }
        QueuePoseSettings(config.poseFor(selected)) { transform ->
            update { it.withLayerPose(selected, transform(it.poseFor(selected))) }
        }
    } else if (config.enabled && queue.source != null && queue.effect == "waiting_stems") {
        QueueLayerPreparation(queue.source, config.preferredStemModelId, update)
    }
}

@Composable
private fun QueuePoseSettings(pose: LayerSpatialPose, onEdit: ((LayerSpatialPose) -> LayerSpatialPose) -> Unit) {
    PoseSlider("Góc ngang", pose.azimuthDeg, -180f..180f, "độ") { v -> onEdit { it.copy(azimuthDeg = v) } }
    PoseSlider("Chiều cao", pose.elevationDeg, -60f..90f, "độ") { v -> onEdit { it.copy(elevationDeg = v) } }
    PoseSlider("Khoảng cách", pose.distanceM, 0.8f..5.0f, "mét") { v -> onEdit { it.copy(distanceM = v) } }
    PoseSlider("Độ rộng", pose.widthPercent, 0f..150f, "phần trăm") { v -> onEdit { it.copy(widthPercent = v) } }
    PoseSlider("Âm lượng", pose.gainDb, -12f..6f, "dB") { v -> onEdit { it.copy(gainDb = v) } }
    AccessibleSwitchRow(label = "Tắt tiếng", checked = pose.muted, onCheckedChange = { v -> onEdit { it.copy(muted = v) } })
    AccessibleSwitchRow(label = "Nghe riêng", checked = pose.solo, onCheckedChange = { v -> onEdit { it.copy(solo = v) } })
}

@Composable
private fun QueueLayerPreparation(source: String, preferredId: String?, update: UpdateMusicConfig) {
    val context = LocalContext.current
    val vm: StemViewModel = viewModel()
    val models = StemModelRegistry.all
    val selected by vm.selectedModel.collectAsStateWithLifecycle()
    val download by vm.downloadState.collectAsStateWithLifecycle()
    val working by StemService.isProcessing.collectAsStateWithLifecycle()
    val separation by StemService.separationState.collectAsStateWithLifecycle()
    val serviceError by StemService.errorMsg.collectAsStateWithLifecycle()
    var launchError by remember(source) { mutableStateOf(false) }
    var importId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedId = StemModelRegistry.find(preferredId)?.id ?: StemModelRegistry.scnetSmallFourStem.id
    val pickWeights = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && Build.VERSION.SDK_INT >= 26) vm.importOriginal(uri, importId)
        importId = null
    }
    LaunchedEffect(selectedId) { if (selected.id != selectedId) vm.selectModel(selectedId) }
    if (working) {
        val progress = (separation as? SeparationState.Progress)?.value?.coerceIn(0f, 1f) ?: 0f
        QueueProgress("Đang chuẩn bị lớp nhạc", progress)
        TextButton(onClick = {
            runCatching { context.startService(Intent(context, StemService::class.java).setAction(StemService.ACTION_STOP)) }
                .onFailure { launchError = true }
        }) { Text("Hủy chuẩn bị") }
    } else {
        QueueChoice("Mô hình lớp nhạc", models.map { it.displayName + " (" + it.mode.stemCount + " lớp)" },
            models.indexOfFirst { it.id == selectedId }) { index ->
            update { it.copy(preferredStemModelId = models[index].id) }
        }
        if (selected.id == selectedId) when (val state = download) {
            is DownloadState.Success -> OutlinedButton(onClick = {
                launchError = false
                val current = MusicQueueSnapshot.from(context.getSharedPreferences("spatial_music_transport", Context.MODE_PRIVATE))
                if (current.source == source) runCatching {
                    val intent = Intent(context, StemService::class.java).apply {
                        action = StemService.ACTION_START
                        putExtra(StemService.EXTRA_URI,
                            if (source.startsWith("/")) android.net.Uri.fromFile(File(source)).toString() else source,
                        )
                        putExtra(StemService.EXTRA_MODEL_FILE, state.file.absolutePath)
                        putExtra(StemService.EXTRA_MODEL_ID, selectedId)
                    }
                    ContextCompat.startForegroundService(context, intent)
                }.onFailure { launchError = true }
            }) { Text("Chuẩn bị lớp cho bài hiện tại") }
            is DownloadState.Downloading -> {
                QueueProgress("Tiến trình tải mô hình", state.progress)
                TextButton(onClick = vm::pauseDownload) { Text("Tạm dừng tải") }
                TextButton(onClick = vm::downloadModel) { Text("Tiếp tục tải") }
            }
            else -> {
                if (state is DownloadState.Error) Text(state.message)
                OutlinedButton(onClick = vm::downloadModel) { Text("Tải mô hình " + selected.displayName) }
                if (Build.VERSION.SDK_INT >= 26) TextButton(onClick = {
                    importId = selectedId
                    runCatching { pickWeights.launch(arrayOf("*/*")) }.onFailure { launchError = true }
                }) { Text("Chọn tệp mô hình gốc") }
            }
        }
    }
    if (launchError) Text("Không thể thực hiện thao tác. Hãy thử lại.")
    if (!working && !serviceError.isNullOrBlank()) Text("Không chuẩn bị được lớp nhạc. Kiểm tra mô hình và bộ nhớ.")
}

@Composable
private fun QueueProgress(label: String, value: Float) {
    val safe = value.coerceIn(0f, 1f)
    LinearProgressIndicator(
        progress = { safe },
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = label
            stateDescription = ((safe * 100).roundToInt()).toString() + " phần trăm"
        },
    )
}

@Composable
private fun MusicToneSettings(config: SoundstageConfig, update: UpdateMusicConfig) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var importError by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importError = false
            val newPath = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(context.filesDir, "autoeq").apply { mkdirs() }
                    val target = File.createTempFile("profile_", ".txt", dir)
                    try {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val size = input.read(buffer)
                                if (size < 0) break
                                check(output.size() + size <= 262144)
                                output.write(buffer, 0, size)
                            }
                            output.toByteArray()
                        } ?: error("Không mở được tệp")
                        check(bytes.isNotEmpty())
                        check(com.aistudio.mediatool.core.spatial.HeadphoneEqParser
                            .parse(bytes.toString(Charsets.UTF_8)).bands.isNotEmpty())
                        target.writeBytes(bytes)
                        target.absolutePath
                    } catch (error: Exception) {
                        target.delete()
                        throw error
                    }
                }.getOrNull()
            }
            if (newPath == null) importError = true else update {
                it.copy(
                    customEqPath = newPath,
                    headphoneEqPreset = com.aistudio.mediatool.core.spatial.HeadphoneEqPreset.CUSTOM_AUTOEQ,
                    graphicEqEnabled = false,
                )
            }
        }
    }
    AccessibleValueSlider(
        label = "Tốc độ phát", value = config.playbackSpeed, valueRange = 0.5f..2f,
        valueDescription = String.format(java.util.Locale.US, "%.2f lần", config.playbackSpeed),
        onValueChange = { v -> update { it.copy(playbackSpeed = v) } },
    )
    PoseSlider("Cao độ", config.pitchSemitones, -12f..12f, "nửa cung", 23) { v ->
        update { it.copy(pitchSemitones = v.roundToInt().toFloat()) }
    }
    SpatialEqControls(config, { selected -> update { current ->
        current.copy(
            headphoneEqPreset = selected.headphoneEqPreset,
            graphicEqEnabled = selected.graphicEqEnabled,
            graphicEqGainsDb = selected.graphicEqGainsDb,
        )
    } }, { runCatching { picker.launch(arrayOf("text/*", "*/*")) }.onFailure { importError = true } })
    if (importError) Text("Không đọc được cấu hình AutoEQ.")
    PoseSlider("Âm trầm", config.bassBoostDb, -6f..9f, "dB") { v -> update { it.copy(bassBoostDb = v) } }
    PoseSlider("Âm cao", config.trebleBoostDb, -6f..6f, "dB") { v -> update { it.copy(trebleBoostDb = v) } }
}

@Composable
private fun PoseSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, unit: String,
                       steps: Int = 0, onUpdate: (Float) -> Unit) {
    val spoken = if (unit == "mét") String.format(java.util.Locale.US, "%.1f", value)
        else value.roundToInt().toString()
    AccessibleValueSlider(label = label, valueDescription = "$spoken $unit", value = value,
        valueRange = range, steps = steps, onValueChange = onUpdate)
}

@Composable
private fun QueueChoice(label: String, values: List<String>, selectedIndex: Int, unset: String = "Chọn", onSelect: (Int) -> Unit) {
    var show by remember { mutableStateOf(false) }
    val current = values.getOrElse(selectedIndex) { unset }
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { show = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$label: $current", modifier = Modifier.weight(1f))
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null)
        }
        DropdownMenu(expanded = show, onDismissRequest = { show = false }) {
            values.forEachIndexed { index, value ->
                DropdownMenuItem(
                    text = { Text(value) },
                    modifier = Modifier.semantics { selected = index == selectedIndex },
                    onClick = { show = false; onSelect(index) },
                )
            }
        }
    }
}
