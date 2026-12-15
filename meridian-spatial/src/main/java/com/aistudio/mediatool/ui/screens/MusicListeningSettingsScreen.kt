package com.aistudio.mediatool.ui.screens

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aistudio.mediatool.MUSIC_SPATIAL_MODES
import com.aistudio.mediatool.core.diagnostics.DiagnosticLogger
import com.aistudio.mediatool.core.spatial.AcousticRoomPreset
import com.aistudio.mediatool.core.spatial.BrirRoomStore
import com.aistudio.mediatool.core.spatial.BundledBrirPreset
import com.aistudio.mediatool.core.spatial.SavedBrirRoom
import com.aistudio.mediatool.core.spatial.SoundstageConfig
import com.aistudio.mediatool.core.spatial.SoundstageMode
import com.aistudio.mediatool.core.spatial.SoundstageMotionMode
import com.aistudio.mediatool.core.spatial.SoundstagePreferences
import com.aistudio.mediatool.core.spatial.resolveHeadphoneEq
import com.aistudio.mediatool.core.spatial.environment.SavedEnvironmentPreset
import com.aistudio.mediatool.core.spatial.environment.RoomSpeakerLayouts
import com.aistudio.mediatool.loadSpatialSelection
import com.aistudio.mediatool.ui.components.ToolScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal typealias UpdateMusicConfig = ((SoundstageConfig) -> SoundstageConfig) -> Unit

internal data class MusicQueueSnapshot(
    val source: String?,
    val title: String?,
    val state: String,
    val effect: String,
    val note: String?,
) {
    companion object {
        fun from(prefs: SharedPreferences) = MusicQueueSnapshot(
            source = prefs.getString("source", null)
                ?.takeIf { it.startsWith("/") || it.startsWith("file://") || it.startsWith("content://") },
            title = prefs.getString("label", null),
            state = prefs.getString("state", "idle").orEmpty(),
            effect = prefs.getString("effect_state", "off").orEmpty(),
            note = prefs.getString("effect_note", null)?.takeIf(String::isNotBlank),
        )
    }
}

/** Settings only: this screen never owns, seeks, replaces or stops the Music queue. */
@Composable
internal fun MusicListeningSettingsScreen(panel: MusicSettingsPanel, onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    val transport = remember(context) { context.getSharedPreferences("spatial_music_transport", Context.MODE_PRIVATE) }
    var queue by remember(transport) { mutableStateOf(MusicQueueSnapshot.from(transport)) }
    var config by remember(context) { mutableStateOf(loadSpatialSelection(context)) }
    var activeRoom by remember { mutableStateOf<SavedEnvironmentPreset?>(null) }
    val scroll = rememberScrollState()
    var legacyDestination by rememberSaveable { mutableStateOf<String?>(null) }
    val visiblePanel = if (panel == MusicSettingsPanel.LEGACY_AUDIO && legacyDestination != null)
        MusicSettingsPanel.from(legacyDestination) else panel
    val nestedLegacyScreen = visiblePanel != panel
    val closePanel = if (nestedLegacyScreen) ({ legacyDestination = null }) else onNavigateBack
    BackHandler(enabled = nestedLegacyScreen, onBack = closePanel)
    val update: UpdateMusicConfig = { transform ->
        val current = loadSpatialSelection(context)
        val rawNext = transform(current).normalized()
        val next = if (rawNext.mode !in MUSIC_SPATIAL_MODES) rawNext.copy(mode = SoundstageMode.FULL_MIX) else rawNext
        if (current != next) {
            SoundstagePreferences.save(context, next)
            if (current.mode != next.mode || current.enabled != next.enabled ||
                current.selectedBrirRoomId != next.selectedBrirRoomId ||
                current.selectedEnvironmentPresetId != next.selectedEnvironmentPresetId) {
                DiagnosticLogger.info(
                    "MusicSpatialUI", "config_updated",
                    fields = mapOf(
                        "enabled" to next.enabled,
                        "mode" to next.mode.name,
                        "brir_room" to next.selectedBrirRoomId,
                        "env_preset" to next.selectedEnvironmentPresetId,
                    ),
                )
            }
        }
        config = next
    }
    DisposableEffect(transport, panel) {
        if (panel != MusicSettingsPanel.SPATIAL) return@DisposableEffect onDispose { }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key == null || key in setOf("source", "label", "state", "effect_state", "effect_note")) {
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

    ToolScaffold(title = visiblePanel.title, onNavigateBack = closePanel) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (visiblePanel) {
                MusicSettingsPanel.LEGACY_AUDIO -> listOf(
                    "eq" to MusicSettingsPanel.EQUALIZER.title,
                    "speed_pitch" to MusicSettingsPanel.SPEED_PITCH.title,
                    "bass_treble" to MusicSettingsPanel.BASS_TREBLE.title,
                ).forEach { (key, label) ->
                    OutlinedButton(onClick = { legacyDestination = key }, modifier = Modifier.fillMaxWidth()) { Text(label) }
                }
                MusicSettingsPanel.EQUALIZER -> MusicEqualizerSettings(config, update)
                MusicSettingsPanel.SPEED_PITCH -> MusicSpeedPitchSettings(config, update)
                MusicSettingsPanel.BASS_TREBLE -> MusicBassTrebleSettings(config, update)
                MusicSettingsPanel.SPATIAL -> {
                    val selectedModeIdx = MUSIC_SPATIAL_MODES.indexOf(config.mode).coerceAtLeast(0)
                    CompactMusicSwitch("Bật 3D", config.enabled) { on -> update { it.copy(enabled = on) } }
                    MusicChoice("Chế độ", MUSIC_SPATIAL_MODES.map {
                        when (it) {
                            SoundstageMode.FULL_MIX -> "Toàn bản nhạc"
                            SoundstageMode.BRIR_ROOM -> "Phòng thu thật"
                            SoundstageMode.ENVIRONMENT_3D -> "Phòng ảo"
                            else -> it.label
                        }
                    }, selectedModeIdx) { index ->
                        val chosen = MUSIC_SPATIAL_MODES.getOrElse(index) { SoundstageMode.FULL_MIX }
                        update { current -> current.copy(mode = chosen) }
                    }
                    if (config.enabled) {
                        val status = when {
                            config.mode != SoundstageMode.ENVIRONMENT_3D && queue.state == "idle" &&
                                queue.source == null && queue.title == null -> "Chưa chọn bài."
                            queue.state == "preparing" || queue.effect == "buffering" || queue.effect == "buffering_room" -> "Đang nạp âm thanh."
                            queue.effect == "fallback" -> queue.note ?: "Hiệu ứng chưa dùng được với bài này. Đang giữ âm thanh gốc."
                            queue.effect == "active" -> null
                            else -> null
                        }
                        if (status != null) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    when (config.mode) {
                        SoundstageMode.BRIR_ROOM -> QueueBrirSettings(config, update)
                        SoundstageMode.ENVIRONMENT_3D -> {
                            val needsSpeaker = observeRoomSpeakerHint(config.selectedEnvironmentPresetId)
                            EnvironmentModeSection(
                                selectedPresetId = config.selectedEnvironmentPresetId,
                                onSelectedPresetIdChange = { id -> update { it.copy(selectedEnvironmentPresetId = id) } },
                                onEnterEnvironment = { room ->
                                    update { it.copy(selectedEnvironmentPresetId = room.id) }
                                    activeRoom = room
                                },
                                listeningLayout = true,
                                allowEnter = config.enabled,
                                showSpeakerHint = needsSpeaker,
                            )
                        }
                        else -> QueueMixSettings(config, update)
                    }
                }
            }
        }
    }
}

@Composable
private fun observeRoomSpeakerHint(selectedId: String?): Boolean {
    val context = LocalContext.current
    val resolvedRoom by produceState<Pair<String?, SavedEnvironmentPreset?>?>(null, context, selectedId) {
        value = selectedId to withContext(Dispatchers.IO) { RoomSpeakerLayouts.listeningRoom(context, selectedId) }
    }
    val room = resolvedRoom?.takeIf { it.first == selectedId }?.second
    val prefs = remember(context) { RoomSpeakerLayouts.prefs(context) }
    var needSpeaker by remember(room?.id) { mutableStateOf(false) }
    DisposableEffect(room?.id, prefs) {
        val id = room?.id
        fun refresh() { needSpeaker = id != null && RoomSpeakerLayouts.load(context, id).isEmpty() }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == id) refresh()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        refresh()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return needSpeaker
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
    MusicChoice("Phòng nghe", rooms.map { it.label }, config.roomPreset.ordinal) { i ->
        update { it.copy(roomPreset = rooms[i]) }
    }
    val context = LocalContext.current
    val carriesHeadMotion = remember(context) {
        context.getSystemService(android.hardware.SensorManager::class.java)
            ?.getDefaultSensor(android.hardware.Sensor.TYPE_GAME_ROTATION_VECTOR) != null
    }
    val visibleMotion = motion.filter { it != SoundstageMotionMode.HEAD_TRACKING || carriesHeadMotion }
    MusicChoice("Chuyển động", visibleMotion.map { it.label }, visibleMotion.indexOf(config.motionMode)) { i ->
        update { it.copy(motionMode = visibleMotion[i]) }
    }
    CompactMusicSlider("Độ rộng", config.widthPercent, 0f..150f, "phần trăm") { v -> update { it.copy(widthPercent = v) } }
    CompactMusicSlider("Góc ngang", config.azimuthDeg, -180f..180f, "độ") { v -> update { it.copy(azimuthDeg = v) } }
    CompactMusicSlider("Góc cao", config.elevationDeg, -60f..90f, "độ") { v -> update { it.copy(elevationDeg = v) } }
    CompactMusicSlider("Khoảng cách", config.distanceM, 0.8f..5.0f, "mét") { v -> update { it.copy(distanceM = v) } }
    if (config.roomPreset != AcousticRoomPreset.OFF) {
        CompactMusicSlider("Độ vang", config.roomWet * 100, 0f..100f, "phần trăm") { v -> update { it.copy(roomWet = v / 100f) } }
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
    val activeId = options.firstOrNull { it.id == config.selectedBrirRoomId }?.id
        ?: when (config.brirPreset) {
            BundledBrirPreset.NONE -> options.firstOrNull()?.id
            BundledBrirPreset.CUSTOM -> null
            else -> options.firstOrNull { it.assetFileName == config.brirPreset.assetFileName }?.id
        }
    if (options.isNotEmpty()) {
        MusicChoice("Phòng đo thật", options.map { it.name }, options.indexOfFirst { it.id == activeId },
            unset = if (config.customBrirPath != null) "Phòng tùy chỉnh đã lưu" else "Chọn phòng") { i ->
            update { it.copy(selectedBrirRoomId = options[i].id) }
        }
    }
    if (options.isNotEmpty() || activeId != null || config.brirPreset != BundledBrirPreset.NONE) {
        CompactMusicSwitch(
            label = "Giữ âm trầm",
            checked = config.effectivePreserveBass(),
            onCheckedChange = { value -> update { it.copy(brirPreserveBass = value) } },
        )
        CompactMusicSlider("Mức hiệu ứng", config.brirWet * 100, 0f..100f, "phần trăm") { v ->
            update { it.copy(brirWet = v / 100f) }
        }
    }
}

@Composable
internal fun MusicChoice(label: String, values: List<String>, selectedIndex: Int, unset: String = "Chọn", onSelect: (Int) -> Unit) {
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
