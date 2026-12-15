package com.aistudio.mediatool.ui.screens

import com.aistudio.mediatool.core.ml.SpatialStemPcm
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import com.aistudio.mediatool.core.spatial.SavedSoundstagePreset
import com.aistudio.mediatool.core.spatial.SoundstagePresetStore
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.aistudio.mediatool.core.RecentMediaBuffer
import com.aistudio.mediatool.navigation.Route
import com.aistudio.mediatool.core.DocumentUtils
import com.aistudio.mediatool.core.GetContentWithMimeTypes
import com.aistudio.mediatool.core.media.MediaEngine
import com.aistudio.mediatool.core.media.MediaProcessingForegroundController
import com.aistudio.mediatool.core.ml.ModelDownloader
import com.aistudio.mediatool.core.ml.SeparationState
import com.aistudio.mediatool.core.ml.StemEngineRouter
import com.aistudio.mediatool.core.ml.StemModelRegistry
import com.aistudio.mediatool.core.ml.StemService
import com.aistudio.mediatool.core.spatial.AcousticRoomPreset
import com.aistudio.mediatool.core.spatial.BrirRoomStore
import com.aistudio.mediatool.core.spatial.BundledBrirPreset
import com.aistudio.mediatool.core.spatial.SavedBrirRoom
import com.aistudio.mediatool.core.spatial.GraphicEqualizer
import com.aistudio.mediatool.core.spatial.HeadTrackingController
import com.aistudio.mediatool.core.spatial.resolveHeadphoneEq
import com.aistudio.mediatool.core.spatial.HeadphoneEqPreset
import com.aistudio.mediatool.core.spatial.HrtfLibrary
import com.aistudio.mediatool.core.spatial.HrtfProfileStore
import com.aistudio.mediatool.core.spatial.HrtfSelection
import com.aistudio.mediatool.core.spatial.MultiLayerAudioPlayer
import com.aistudio.mediatool.core.spatial.SoundstageConfig
import com.aistudio.mediatool.core.spatial.SoundstageExportFormat
import com.aistudio.mediatool.core.spatial.SoundstageExporter
import com.aistudio.mediatool.core.spatial.SoundstageLayer
import com.aistudio.mediatool.core.spatial.SoundstageMode
import com.aistudio.mediatool.core.spatial.environment.SavedEnvironmentPreset
import com.aistudio.mediatool.core.spatial.SoundstagePreferences
import com.aistudio.mediatool.core.spatial.SoundstageSpeakerSlot
import com.aistudio.mediatool.core.spatial.SpeakerPositionPreset
import com.aistudio.mediatool.core.spatial.SpatialAuxEffect
import com.aistudio.mediatool.core.spatial.SpatialAudioProcessor
import com.aistudio.mediatool.core.spatial.SoundstageMotionMode
import com.aistudio.mediatool.ui.components.AccessibleValueSlider
import com.aistudio.mediatool.ui.components.AccessibleSwitchRow
import com.aistudio.mediatool.ui.components.RecentMediaQuickButton
import com.aistudio.mediatool.ui.components.ResultFileActions
import com.aistudio.mediatool.ui.components.StickyProcessBar
import com.aistudio.mediatool.ui.components.ToolScaffold
import com.aistudio.mediatool.ui.components.ToolSectionCard
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@AndroidxOptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
fun SpatialSoundstageScreen(
    onNavigateBack: () -> Unit,
    vm: SpatialSoundstageViewModel = viewModel(),
    onAnalyze: ((Uri) -> Unit)? = null,
    initialSource: Uri? = null,
    initialLabel: String? = null,
    initialPosition: Long = 0L,
    onSourceSeeded: () -> Unit = {},
    onPlayExport: ((String) -> Unit)? = null,
    onOpenStem: ((Uri?, String?) -> Unit)? = null,
    startInAudioControls: Boolean = false,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val mediaEngine = vm.mediaEngine
    val exporter = vm.exporter
    val multiPlayer = vm.multiPlayer
    val headTracker = vm.headTracker
    val player = vm.player

    val config by vm.config.collectAsStateWithLifecycle()
    val multiPlaying by multiPlayer.isPlaying.collectAsStateWithLifecycle()
    val singleHrtfStatus by vm.spatialProcessor.hrtfStatus.collectAsStateWithLifecycle()
    val sourceChannelMask by vm.spatialProcessor.sourceChannelMask.collectAsStateWithLifecycle()
    val multiHrtfStatus by multiPlayer.hrtfStatus.collectAsStateWithLifecycle()
    val multiDurMs by multiPlayer.durationMs.collectAsStateWithLifecycle()
    val exoPlaying by vm.exoPlaying.collectAsStateWithLifecycle()
    val exoDurMs by vm.exoDurMs.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    val brirRooms by vm.brirRooms.collectAsStateWithLifecycle()
    val latestStemServiceState by StemService.separationState.collectAsStateWithLifecycle()

    val loadedLayers by vm.loadedLayers.collectAsStateWithLifecycle()
    val stemQuality by multiPlayer.stemQuality.collectAsStateWithLifecycle()
    val loadedStemSource by vm.loadedStemSource.collectAsStateWithLifecycle()
    val selectedLayer by vm.selectedLayer.collectAsStateWithLifecycle()
    val speakerSlots by vm.speakerSlots.collectAsStateWithLifecycle()
    val selectedSpeakerIndex by vm.selectedSpeakerIndex.collectAsStateWithLifecycle()
    val isLoadingSpeakers by vm.isLoadingSpeakers.collectAsStateWithLifecycle()
    val isSeparating by vm.isSeparating.collectAsStateWithLifecycle()
    val separationProgress by vm.separationProgress.collectAsStateWithLifecycle()
    val isExporting by vm.isExporting.collectAsStateWithLifecycle()
    val exportProgress by vm.exportProgress.collectAsStateWithLifecycle()

    var sourceUriText by rememberSaveable { mutableStateOf(initialSource?.toString()) }
    var sourceName by rememberSaveable { mutableStateOf(initialLabel) }
    var pendingPosition by rememberSaveable { mutableLongStateOf(initialPosition) }
    val launchIntent = androidx.activity.compose.LocalActivity.current?.intent
    var resumeInRoom by rememberSaveable {
        mutableStateOf(initialSource != null && launchIntent?.getBooleanExtra("music.spatial.playing", false) == true)
    }
    var warnedUncached by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(launchIntent) {
        if (!warnedUncached && sourceUriText == null && launchIntent?.getBooleanExtra("music.spatial.uncached", false) == true) {
            warnedUncached = true
            Toast.makeText(context, "Bài trực tuyến chưa có bản đệm đầy đủ. Hãy chọn tệp trên máy.", Toast.LENGTH_LONG).show()
        }
    }
    var roomInput by remember { mutableStateOf<RoomSong?>(null) }
    LaunchedEffect(Unit) { onSourceSeeded() }
    var sourceHasVideo by rememberSaveable { mutableStateOf(false) }
    var exportedPath by rememberSaveable { mutableStateOf<String?>(null) }
    var exportedRoom by rememberSaveable { mutableStateOf<String?>(null) }
    val exportedFile = remember(exportedPath) {
        exportedPath?.let(::File)?.takeIf { it.isFile && it.length() > 0L }
    }

    var selectedPresetId by rememberSaveable { mutableStateOf<String?>(null) }
    var showPresetPickerDialog by remember { mutableStateOf(false) }
    var showAddPresetDialog by remember { mutableStateOf(false) }
    var newPresetNameInput by remember { mutableStateOf("") }
    var actionTargetPreset by remember { mutableStateOf<SavedSoundstagePreset?>(null) }
    var confirmDeletePreset by remember { mutableStateOf<SavedSoundstagePreset?>(null) }
    var renameTargetPreset by remember { mutableStateOf<SavedSoundstagePreset?>(null) }
    var renamePresetInput by remember { mutableStateOf("") }
    var pendingExportPreset by remember { mutableStateOf<SavedSoundstagePreset?>(null) }

    var showBrirPickerDialog by remember { mutableStateOf(false) }
    var showAddBrirDialog by remember { mutableStateOf(false) }
    var newBrirNameInput by remember { mutableStateOf("") }
    var pendingAddBrirTempFile by remember { mutableStateOf<File?>(null) }
    var pendingAddBrirExt by remember { mutableStateOf("wav") }
    var actionTargetBrir by remember { mutableStateOf<SavedBrirRoom?>(null) }
    var confirmDeleteBrir by remember { mutableStateOf<SavedBrirRoom?>(null) }
    var renameTargetBrir by remember { mutableStateOf<SavedBrirRoom?>(null) }
    var renameBrirInput by remember { mutableStateOf("") }
    var pendingExportBrir by remember { mutableStateOf<SavedBrirRoom?>(null) }
    var speakerPickerReplaceIndex by remember { mutableStateOf<Int?>(null) }

    val sourceUri = sourceUriText?.let(Uri::parse)
    val isMultiMode = config.mode == SoundstageMode.MULTI_LAYER
    val isSpeakerRoomMode = config.mode == SoundstageMode.MULTI_SPEAKER
    val isMultiReady = isMultiMode && loadedLayers.isNotEmpty() && !isSeparating && !isLoadingSpeakers
    val isSpeakerReady = isSpeakerRoomMode && speakerSlots.isNotEmpty() && !isLoadingSpeakers && !isSeparating
    val useMultiPlayer = isMultiReady || isSpeakerReady
    val isBrirActive = config.mode == SoundstageMode.BRIR_ROOM
    val discreteSurround = config.mode == SoundstageMode.FULL_MIX && sourceUri != null && sourceChannelMask != 0
    val isEnvironmentMode = config.mode == SoundstageMode.ENVIRONMENT_3D
    var activeEnvironmentPreset by remember { mutableStateOf<SavedEnvironmentPreset?>(null) }

    fun updateConfig(next: SoundstageConfig, preservePreset: Boolean = false) {
        if (!preservePreset) {
            selectedPresetId = null
        }
        vm.updateConfig(next)
    }

    fun songAtPlayhead(): RoomSong? {
        val text = sourceUriText ?: return null
        val prepared = vm.lastPreparedUriText == text
        val ended = prepared && player.playbackState == Player.STATE_ENDED
        val position = when {
            ended -> 0L
            prepared -> player.currentPosition
            else -> pendingPosition
        }
        return RoomSong.from(text, sourceName, position,
            !ended && (resumeInRoom || (prepared && player.playWhenReady)))
    }

    fun rememberPlaybackForModeSwitch() {
        if (player.playbackState == Player.STATE_ENDED) resumeInRoom = false
        else if (vm.lastPreparedUriText == sourceUriText && player.playWhenReady) resumeInRoom = true
        if (isSpeakerReady && speakerSlots.all { it.sourceUriText == sourceUriText }) {
            if (multiPlayer.isPlaying.value) resumeInRoom = true
            val position = multiPlayer.positionMs.value
            if (vm.lastPreparedUriText == sourceUriText) player.seekTo(position) else pendingPosition = position
        }
    }

    fun enterRoom(preset: SavedEnvironmentPreset) {
        if (activeEnvironmentPreset != null) return
        roomInput = songAtPlayhead()
        player.pause()
        multiPlayer.pause()
        activeEnvironmentPreset = preset
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) resumeInRoom = false
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    LaunchedEffect(vm) {
        vm.toastMessages.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    DisposableEffect(config.motionMode, isBrirActive, isEnvironmentMode, lifecycleOwner) {
        val wantHeadTracking = !isBrirActive && !isEnvironmentMode && config.motionMode == SoundstageMotionMode.HEAD_TRACKING
        if (wantHeadTracking) {
            headTracker.start()
        } else {
            headTracker.stop()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    headTracker.stop()
                    // Back can return to the MPK before the original 250-ms debounce.
                    SoundstagePreferences.save(context, vm.config.value)
                }
                Lifecycle.Event.ON_RESUME -> if (wantHeadTracking) headTracker.start()
                Lifecycle.Event.ON_STOP -> {
                    resumeInRoom = false
                    player.pause()
                    multiPlayer.pause()
                }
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
            pendingAddBrirTempFile?.delete()
            pendingAddBrirTempFile = null
        }
    }

    LaunchedEffect(sourceUriText) {
        val uri = sourceUri ?: return@LaunchedEffect
        if (vm.lastPreparedUriText != sourceUriText) {
            val layout = withContext(Dispatchers.IO) {
                runCatching {
                    val extractor = android.media.MediaExtractor()
                    val masks = mutableSetOf<Int>()
                    try {
                        extractor.setDataSource(context, uri, null)
                        for (index in 0 until extractor.trackCount) {
                            val format = extractor.getTrackFormat(index)
                            if (format.getString(android.media.MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                                val channels = format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)
                                val mask = if (format.containsKey(android.media.MediaFormat.KEY_CHANNEL_MASK))
                                    format.getInteger(android.media.MediaFormat.KEY_CHANNEL_MASK) else null
                                com.aistudio.mediatool.core.spatial.SpatialInputFormat.requireKnownLayout(channels, mask)
                                masks.add(if (channels > 2) checkNotNull(mask) else 0)
                            }
                        }
                        require(masks.isNotEmpty()) { "Không tìm thấy luồng âm thanh." }
                        require(masks.size == 1) { "Các luồng âm thanh có sơ đồ kênh khác nhau. Hãy chọn tệp chỉ có một sơ đồ kênh." }
                        masks.single()
                    } finally { extractor.release() }
                }
            }
            val layoutError = layout.exceptionOrNull()
            if (layoutError != null) {
                player.stop()
                player.clearMediaItems()
                vm.spatialProcessor.setSourceChannelMask(0)
                vm.lastPreparedUriText = null
                Toast.makeText(context, layoutError.message ?: "Sơ đồ kênh không hợp lệ.", Toast.LENGTH_LONG).show()
                return@LaunchedEffect
            }
            vm.spatialProcessor.setSourceChannelMask(layout.getOrThrow())
            vm.lastPreparedUriText = sourceUriText
            player.setMediaItem(MediaItem.fromUri(uri))
            if (pendingPosition > 0L) {
                player.seekTo(pendingPosition)
                pendingPosition = 0L
            }
            player.prepare()
            val current = vm.config.value
            player.playWhenReady = current.autoPlayOnSelect && activeEnvironmentPreset == null &&
                current.mode != SoundstageMode.ENVIRONMENT_3D && current.mode != SoundstageMode.MULTI_SPEAKER &&
                lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        sourceHasVideo = withContext(Dispatchers.IO) {
            runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                        .equals("yes", ignoreCase = true)
                } finally {
                    retriever.release()
                }
            }.getOrDefault(false)
        }
    }

    LaunchedEffect(config.playbackSpeed, config.pitchSemitones) {
        try {
            player.setPlaybackParameters(PlaybackParameters(config.playbackSpeed, config.pitchFactor()))
        } catch (error: Exception) {
            player.pause()
            Toast.makeText(context, "Không đổi được tốc độ hoặc cao độ.", Toast.LENGTH_LONG).show()
        }
    }

    suspend fun loadPairs(
        pairs: List<Pair<SoundstageLayer, File>>,
        source: SpatialSoundstageViewModel.LoadedStemSource,
        spatial: SpatialStemPcm? = null,
        reference: Uri? = null,
    ) {
        player.pause()
        vm.separationProgress.value = 0.9f
        val previous = multiPlayer.currentTracks()
        try {
            val ok = multiPlayer.loadStems(pairs, referenceUri = reference, spatial = spatial)
            if (!ok) Toast.makeText(context, "Không nạp được lớp mới.", Toast.LENGTH_LONG).show()
        } finally {
            // A cancellation at withContext's return boundary can occur after the
            // player committed. Reconcile identity with the actual PCM snapshot.
            val current = multiPlayer.currentTracks()
            if (current !== previous && current.isNotEmpty() && current.all { it.speakerId == null }) {
                val nextLayers = current.map { it.layer }
                vm.loadedStemSource.value = source
                vm.loadedLayers.value = nextLayers
                vm.speakerSlots.value = emptyList()
                vm.selectedSpeakerIndex.value = 0
                vm.selectedLayer.value = nextLayers.first()
                exportedPath = null
            } else if (current.isEmpty()) {
                vm.loadedStemSource.value = null
                vm.loadedLayers.value = emptyList()
                vm.speakerSlots.value = emptyList()
            }
        }
    }

    suspend fun loadStemSuccess(success: SeparationState.Success, source: SpatialSoundstageViewModel.LoadedStemSource, spatial: SpatialStemPcm? = null) {
        val pairs = buildList {
            add(SoundstageLayer.VOCALS to success.vocalsFile)
            val hasFour = success.drumsFile != null && success.bassFile != null && success.otherFile != null
            if (hasFour) {
                add(SoundstageLayer.DRUMS to success.drumsFile!!)
                add(SoundstageLayer.BASS to success.bassFile!!)
                add(SoundstageLayer.OTHER to success.otherFile!!)
            } else {
                add(SoundstageLayer.MUSIC to success.musicFile)
            }
        }
        loadPairs(pairs, source, spatial)
    }

    var legacy by remember { mutableStateOf<List<LegacyStemSet>>(emptyList()) }
    var showLegacy by remember { mutableStateOf(false) }
    LaunchedEffect(isMultiMode, sourceUriText) {
        legacy = emptyList()
        if (!isMultiMode) return@LaunchedEffect
        val candidates = withContext(Dispatchers.IO) {
            val saved = context.getSharedPreferences("meridian_music", Context.MODE_PRIVATE)
            val paths = linkedSetOf<String>()
            val selected = sourceUri
            if (selected?.scheme == "file") selected.path?.let { paths.add(it) }
            else if (selected?.scheme == "content") paths.add(selected.toString())
            for (key in listOf("sp_stem_sources", "queue", "recent")) {
                val entries = runCatching { org.json.JSONArray(saved.getString(key, "[]") ?: "[]") }
                    .getOrNull() ?: continue
                for (i in 0 until entries.length()) paths.add(entries.optString(i))
            }
            paths.mapNotNull { path ->
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                runCatching {
                    val item = LegacyStemSet.find(context.filesDir, path) ?: return@runCatching null
                    if (path.startsWith("content://")) {
                        val fd = context.contentResolver.openAssetFileDescriptor(Uri.parse(path), "r")
                            ?: return@runCatching null
                        fd.close()
                    }
                    item
                }.getOrNull()
            }
        }
        legacy = candidates
    }

    fun openLegacy(item: LegacyStemSet) {
        if (vm.isSeparating.value || vm.isLoadingSpeakers.value || vm.isExporting.value) return
        vm.isSeparating.value = true
        vm.stemLoadJob = scope.launch {
            val work = File(context.cacheDir, "soundstage_import_${UUID.randomUUID()}")
            try {
                val copies = withContext(Dispatchers.IO) {
                    com.aistudio.mediatool.core.SpatialStorageBudget.requireFree(
                        context.cacheDir, item.bytesPerTrack * 9L + 176L, "nạp bản tách cũ",
                    )
                    item.wrapCopies(work)
                }
                val source = if (item.source.startsWith("content://")) Uri.parse(item.source)
                    else Uri.fromFile(File(item.source))
                val layers = listOf(SoundstageLayer.VOCALS, SoundstageLayer.DRUMS,
                    SoundstageLayer.BASS, SoundstageLayer.OTHER)
                loadPairs(layers.zip(copies), SpatialSoundstageViewModel.LoadedStemSource(
                    source.lastPathSegment ?: "Bản đã tách"), reference = source)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "Không nạp được bản tách cũ.", Toast.LENGTH_LONG).show()
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    work.deleteRecursively()
                }
                vm.isSeparating.value = false
                vm.separationProgress.value = 0f
            }
        }
    }

    if (showLegacy) AlertDialog(
        onDismissRequest = { showLegacy = false },
        title = { Text("Bản đã tách") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                legacy.forEach { item ->
                    val name = if (item.source.startsWith("content://"))
                        Uri.parse(item.source).lastPathSegment else File(item.source).name
                    OutlinedButton(
                        onClick = { showLegacy = false; openLegacy(item) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(name ?: "Bản đã tách") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showLegacy = false }) { Text("Đóng") } },
    )

    fun startStemLoad(success: SeparationState.Success) {
        if (vm.isSeparating.value || vm.isLoadingSpeakers.value || vm.isExporting.value) return
        vm.isSeparating.value = true
        vm.stemLoadJob = scope.launch {
            try {
                // The service result does not prove identity with the current picker.
                // Export as audio unless the exact source is known.
                loadStemSuccess(success, SpatialSoundstageViewModel.LoadedStemSource("Kết quả vừa tách"))
            } finally {
                vm.isSeparating.value = false
                vm.separationProgress.value = 0f
            }
        }
    }

    fun startAutoSeparate() {
        val uri = sourceUri ?: return
        val stemSourceName = sourceName ?: "Tệp đã chọn"
        if (vm.isSeparating.value || vm.isLoadingSpeakers.value || vm.isExporting.value) return
        player.pause()
        multiPlayer.pause()
        vm.isSeparating.value = true
        vm.separationProgress.value = 0.02f
        vm.separationJob = scope.launch(Dispatchers.IO) {
            val sepTaskId = "soundstage_sep_${UUID.randomUUID().toString().take(8)}"
            MediaProcessingForegroundController.acquire(context, sepTaskId, "Đang tách lớp cho Không gian 3D")
            try {
                // Probe the captured URI, not asynchronous metadata belonging to the previous picker item.
                val hasVideo = runCatching {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, uri)
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO).equals("yes", ignoreCase = true)
                    } finally { retriever.release() }
                }.getOrDefault(false)
                val stemSource = SpatialSoundstageViewModel.LoadedStemSource(stemSourceName, if (hasVideo) uri.toString() else null)
                multiPlayer.releaseIdleEngineForHeavyWork()
                val downloader = ModelDownloader(context)
                val chosenModel = config.preferredStemModelId?.let {
                    StemModelRegistry.find(it) ?: error("Không có mô hình đã chọn. Hãy chọn lại mô hình.")
                }
                val readyModel = if (chosenModel != null) {
                    if (downloader.isModelDownloaded(chosenModel.modelSpec)) {
                        chosenModel
                    } else {
                        error("Chưa tải mô hình ${chosenModel.displayName}.")
                    }
                } else {
                    val preferredOrder = listOf(
                        StemModelRegistry.scnetSmallFourStem,
                        StemModelRegistry.demucsFourStem,
                        StemModelRegistry.melBandRoFormerInt8,
                        StemModelRegistry.uvrMdxVocFtLiteRt,
                        StemModelRegistry.demucsTwoStemLite,
                    )
                    preferredOrder.firstOrNull { downloader.isModelDownloaded(it.modelSpec) }
                        ?: error("Chưa có mô hình tách nhạc.")
                }
                val modelFile = downloader.modelFile(readyModel.modelSpec)
                val router = StemEngineRouter(context, modelFile, readyModel, UUID.randomUUID().toString())
                vm.activeSeparator = router
                SpatialStemPcm(context.cacheDir).use { pcm ->
                    router.separate(uri, pcm).collect { state ->
                        when (state) {
                            is SeparationState.Progress -> {
                                val pct = (state.value * 100f).roundToInt().coerceIn(0, 100)
                                MediaProcessingForegroundController.update(context, sepTaskId, "Đang tách lớp 3D ($pct%)")
                                withContext(Dispatchers.Main) {
                                    vm.separationProgress.value = (state.value * 0.9f).coerceIn(0.02f, 0.9f)
                                }
                            }
                            is SeparationState.Success -> withContext(Dispatchers.Main) {
                                vm.activeSeparator = null
                                loadStemSuccess(state, stemSource, pcm)
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, error.message ?: "Không thể tách lớp", Toast.LENGTH_LONG).show()
                }
            } finally {
                MediaProcessingForegroundController.release(context, sepTaskId, "separation_finished")
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    vm.activeSeparator = null
                    vm.isSeparating.value = false
                    vm.separationProgress.value = 0f
                }
            }
        }
    }

    fun applySourceMedia(uri: Uri, name: String) {
        if (vm.isSeparating.value || vm.isLoadingSpeakers.value || vm.isExporting.value) {
            Toast.makeText(context, "Đang xử lý, chờ hoàn tất.", Toast.LENGTH_SHORT).show()
            return
        }
        pendingPosition = 0L
        resumeInRoom = false
        sourceUriText = uri.toString()
        sourceName = name
        exportedPath = null
        player.pause()
        multiPlayer.pause()
        // Keep the old decoded stems and their own source identity until replacement commits.
    }

    LaunchedEffect(Unit) {
        RecentMediaBuffer.consumePendingHandoff(Route.SpatialSoundstage.path)?.let { entry ->
            runCatching { entry.contentUri(context) }.onSuccess { uri ->
                applySourceMedia(uri, entry.displayName)
            }
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(GetContentWithMimeTypes()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        DocumentUtils.persistReadPermission(context, uri)
        applySourceMedia(uri, DocumentUtils.displayName(context, uri))
    }
    fun reloadSpeakersIntoPlayer(nextSlots: List<SoundstageSpeakerSlot>, selectIndex: Int) {
        if (vm.isLoadingSpeakers.value || vm.isSeparating.value || vm.isExporting.value) return
        val sameSong = nextSlots.isNotEmpty() && nextSlots.all { it.sourceUriText == sourceUriText }
        val song = if (sameSong) songAtPlayhead() else null
        val position = if (speakerSlots.isNotEmpty()) multiPlayer.positionMs.value else song?.positionMs ?: 0L
        val shouldPlay = if (speakerSlots.isNotEmpty()) multiPlayer.isPlaying.value else song?.playing == true
        player.pause()
        multiPlayer.pause()
        vm.isLoadingSpeakers.value = true
        vm.speakerLoadJob = scope.launch {
            val previous = multiPlayer.currentTracks()
            var success = false
            try {
                success = multiPlayer.loadSpeakers(nextSlots, mediaEngine)
                if (!success) Toast.makeText(context, "Không thể nạp tệp cho loa mới", Toast.LENGTH_LONG).show()
            } finally {
                // withContext may be cancelled after committing PCM but before
                // returning. Reconcile from the actual published track identity.
                val current = multiPlayer.currentTracks()
                if (success || (current !== previous && current.isNotEmpty() &&
                        current.map { it.speakerId } == nextSlots.take(current.size).map { it.id })) {
                    vm.speakerSlots.value = nextSlots.take(current.size)
                    if (success && sourceUriText == null && nextSlots.size == 1) {
                        sourceUriText = nextSlots.first().sourceUriText
                        sourceName = nextSlots.first().displayName
                        pendingPosition = 0L
                    }
                    if (success && sameSong) {
                        multiPlayer.seekTo(position)
                        if (shouldPlay && vm.config.value.mode == SoundstageMode.MULTI_SPEAKER &&
                            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                        ) multiPlayer.play()
                    }
                    vm.selectedSpeakerIndex.value = selectIndex.coerceIn(0, (current.size - 1).coerceAtLeast(0))
                    vm.loadedLayers.value = emptyList()
                    vm.loadedStemSource.value = null
                    exportedPath = null
                } else if (current.isEmpty()) {
                    vm.speakerSlots.value = emptyList()
                    vm.loadedLayers.value = emptyList()
                    vm.loadedStemSource.value = null
                    exportedPath = null
                }
                vm.isLoadingSpeakers.value = false
            }
        }
    }

    fun addOrReplaceSpeaker(uri: Uri, name: String, replaceIndex: Int?) {
        val current = speakerSlots.toMutableList()
        if (replaceIndex != null && replaceIndex in current.indices) {
            val prev = current[replaceIndex]
            current[replaceIndex] = prev.copy(displayName = name, sourceUriText = uri.toString())
            reloadSpeakersIntoPlayer(current, replaceIndex)
        } else if (current.size < 6) {
            val preset = SpeakerPositionPreset.defaultForIndex(current.size)
            current += SoundstageSpeakerSlot(
                id = UUID.randomUUID().toString().take(8),
                displayName = name,
                sourceUriText = uri.toString(),
                positionPreset = preset,
                pose = preset.toPose(),
            )
            reloadSpeakersIntoPlayer(current, current.lastIndex)
        }
    }

    fun updateSelectedSpeaker(transform: (SoundstageSpeakerSlot) -> SoundstageSpeakerSlot) {
        if (vm.isLoadingSpeakers.value || vm.isSeparating.value || vm.isExporting.value) return
        val idx = selectedSpeakerIndex
        if (idx !in speakerSlots.indices) return
        val updated = speakerSlots.toMutableList()
        updated[idx] = transform(updated[idx]).let { it.copy(pose = it.pose.normalized()) }
        vm.speakerSlots.value = updated
        multiPlayer.updateSpeakerPoses(updated.map { it.pose })
    }

    val speakerPicker = rememberLauncherForActivityResult(GetContentWithMimeTypes()) { uri ->
        val replaceIdx = speakerPickerReplaceIndex
        speakerPickerReplaceIndex = null
        uri ?: return@rememberLauncherForActivityResult
        DocumentUtils.persistReadPermission(context, uri)
        addOrReplaceSpeaker(uri, DocumentUtils.displayName(context, uri), replaceIdx)
    }


    fun addSpeakerFromCurrentSong() {
        val song = songAtPlayhead()
        if (song != null) {
            addOrReplaceSpeaker(Uri.parse(song.uriText), song.label, null)
        } else {
            speakerPickerReplaceIndex = null
            speakerPicker.launch(arrayOf("audio/*", "video/*"))
        }
    }

    LaunchedEffect(isSpeakerRoomMode, sourceUriText) {
        if (isSpeakerRoomMode && launchIntent?.getStringExtra("music.spatial.panel") != "audio" &&
            songAtPlayhead() != null && vm.speakerSlots.value.isEmpty() &&
            vm.loadedLayers.value.isEmpty() && !vm.isLoadingSpeakers.value &&
            !vm.isSeparating.value && !vm.isExporting.value
        ) addSpeakerFromCurrentSong()
    }

    val addBrirFilePicker = rememberLauncherForActivityResult(GetContentWithMimeTypes()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            runCatching {
                val displayName = DocumentUtils.displayName(context, uri)
                val ext = displayName.substringAfterLast('.', "wav").lowercase().takeIf { it == "wav" || it == "irs" } ?: "wav"
                val baseName = displayName.substringBeforeLast('.').trim().take(60)
                val tmpDir = File(context.cacheDir, "brir_staging").apply { mkdirs() }
                val temp = File(tmpDir, "stage_${System.currentTimeMillis()}.$ext")
                context.contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "Không thể mở tệp BRIR" }
                    temp.outputStream().use(input::copyTo)
                }
                require(temp.length() >= 44L) { "Tệp BRIR không hợp lệ" }
                withContext(Dispatchers.Main) {
                    pendingAddBrirTempFile?.delete()
                    pendingAddBrirTempFile = temp
                    pendingAddBrirExt = ext
                    if (newBrirNameInput.isBlank() && baseName.isNotEmpty()) {
                        newBrirNameInput = baseName
                    }
                    showAddBrirDialog = true
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, err.message ?: "Tệp BRIR không hợp lệ", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val importBrirLauncher = rememberLauncherForActivityResult(GetContentWithMimeTypes()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            runCatching {
                val displayName = DocumentUtils.displayName(context, uri)
                val ext = displayName.substringAfterLast('.', "wav").lowercase().takeIf { it == "wav" || it == "irs" } ?: "wav"
                val baseName = displayName.substringBeforeLast('.').trim().take(60).ifBlank { "Phòng BRIR mới" }
                val tmpDir = File(context.cacheDir, "brir_staging").apply { mkdirs() }
                val temp = File(tmpDir, "import_${System.currentTimeMillis()}.$ext")
                context.contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "Không thể mở tệp BRIR" }
                    temp.outputStream().use(input::copyTo)
                }
                try {
                    BrirRoomStore.addRoom(context, baseName, temp, ext)
                } finally {
                    temp.delete()
                }
            }.onSuccess { (created, updatedList) ->
                withContext(Dispatchers.Main) {
                    vm.setBrirRooms(updatedList)
                    updateConfig(
                        config.copy(
                            mode = SoundstageMode.BRIR_ROOM,
                            selectedBrirRoomId = created.id,
                        ),
                    )
                    Toast.makeText(context, "Đã nhập phòng ${created.name}", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, err.message ?: "Tệp BRIR không hợp lệ", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val exportBrirLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/wav"),
    ) { uri ->
        val room = pendingExportBrir
        pendingExportBrir = null
        if (uri == null || room == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            runCatching {
                val src = BrirRoomStore.resolveFile(context, room)
                    ?: error("Không tìm thấy tệp phòng BRIR")
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    src.inputStream().use { input -> input.copyTo(out) }
                } ?: error("Không thể ghi tệp BRIR")
            }.onSuccess {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Đã xuất ${room.name}", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, err.message ?: "Không thể xuất phòng BRIR", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val eqPicker = rememberLauncherForActivityResult(GetContentWithMimeTypes()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            runCatching {
                val dir = File(context.filesDir, "autoeq").apply { mkdirs() }
                val target = File(dir, "autoeq_${System.currentTimeMillis()}.txt")
                context.contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "Không thể mở tệp AutoEQ" }
                    target.outputStream().use(input::copyTo)
                }
                require(target.length() in 1L..262_144L) { "Tệp AutoEQ không hợp lệ" }
                withContext(Dispatchers.Main) {
                    config.customEqPath?.let(::File)?.delete()
                    updateConfig(
                        config.copy(
                            headphoneEqPreset = HeadphoneEqPreset.CUSTOM_AUTOEQ,
                            graphicEqEnabled = false,
                            customEqPath = target.absolutePath,
                        ),
                    )
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, err.message ?: "Tệp AutoEQ không hợp lệ", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    var showHrtfLibrary by remember { mutableStateOf(false) }
    var showStemQualityDialog by remember { mutableStateOf(false) }
    val hrtfStatus = if (isMultiMode || isSpeakerRoomMode) multiHrtfStatus else singleHrtfStatus
    var selectedHrtfLabel by remember { mutableStateOf("Mặc định") }
    var loadedHrtfLabel by remember { mutableStateOf("Mặc định") }
    LaunchedEffect(config.customSofaPath, hrtfStatus.activePath, showHrtfLibrary) {
        suspend fun label(currentPath: String?): String = when {
            currentPath == null -> "Mặc định"
            currentPath == HrtfSelection.STEAM_DEFAULT -> {
                val snap = runCatching { HrtfProfileStore(context).load() }.getOrNull()
                val selectedProfile = snap?.profiles?.firstOrNull { it.id == snap.selectedId && it.sofaId == null }
                selectedProfile?.name ?: "Steam Audio Default"
            }
            else -> {
                val entries = runCatching { HrtfLibrary(context).list() }.getOrDefault(emptyList())
                val entry = entries.firstOrNull { it.path == currentPath }
                val snap = runCatching { HrtfProfileStore(context).load() }.getOrNull()
                val selectedProfile = snap?.profiles?.firstOrNull { it.id == snap.selectedId && entry != null && it.sofaId == entry.id }
                selectedProfile?.name ?: entry?.name ?: File(currentPath).nameWithoutExtension.ifBlank { "SOFA" }
            }
        }
        selectedHrtfLabel = label(config.customSofaPath)
        loadedHrtfLabel = label(hrtfStatus.activePath)
    }
    val exportPresetLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val preset = pendingExportPreset
        pendingExportPreset = null
        if (uri == null || preset == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            runCatching {
                val json = SoundstagePresetStore.exportToJson(preset)
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                } ?: error("Không thể ghi tệp preset")
            }.onSuccess {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Đã xuất preset ${preset.name}", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, err.message ?: "Không thể xuất preset", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val importPresetLauncher = rememberLauncherForActivityResult(GetContentWithMimeTypes()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            runCatching {
                val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("Không thể đọc tệp preset")
                SoundstagePresetStore.importPreset(context, raw)
            }.onSuccess { (imported, updatedList) ->
                withContext(Dispatchers.Main) {
                    vm.setPresets(updatedList)
                    selectedPresetId = imported.id
                    updateConfig(imported.applyTo(config), preservePreset = true)
                    Toast.makeText(context, "Đã nhập preset ${imported.name}", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, err.message ?: "Tệp preset không hợp lệ", Toast.LENGTH_LONG).show()
                }
            }
        }
    }


    fun startExport() {
        if (vm.isExporting.value || vm.isSeparating.value || vm.isLoadingSpeakers.value) return
        if ((isMultiMode && !isMultiReady) || (isSpeakerRoomMode && !isSpeakerReady) || isEnvironmentMode) return
        if (!isMultiMode && !isSpeakerRoomMode && sourceUri == null) return
        player.pause()
        multiPlayer.pause()
        exportedPath = null
        vm.isExporting.value = true
        vm.exportProgress.value = 0f
        vm.exportJob = scope.launch {
            try {
                val flow = when {
                    isSpeakerReady -> exporter.exportMultiSpeakers(
                        tracks = multiPlayer.currentTracks(),
                        poses = speakerSlots.map { it.pose },
                        config = config,
                    )
                    isMultiReady -> exporter.exportMultiLayer(
                        tracks = multiPlayer.currentTracks(),
                        config = config,
                        sourceVideoUri = vm.loadedStemSource.value?.videoUriText?.let(Uri::parse),
                    )
                    else -> {
                        val uri = sourceUri ?: return@launch
                        exporter.export(uri, config, sourceHasVideo)
                    }
                }
                flow.collect { state ->
                    when (state) {
                        is SoundstageExporter.ExportState.Progress -> {
                            vm.exportProgress.value = state.fraction.coerceIn(0f, 1f)
                        }
                        is SoundstageExporter.ExportState.Success -> {
                            exportedPath = state.outputFile.absolutePath
                            vm.exportProgress.value = 1f
                        }
                    }
                }
            } catch (_: CancellationException) {
                vm.isExporting.value = false
                vm.exportProgress.value = 0f
            } catch (error: Exception) {
                vm.isExporting.value = false
                vm.exportProgress.value = 0f
                Toast.makeText(context, error.message ?: "Không thể xuất tệp", Toast.LENGTH_LONG).show()
            } finally {
                vm.isExporting.value = false
            }
        }
    }

    val activePlaying = if (useMultiPlayer) multiPlaying else exoPlaying
    val activeDurMs = if (useMultiPlayer) multiDurMs else exoDurMs
    val canPlay = when {
        isSpeakerRoomMode -> isSpeakerReady
        isMultiMode -> isMultiReady
        else -> sourceUri != null
    }
    val canExport = canPlay

    if (showHrtfLibrary) {
        HrtfProfilesDialog(
            currentPath = config.customSofaPath,
            onSelect = { path ->
                check(vm.config.value.mode != SoundstageMode.BRIR_ROOM) { "BRIR đã có HRTF đo trong phòng." }
                player.pause()
                multiPlayer.pause()
                // Release the paused multi engine (preserves PCM/positions).
                // Flush Media3 at the same position so queued old-HRTF PCM
                // cannot be heard after resuming the newly selected profile.
                multiPlayer.releaseIdleEngineForHeavyWork()
                val latest = vm.config.value
                updateConfig(latest.copy(customSofaPath = path), preservePreset = true)
                if (player.currentMediaItem != null) player.seekTo(player.currentPosition)
                showHrtfLibrary = false
            },
            onPreviewStart = {
                player.pause()
                multiPlayer.pause()
            },
            onDismiss = { showHrtfLibrary = false },
        )
    }

    val startPage = if (startInAudioControls) SpatialListeningPage.AUDIO else SpatialListeningPage.LISTEN
    var page by rememberSaveable(startPage) { mutableStateOf(startPage) }
    var showOptions by remember { mutableStateOf(false) }
    val listening = page == SpatialListeningPage.LISTEN
    val showDetails = page == SpatialListeningPage.MODE
    val busy = isSeparating || isExporting || isLoadingSpeakers
    val backFromPage = {
        when {
            activeEnvironmentPreset != null -> activeEnvironmentPreset = null
            page != startPage -> page = startPage
            else -> onNavigateBack()
        }
    }
    BackHandler(enabled = page != startPage && activeEnvironmentPreset == null, onBack = backFromPage)

    val openStems: () -> Unit = {
        player.pause()
        multiPlayer.pause()
        // Carry the explicitly selected multilayer model into the original
        // download screen. In automatic mode keep its own original defaults.
        if (config.mode == SoundstageMode.MULTI_LAYER) {
            StemModelRegistry.find(config.preferredStemModelId)?.let { chosen ->
                val settings = com.aistudio.mediatool.core.SettingsManager
                settings.setStemModeIndex(context, chosen.mode.settingsIndex)
                settings.setStemModelId(context, chosen.mode.settingsIndex, chosen.id)
            }
        }
        onOpenStem?.invoke(sourceUri, sourceName)
    }

    ToolScaffold(
        title = when (page) {
            SpatialListeningPage.LISTEN -> "Không gian 3D"
            SpatialListeningPage.AUDIO -> "Âm thanh"
            SpatialListeningPage.MODE -> "Thiết lập chế độ"
            SpatialListeningPage.EXPORT -> "Lưu âm thanh"
        },
        onNavigateBack = backFromPage,
        actions = {
            if (listening) Box {
                IconButton(onClick = { showOptions = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Tùy chọn khác")
                }
                DropdownMenu(expanded = showOptions, onDismissRequest = { showOptions = false }) {
                    DropdownMenuItem(text = { Text("Bộ chỉnh âm") }, onClick = {
                        showOptions = false
                        page = SpatialListeningPage.AUDIO
                    })
                    DropdownMenuItem(text = { Text("Thiết lập chế độ") }, onClick = {
                        showOptions = false
                        page = SpatialListeningPage.MODE
                    })
                    if (onOpenStem != null && !isMultiMode) DropdownMenuItem(
                        text = { Text("Tách nhạc") },
                        enabled = !busy,
                        onClick = { showOptions = false; openStems() },
                    )
                    DropdownMenuItem(text = { Text(if (isEnvironmentMode) "Định dạng lưu âm thanh" else "Lưu âm thanh") }, onClick = {
                        showOptions = false
                        page = SpatialListeningPage.EXPORT
                    })
                }
            }
        },
        bottomBar = {
            if (!isEnvironmentMode && (page == SpatialListeningPage.EXPORT || isExporting)) {
                StickyProcessBar(
                    label = "Lưu tệp âm thanh",
                    enabled = canExport && !isSeparating && !isLoadingSpeakers,
                    processing = isExporting,
                    progress = exportProgress,
                    phase = "Đang lưu",
                    onClick = ::startExport,
                    onCancel = {
                        exporter.cancel()
                        vm.exportJob?.cancel()
                    },
                )
            }
        },
    ) { innerPadding ->
        val listenScroll = rememberScrollState()
        val pageScroll = androidx.compose.runtime.key(page) { rememberScrollState() }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(if (listening) listenScroll else pageScroll)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (listening) {
                SpatialOptionPicker(
                    label = "Chế độ",
                    values = SoundstageMode.entries.map { it.label },
                    selectedIndex = config.mode.ordinal,
                    onSelected = { idx ->
                        val nextMode = SoundstageMode.entries[idx]
                        if (nextMode != config.mode) {
                            if (vm.isSeparating.value || vm.isLoadingSpeakers.value || vm.isExporting.value) {
                                Toast.makeText(context, "Đang xử lý, chờ hoàn tất.", Toast.LENGTH_SHORT).show()
                                return@SpatialOptionPicker
                            }
                            rememberPlaybackForModeSwitch()
                            player.pause()
                            multiPlayer.pause()
                            val nextRoomId = if (nextMode == SoundstageMode.BRIR_ROOM) {
                                config.selectedBrirRoomId
                                    ?: if (config.brirPreset == BundledBrirPreset.NONE) brirRooms.firstOrNull()?.id else null
                            } else {
                                config.selectedBrirRoomId
                            }
                            updateConfig(
                                config.copy(
                                    mode = nextMode,
                                    selectedBrirRoomId = nextRoomId,
                                ),
                                preservePreset = true,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!isEnvironmentMode) AccessibleSwitchRow(
                    label = "Bật hiệu ứng 3D",
                    checked = config.enabled,
                    onCheckedChange = { updateConfig(config.copy(enabled = it), preservePreset = true) },
                )

            }

            if (showDetails) {
                if (!isBrirActive) {
                    val hrtfButtonLabel = if (isEnvironmentMode) {
                        "HRTF: $selectedHrtfLabel"
                    } else when {
                        hrtfStatus.failed && hrtfStatus.requestedPath == config.customSofaPath ->
                            if (hrtfStatus.loaded) "HRTF: $selectedHrtfLabel (Lỗi nạp · Đang giữ $loadedHrtfLabel)" else "HRTF: $selectedHrtfLabel (Lỗi nạp)"
                        hrtfStatus.pending -> "HRTF: $selectedHrtfLabel (Đang nạp)"
                        hrtfStatus.loaded && hrtfStatus.activePath != config.customSofaPath ->
                            "HRTF: $selectedHrtfLabel (Đang dùng $loadedHrtfLabel)"
                        else -> "HRTF: $selectedHrtfLabel"
                    }
                    OutlinedButton(
                        onClick = { showHrtfLibrary = true },
                        enabled = !isSeparating && !isExporting && !isLoadingSpeakers,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(hrtfButtonLabel)
                    }
                }

                if (isMultiMode) {
                    val stemModelOptions = remember {
                        listOf<Pair<String?, String>>(null to "Tự động (ưu tiên đã tải)") +
                            StemModelRegistry.all.map { m ->
                                m.id to "${m.displayName} (${m.mode.stemCount} lớp)"
                            }
                    }
                    val selectedStemIdx = stemModelOptions
                        .indexOfFirst { it.first == config.preferredStemModelId }
                        .coerceAtLeast(0)
                    SpatialOptionPicker(
                        label = "Mô hình tách nhạc (Đa lớp)",
                        values = stemModelOptions.map { it.second },
                        selectedIndex = selectedStemIdx,
                        onSelected = { idx ->
                            updateConfig(config.copy(preferredStemModelId = stemModelOptions[idx].first), preservePreset = true)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (!isBrirActive && !isEnvironmentMode) {
                    SpatialOptionPicker(
                        label = "Chế độ vận động 3D (8D)",
                        values = SoundstageMotionMode.entries.map { it.label },
                        selectedIndex = config.motionMode.ordinal,
                        onSelected = { idx ->
                            val nextMotion = SoundstageMotionMode.entries[idx]
                            if (nextMotion == SoundstageMotionMode.HEAD_TRACKING && !headTracker.isAvailable) {
                                Toast.makeText(context, "Thiết bị không có cảm biến xoay", Toast.LENGTH_SHORT).show()
                                return@SpatialOptionPicker
                            }
                            updateConfig(config.copy(motionMode = nextMotion))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SpatialOptionPicker(
                        label = "Hiệu ứng phụ EFX",
                        values = SpatialAuxEffect.entries.map { it.label },
                        selectedIndex = config.auxEffect.ordinal,
                        onSelected = { idx ->
                            updateConfig(config.copy(auxEffect = SpatialAuxEffect.entries[idx]))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (!isEnvironmentMode) {
                    if (!isBrirActive) AccessibleSwitchRow(
                        checked = if (discreteSurround) config.surroundPreserveBass else config.preserveBass,
                        onCheckedChange = {
                            updateConfig(if (discreteSurround) config.copy(surroundPreserveBass = it)
                                else config.copy(preserveBass = it))
                        },
                        label = if (discreteSurround) "Giữ bass gốc (đa kênh)" else "Giữ Bass gốc",
                    )

                    if (!isSpeakerRoomMode) {
                        AccessibleSwitchRow(
                            checked = config.autoPlayOnSelect,
                            onCheckedChange = { updateConfig(config.copy(autoPlayOnSelect = it), preservePreset = true) },
                            label = "Tự động phát khi chọn tệp",
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            selectedPresetId = null
                            updateConfig(
                                SoundstageConfig(
                                    mode = config.mode,
                                    enabled = false,
                                    customBrirPath = config.customBrirPath,
                                    selectedBrirRoomId = config.selectedBrirRoomId,
                                    selectedEnvironmentPresetId = config.selectedEnvironmentPresetId,
                                    preferredStemModelId = config.preferredStemModelId,
                                    exportFormat = config.exportFormat,
                                    autoPlayOnSelect = config.autoPlayOnSelect,
                                    customEqPath = config.customEqPath,
                                    customSofaPath = config.customSofaPath,
                                ),
                            )
                            if (speakerSlots.isNotEmpty()) {
                                val resetSlots = speakerSlots.mapIndexed { idx, slot ->
                                    val defPreset = SpeakerPositionPreset.defaultForIndex(idx)
                                    slot.copy(positionPreset = defPreset, pose = defPreset.toPose())
                                }
                                vm.speakerSlots.value = resetSlots
                                multiPlayer.updateSpeakerPoses(resetSlots.map { it.pose })
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Đặt lại mặc định")
                    }
                }
            }

            if (page == SpatialListeningPage.EXPORT) {
                SpatialOptionPicker(
                    label = "Định dạng xuất âm thanh",
                    values = SoundstageExportFormat.entries.map { it.label },
                    selectedIndex = config.exportFormat.ordinal,
                    onSelected = { idx ->
                        updateConfig(config.copy(exportFormat = SoundstageExportFormat.entries[idx]), preservePreset = true)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // The current song is handed in by Music. Use the picker only to change it.
            if (listening && !isSpeakerRoomMode && !isEnvironmentMode) {
                OutlinedButton(
                    onClick = { mediaPicker.launch(arrayOf("audio/*", "video/*")) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(sourceName?.let { "Đổi bài: $it" } ?: "Chọn bài")
                }
            }
            if (showDetails && !isSpeakerRoomMode && !isEnvironmentMode) {
                RecentMediaQuickButton(
                    enabled = !busy,
                    onSelect = { uri, name -> applySourceMedia(uri, name) },
                )
            }

            if (!isEnvironmentMode && canPlay && (listening || (startInAudioControls && page == SpatialListeningPage.AUDIO))) {
                SpatialPlaybackCard(
                    useMultiPlayer = useMultiPlayer,
                    activePlaying = activePlaying,
                    activeDurMs = activeDurMs,
                    player = player,
                    multiPlayer = multiPlayer,
                    onTogglePlay = {
                        if (vm.isSeparating.value || vm.isLoadingSpeakers.value || vm.isExporting.value) {
                            Toast.makeText(context, "Đang xử lý âm thanh.", Toast.LENGTH_SHORT).show()
                        } else if (useMultiPlayer) {
                            resumeInRoom = !multiPlaying
                            if (multiPlaying) multiPlayer.pause() else multiPlayer.play()
                        } else {
                            resumeInRoom = !player.isPlaying
                            if (player.isPlaying) player.pause() else {
                                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
                                player.play()
                            }
                        }
                    },
                )
            }

            if (listening || (showDetails && !isEnvironmentMode)) ToolSectionCard(
                title = when {
                    isEnvironmentMode -> "Môi trường 3D"
                    isBrirActive -> "Phòng nghe"
                    isSpeakerRoomMode -> "Loa"
                    isMultiMode -> "Lớp nhạc"
                    else -> "Sân khấu"
                },
            ) {
                if (isEnvironmentMode) {
                    EnvironmentModeSection(
                        selectedPresetId = config.selectedEnvironmentPresetId,
                        listeningLayout = true,
                        onSelectedPresetIdChange = { nextId ->
                            updateConfig(
                                config.copy(selectedEnvironmentPresetId = nextId),
                                preservePreset = true,
                            )
                        },
                        onEnterEnvironment = ::enterRoom,
                    )
                } else if (isBrirActive) {
                    val activeBrirRoom = if (config.selectedBrirRoomId != null)
                        brirRooms.firstOrNull { it.id == config.selectedBrirRoomId }
                    else if (config.brirPreset == BundledBrirPreset.NONE) brirRooms.firstOrNull() else null
                    val activeBrirLabel = activeBrirRoom?.name
                        ?: if (config.selectedBrirRoomId != null) "Phòng đã chọn không còn khả dụng"
                        else if (config.brirPreset != BundledBrirPreset.NONE) config.brirPreset.label
                        else "Chưa có phòng BRIR"
                    if (listening) OutlinedButton(
                        onClick = { showBrirPickerDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Phòng đo thật (BRIR): $activeBrirLabel")
                    }
                    if (showDetails) SpatialOptionPicker(
                        label = "Cách tái tạo âm phòng",
                        values = listOf("BRIR nguyên bản (toàn dải)", "BRIR giữ bass gốc"),
                        selectedIndex = if (config.effectivePreserveBass()) 1 else 0,
                        onSelected = { idx -> updateConfig(config.copy(brirPreserveBass = idx == 1)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val selectedBrirChannels = remember(activeBrirRoom?.id, activeBrirRoom?.filePath) {
                        BrirRoomStore.getChannelCount(context, activeBrirRoom)
                    }
                    if (showDetails && selectedBrirChannels >= 14) {
                        AccessibleSwitchRow(
                            label = "Mở rộng vòm 7.1 (14 kênh cho nhạc Stereo)",
                            checked = config.brirSurroundUpmix,
                            onCheckedChange = { updateConfig(config.copy(brirSurroundUpmix = it)) },
                        )
                    }
                    if (showDetails) AccessibleValueSlider(
                        label = "Mức độ phòng (Wet/Dry)",
                        valueDescription = "${(config.brirWet * 100f).roundToInt()}%",
                        value = config.brirWet,
                        onValueChange = { updateConfig(config.copy(brirWet = it)) },
                        valueRange = 0f..1f,
                    )
                } else if ((listening && !isSpeakerRoomMode && !isMultiMode) || (showDetails && (isSpeakerRoomMode || isMultiMode))) {
                    val activePresetLabel = presets.firstOrNull { it.id == selectedPresetId }?.name ?: "Tùy chỉnh"
                    OutlinedButton(
                        onClick = { showPresetPickerDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Cấu hình nhanh (Preset): $activePresetLabel")
                    }
                }

                if (isSpeakerRoomMode) {
                    if (listening) Button(
                        onClick = ::addSpeakerFromCurrentSong,
                        enabled = !isLoadingSpeakers && speakerSlots.size < 6,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (isLoadingSpeakers) "Đang nạp loa…" else "+ Thêm loa mới (${speakerSlots.size}/6 loa)")
                    }
                    if (showDetails && speakerSlots.size < 6) {
                        RecentMediaQuickButton(
                            actionLabelPrefix = "+ Thêm bài vừa làm vào loa mới",
                            enabled = !isLoadingSpeakers,
                            onSelect = { uri, name -> addOrReplaceSpeaker(uri, name, null) },
                        )
                    }
                    if (showDetails && speakerSlots.isNotEmpty()) {
                        val spkIdx = selectedSpeakerIndex.coerceIn(0, speakerSlots.lastIndex)
                        val activeSpeaker = speakerSlots[spkIdx]
                        val pose = activeSpeaker.pose

                        SpatialOptionPicker(
                            label = "Loa đang chỉnh",
                            values = speakerSlots.mapIndexed { idx, slot ->
                                "Loa ${idx + 1} · ${slot.positionPreset.label.substringBefore(" (")} · ${slot.displayName}"
                            },
                            selectedIndex = spkIdx,
                            onSelected = { idx -> vm.selectedSpeakerIndex.value = idx },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        SpatialOptionPicker(
                            label = "Đặt vị trí nhanh",
                            values = SpeakerPositionPreset.entries.map { it.label },
                            selectedIndex = activeSpeaker.positionPreset.ordinal,
                            onSelected = { idx ->
                                val preset = SpeakerPositionPreset.entries[idx]
                                updateSelectedSpeaker { slot ->
                                    slot.copy(positionPreset = preset, pose = preset.toPose(slot.pose))
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        AccessibleValueSlider(
                            label = "Trái / Phải",
                            valueDescription = "${formatSignedDeg(pose.azimuthDeg)}",
                            value = pose.azimuthDeg,
                            onValueChange = { v -> updateSelectedSpeaker { it.copy(pose = it.pose.copy(azimuthDeg = v)) } },
                            valueRange = -180f..180f,
                        )
                        AccessibleValueSlider(
                            label = "Chiều cao",
                            valueDescription = "${formatSignedDeg(pose.elevationDeg)}",
                            value = pose.elevationDeg,
                            onValueChange = { v -> updateSelectedSpeaker { it.copy(pose = it.pose.copy(elevationDeg = v)) } },
                            valueRange = -60f..90f,
                        )
                        AccessibleValueSlider(
                            label = "Khoảng cách",
                            valueDescription = "${String.format(Locale.US, "%.1f", pose.distanceM)} m",
                            value = pose.distanceM,
                            onValueChange = { v -> updateSelectedSpeaker { it.copy(pose = it.pose.copy(distanceM = v)) } },
                            valueRange = 0.8f..5.0f,
                        )
                        AccessibleValueSlider(
                            label = "Độ rộng loa",
                            valueDescription = "${pose.widthPercent.roundToInt()}%",
                            value = pose.widthPercent,
                            onValueChange = { v -> updateSelectedSpeaker { it.copy(pose = it.pose.copy(widthPercent = v)) } },
                            valueRange = 0f..150f,
                        )
                        AccessibleValueSlider(
                            label = "Âm lượng",
                            valueDescription = "${formatSignedDb(pose.gainDb)}",
                            value = pose.gainDb,
                            onValueChange = { v -> updateSelectedSpeaker { it.copy(pose = it.pose.copy(gainDb = v)) } },
                            valueRange = -12f..6f,
                        )
                        if (config.roomPreset != AcousticRoomPreset.OFF) {
                            AccessibleValueSlider(
                                label = "Độ vang loa",
                                valueDescription = "${(pose.reverbSend * 100f).roundToInt()}%",
                                value = pose.reverbSend,
                                onValueChange = { v -> updateSelectedSpeaker { it.copy(pose = it.pose.copy(reverbSend = v)) } },
                                valueRange = 0f..1f,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AccessibleSwitchRow(
                                checked = pose.muted,
                                onCheckedChange = { v -> updateSelectedSpeaker { it.copy(pose = it.pose.copy(muted = v)) } },
                                label = "Tắt tiếng",
                                modifier = Modifier.weight(1f),
                            )
                            AccessibleSwitchRow(
                                checked = pose.solo,
                                onCheckedChange = { v -> updateSelectedSpeaker { it.copy(pose = it.pose.copy(solo = v)) } },
                                label = "Nghe riêng",
                                modifier = Modifier.weight(1f),
                            )
                        }
                        AccessibleSwitchRow(
                            checked = pose.loop,
                            onCheckedChange = { v -> updateSelectedSpeaker { it.copy(pose = it.pose.copy(loop = v)) } },
                            label = "Lặp lại đến hết bài",
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    speakerPickerReplaceIndex = spkIdx
                                    speakerPicker.launch(arrayOf("audio/*", "video/*"))
                                },
                                enabled = !isLoadingSpeakers,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Đổi tệp loa")
                            }
                            OutlinedButton(
                                onClick = {
                                    val next = speakerSlots.toMutableList().apply { removeAt(spkIdx) }
                                    reloadSpeakersIntoPlayer(next, (spkIdx - 1).coerceAtLeast(0))
                                },
                                enabled = !isLoadingSpeakers,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Xóa loa này")
                            }
                        }
                    }
                } else if (isMultiMode) {
                    if (listening && onOpenStem != null) OutlinedButton(
                        onClick = openStems,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Tách nhạc") }
                    if (listening && legacy.isNotEmpty() && !isSeparating && !isExporting) {
                        OutlinedButton(
                            onClick = { showLegacy = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Bản đã tách trước đây") }
                    }
                    if (listening && isSeparating) {
                        val sepPct = (separationProgress.coerceIn(0f, 1f) * 100f).toInt()
                        LinearProgressIndicator(
                            progress = { separationProgress.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics {
                                    liveRegion = LiveRegionMode.Polite
                                    contentDescription = "Đang tách lớp âm thanh, $sepPct phần trăm"
                                },
                        )
                        OutlinedButton(
                            onClick = {
                                vm.activeSeparator?.cancel()
                                vm.separationJob?.cancel()
                                vm.stemLoadJob?.cancel()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Hủy tách hoặc nạp lớp")
                        }
                    } else if (listening && !isMultiReady) {
                        val stemSuccess = latestStemServiceState as? SeparationState.Success
                        if (stemSuccess != null) {
                            Button(
                                onClick = { startStemLoad(stemSuccess) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Dùng kết quả vừa tách")
                            }
                        }
                        if (sourceUri != null) {
                            OutlinedButton(
                                onClick = ::startAutoSeparate,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Tách lớp từ tệp đang chọn")
                            }
                        }
                    } else if (isMultiReady) {
                        val stemName = loadedStemSource?.name ?: "Bộ lớp đã nạp"
                        val currentQuality = stemQuality
                        if (showDetails && currentQuality != null) {
                            val negPairs = currentQuality.pairs.count { (it.correlation ?: 0.0) < -0.5 }
                            val qualityTag = when {
                                negPairs > 0 -> "Cảnh báo: $negPairs cặp ngược pha"
                                currentQuality.silentTracks > 0 -> "Cảnh báo: ${currentQuality.silentTracks} lớp im lặng"
                                currentQuality.mixPeak > 1.05 -> "Đỉnh cộng ${String.format(Locale.US, "%.2f", currentQuality.mixPeak)}"
                                else -> "Đạt chuẩn"
                            }
                            OutlinedButton(
                                onClick = { showStemQualityDialog = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Bộ lớp: $stemName · $qualityTag")
                            }
                        } else {
                            Text("Bộ lớp: $stemName")
                        }
                        if (showDetails && sourceUri != null) OutlinedButton(onClick = ::startAutoSeparate, modifier = Modifier.fillMaxWidth()) {
                            Text("Tách bộ lớp mới từ tệp đang chọn")
                        }
                        val latest = latestStemServiceState as? SeparationState.Success
                        if (showDetails && latest != null) OutlinedButton(onClick = { startStemLoad(latest) }, modifier = Modifier.fillMaxWidth()) {
                            Text("Thay bằng kết quả vừa tách")
                        }
                        if (showDetails) {
                            val layerIdx = loadedLayers.indexOf(selectedLayer).coerceAtLeast(0)
                            val activeLayer = loadedLayers[layerIdx]
                            val pose = config.poseFor(activeLayer)

                            SpatialOptionPicker(
                                label = "Lớp đang chỉnh",
                                values = loadedLayers.map { it.label },
                                selectedIndex = layerIdx,
                                onSelected = { idx -> vm.selectedLayer.value = loadedLayers[idx] },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            AccessibleValueSlider(
                                label = "Độ rộng",
                                valueDescription = "${pose.widthPercent.roundToInt()}%",
                                value = pose.widthPercent,
                                onValueChange = { updateConfig(config.withLayerPose(activeLayer, pose.copy(widthPercent = it))) },
                                valueRange = 0f..150f,
                            )
                            AccessibleValueSlider(
                                label = "Chiều cao",
                                valueDescription = "${formatSignedDeg(pose.elevationDeg)}",
                                value = pose.elevationDeg,
                                onValueChange = { updateConfig(config.withLayerPose(activeLayer, pose.copy(elevationDeg = it))) },
                                valueRange = -60f..90f,
                            )
                            AccessibleValueSlider(
                                label = "Trái / Phải",
                                valueDescription = "${formatSignedDeg(pose.azimuthDeg)}",
                                value = pose.azimuthDeg,
                                onValueChange = { updateConfig(config.withLayerPose(activeLayer, pose.copy(azimuthDeg = it))) },
                                valueRange = -180f..180f,
                            )
                            AccessibleValueSlider(
                                label = "Khoảng cách",
                                valueDescription = "${String.format(Locale.US, "%.1f", pose.distanceM)} m",
                                value = pose.distanceM,
                                onValueChange = { updateConfig(config.withLayerPose(activeLayer, pose.copy(distanceM = it))) },
                                valueRange = 0.8f..5.0f,
                            )
                            AccessibleValueSlider(
                                label = "Âm lượng",
                                valueDescription = "${formatSignedDb(pose.gainDb)}",
                                value = pose.gainDb,
                                onValueChange = { updateConfig(config.withLayerPose(activeLayer, pose.copy(gainDb = it))) },
                                valueRange = -12f..6f,
                            )
                            if (config.roomPreset != AcousticRoomPreset.OFF) {
                                AccessibleValueSlider(
                                    label = "Độ vang lớp",
                                    valueDescription = "${(pose.reverbSend * 100f).roundToInt()}%",
                                    value = pose.reverbSend,
                                    onValueChange = { updateConfig(config.withLayerPose(activeLayer, pose.copy(reverbSend = it))) },
                                    valueRange = 0f..1f,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                AccessibleSwitchRow(
                                    checked = pose.muted,
                                    onCheckedChange = { updateConfig(config.withLayerPose(activeLayer, pose.copy(muted = it))) },
                                    label = "Tắt tiếng",
                                    modifier = Modifier.weight(1f),
                                )
                                AccessibleSwitchRow(
                                    checked = pose.solo,
                                    onCheckedChange = { updateConfig(config.withLayerPose(activeLayer, pose.copy(solo = it))) },
                                    label = "Nghe riêng",
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                } else if (showDetails && !isBrirActive && !isEnvironmentMode) {
                    if (discreteSurround) {
                        val layoutLabel = when(sourceChannelMask) {
                            0xFC -> "5.1 Back"
                            0x183C -> "5.1 Side"
                            0x18FC -> "7.1"
                            else -> "Đa kênh"
                        }
                        val speakers = if (sourceChannelMask == 0x18FC) 7 else 5
                        Text("Nguồn $layoutLabel ($speakers loa + LFE)",
                            style = MaterialTheme.typography.bodySmall)
                    } else AccessibleValueSlider(
                        label = "Độ rộng",
                        valueDescription = "${config.widthPercent.roundToInt()}%",
                        value = config.widthPercent,
                        onValueChange = { updateConfig(config.copy(widthPercent = it)) },
                        valueRange = 0f..150f,
                    )
                    AccessibleValueSlider(
                        label = "Chiều cao",
                        valueDescription = "${formatSignedDeg(config.elevationDeg)}",
                        value = config.elevationDeg,
                        onValueChange = { updateConfig(config.copy(elevationDeg = it)) },
                        valueRange = -60f..90f,
                    )
                    AccessibleValueSlider(
                        label = "Trái / Phải",
                        valueDescription = "${formatSignedDeg(config.azimuthDeg)}",
                        value = config.azimuthDeg,
                        onValueChange = { updateConfig(config.copy(azimuthDeg = it)) },
                        valueRange = -180f..180f,
                    )
                    AccessibleValueSlider(
                        label = "Khoảng cách",
                        valueDescription = "${String.format(Locale.US, "%.1f", config.distanceM)} m",
                        value = config.distanceM,
                        onValueChange = { updateConfig(config.copy(distanceM = it)) },
                        valueRange = 0.8f..5.0f,
                    )
                }
                if (showDetails && !isBrirActive && !isEnvironmentMode) {
                    AccessibleValueSlider(
                        label = "Độ dày nguồn âm",
                        valueDescription = "${String.format(Locale.US, "%.2f", config.sourceRadiusM)} m",
                        value = config.sourceRadiusM,
                        onValueChange = { updateConfig(config.copy(sourceRadiusM = it)) },
                        valueRange = 0f..1.5f,
                    )
                    if (config.motionMode == SoundstageMotionMode.ORBIT_360 || config.motionMode == SoundstageMotionMode.SWAY_FRONT) {
                        val cycleSec = (1f / config.motionSpeedHz.coerceAtLeast(0.02f))
                        AccessibleValueSlider(
                            label = "Tốc độ chuyển động (${config.motionMode.label})",
                            valueDescription = "${String.format(Locale.US, "%.1f", cycleSec)} giây/vòng",
                            value = config.motionSpeedHz,
                            onValueChange = { updateConfig(config.copy(motionSpeedHz = it)) },
                            valueRange = 0.02f..0.35f,
                        )
                    } else if (config.motionMode == SoundstageMotionMode.HEAD_TRACKING) {
                        OutlinedButton(
                            onClick = { headTracker.recenter() },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Căn giữa hướng đầu")
                        }
                    }
                }
            }

            if ((listening && !isEnvironmentMode) || (startInAudioControls && page == SpatialListeningPage.AUDIO)) {
                ToolSectionCard(title = "Tốc độ và cao độ") {
                    val semiRounded = config.pitchSemitones.roundToInt()
                    val semiText = if (semiRounded > 0) "+$semiRounded nửa cung" else "$semiRounded nửa cung"
                    AccessibleValueSlider(
                        label = "Cao độ",
                        valueDescription = "$semiText",
                        value = config.pitchSemitones,
                        onValueChange = { updateConfig(config.copy(pitchSemitones = it.roundToInt().toFloat())) },
                        valueRange = -12f..12f,
                        steps = 23,
                    )
                    AccessibleValueSlider(
                        label = "Tốc độ phát",
                        valueDescription = "${String.format(Locale.US, "%.2fx", config.playbackSpeed)}",
                        value = config.playbackSpeed,
                        onValueChange = { updateConfig(config.copy(playbackSpeed = it)) },
                        valueRange = 0.5f..2.0f,
                    )
                }
            }

            if (page == SpatialListeningPage.AUDIO) {
                ToolSectionCard(title = "Bộ chỉnh âm") {
                    SpatialEqControls(
                        config = config,
                        onConfig = { updateConfig(it, preservePreset = true) },
                        onChooseAutoEq = { eqPicker.launch(arrayOf("text/*", "*/*")) },
                    )
                    if (!isEnvironmentMode) {
                        AccessibleValueSlider(
                            label = "Tăng Bass",
                            valueDescription = "${formatSignedDb(config.bassBoostDb)}",
                            value = config.bassBoostDb,
                            onValueChange = { updateConfig(config.copy(bassBoostDb = it)) },
                            valueRange = -6f..9f,
                        )
                        AccessibleValueSlider(
                            label = "Độ sáng (Treble)",
                            valueDescription = "${formatSignedDb(config.trebleBoostDb)}",
                            value = config.trebleBoostDb,
                            onValueChange = { updateConfig(config.copy(trebleBoostDb = it)) },
                            valueRange = -6f..6f,
                        )
                    }
                }
            }

            if (showDetails && !isBrirActive && !isEnvironmentMode) {
                ToolSectionCard(title = "Môi trường & Phòng nghe") {
                    SpatialOptionPicker(
                        label = "Không gian",
                        values = AcousticRoomPreset.entries.map { it.label },
                        selectedIndex = config.roomPreset.ordinal,
                        onSelected = { idx ->
                            updateConfig(config.copy(roomPreset = AcousticRoomPreset.entries[idx]))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (config.roomPreset != AcousticRoomPreset.OFF) {
                        AccessibleValueSlider(
                            label = "Độ vang",
                            valueDescription = "${(config.roomWet * 100f).roundToInt()}%",
                            value = config.roomWet,
                            onValueChange = { updateConfig(config.copy(roomWet = it)) },
                            valueRange = 0f..1f,
                        )
                        AccessibleValueSlider(
                            label = "Thời gian ngân",
                            valueDescription = "${String.format(Locale.US, "%.1fx", config.reverbDecayScale)}",
                            value = config.reverbDecayScale,
                            onValueChange = { updateConfig(config.copy(reverbDecayScale = it)) },
                            valueRange = 0.4f..2.0f,
                        )
                        AccessibleValueSlider(
                            label = "Độ sáng phòng",
                            valueDescription = "${(config.reverbBrightness * 100f).roundToInt()}%",
                            value = config.reverbBrightness,
                            onValueChange = { updateConfig(config.copy(reverbBrightness = it)) },
                            valueRange = 0.2f..1.5f,
                        )
                        AccessibleValueSlider(
                            label = "Độ nổi ngoài đầu",
                            valueDescription = "${(config.externalization * 100f).roundToInt()}%",
                            value = config.externalization,
                            onValueChange = { updateConfig(config.copy(externalization = it)) },
                            valueRange = 0f..1f,
                        )
                    }
                    if (config.auxEffect != SpatialAuxEffect.OFF) {
                        AccessibleValueSlider(
                            label = "Mức ${config.auxEffect.label}",
                            valueDescription = "${(config.auxEffectMix * 100f).roundToInt()}%",
                            value = config.auxEffectMix,
                            onValueChange = { updateConfig(config.copy(auxEffectMix = it)) },
                            valueRange = 0f..0.8f,
                        )
                    }
                }
            }

            val output = if (isEnvironmentMode) exportedRoom else exportedFile?.absolutePath
            if ((listening || page == SpatialListeningPage.EXPORT) && output != null && onPlayExport != null) {
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        player.pause()
                        multiPlayer.pause()
                        SoundstagePreferences.save(context, vm.config.value)
                        onPlayExport(output)
                    },
                ) { Text("Phát bản đã xuất trong Nghe nhạc") }
            }
            if (page == SpatialListeningPage.EXPORT && !isEnvironmentMode && exportedFile != null) {
                ToolSectionCard(title = "Kết quả") {
                    ResultFileActions(file = exportedFile)
                    if (onAnalyze != null) OutlinedButton(
                        onClick = { player.pause(); multiPlayer.pause(); onAnalyze(Uri.fromFile(exportedFile)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Phân tích âm thanh 3D đã xuất") }
                }
            }
        }
    }

    activeEnvironmentPreset?.let { envPreset ->
        val resolvedEq = remember(config.headphoneEqPreset, config.customEqPath, config.graphicEqEnabled,
            config.graphicEqGainsDb, config.bassBoostDb, config.trebleBoostDb) { config.resolveHeadphoneEq() }
        InteractiveEnvironmentOverlay(
            preset = envPreset,
            song = roomInput,
            onSongChosen = { uri, name ->
                if (roomInput == null || sourceUriText == roomInput?.uriText) applySourceMedia(uri, name)
            },
            eqForPreset = { next ->
                config.copy(headphoneEqPreset = next, graphicEqEnabled = false).resolveHeadphoneEq()
            },
            onSongPosition = { source, position, playing ->
                if (source == sourceUriText) {
                    resumeInRoom = playing
                    if (vm.lastPreparedUriText == source) player.seekTo(position) else pendingPosition = position
                }
            },
            onExportReady = { exportedRoom = it },
            sofaHrtfPath = config.customSofaPath,
            hrtfLabel = selectedHrtfLabel,
            headphoneEq = resolvedEq,
            headphoneEqPreset = config.headphoneEqPreset,
            customEqPath = config.customEqPath,
            exportFormat = config.exportFormat,
            onSofaHrtfChanged = { nextSofa ->
                updateConfig(config.copy(customSofaPath = nextSofa), preservePreset = true)
            },
            onHeadphoneEqPresetChanged = { nextEq ->
                updateConfig(config.copy(headphoneEqPreset = nextEq, graphicEqEnabled = false), preservePreset = true)
            },
            onClose = {
                activeEnvironmentPreset = null
                roomInput = null
            },
        )
    }

    if (showStemQualityDialog) {
        stemQuality?.let { quality ->
            val sr = quality.sampleRate.toDouble().coerceAtLeast(8_000.0)
            val spreadMs = quality.durationSpreadFrames * 1_000.0 / sr
            fun number(value: Double) = String.format(Locale.US, "%.2f", value)
            val detailSummary = buildString {
                appendLine("Tần số mẫu: ${quality.sampleRate} Hz · Chênh độ dài: ${number(spreadMs)} ms · Đỉnh cộng: ${number(quality.mixPeak)}")
                if (quality.silentTracks > 0) appendLine("Có ${quality.silentTracks} lớp gần như im lặng.")
                quality.tracks.forEachIndexed { index, track ->
                    val label = loadedLayers.getOrNull(index)?.label ?: "Lớp ${index + 1}"
                    appendLine("$label: ${number(track.frames / sr)} giây · RMS ${number(track.rms)} · Tương quan L/R ${track.stereoCorrelation?.let(::number) ?: "N/A"}")
                }
                quality.pairs.filter { (it.correlation ?: 0.0) < -0.5 }.forEach { pair ->
                    val first = loadedLayers.getOrNull(pair.first)?.label ?: "Lớp ${pair.first + 1}"
                    val second = loadedLayers.getOrNull(pair.second)?.label ?: "Lớp ${pair.second + 1}"
                    appendLine("$first / $second: tương quan âm mạnh (${number(pair.correlation!!)}).")
                }
                val reconstruction = quality.reconstruction
                if (reconstruction != null) {
                    appendLine("So với tệp gốc: sai số RMS ${reconstruction.relativeRmsError?.let { number(it * 100) + "%" } ?: "N/A"} · tương quan ${reconstruction.correlation?.let(::number) ?: "N/A"} · chênh mức ${reconstruction.gainDeltaDb?.let { number(it) + " dB" } ?: "N/A"}.")
                    append("Độ trễ tổng: ${quality.stableLagFrames?.let { number(it * 1_000.0 / sr) + " ms" } ?: "chưa xác định"} · Tệp gốc: ${number(reconstruction.frames / sr)} giây.")
                } else {
                    append(quality.referenceUnavailable ?: "Chưa đối chiếu được tệp gốc.")
                }
            }.trimEnd()
            AlertDialog(
                onDismissRequest = { showStemQualityDialog = false },
                title = { Text("Chi tiết bộ lớp") },
                text = {
                    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        Text(detailSummary, style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showStemQualityDialog = false }) { Text("Đóng") }
                },
            )
        } ?: run { showStemQualityDialog = false }
    }

    if (showPresetPickerDialog) {
        AlertDialog(
            onDismissRequest = { showPresetPickerDialog = false },
            title = { Text("Chọn Preset") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    presets.forEach { preset ->
                        val isSelected = preset.id == selectedPresetId
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { selected = isSelected }
                                .combinedClickable(
                                    onClickLabel = "Áp dụng preset ${preset.name}",
                                    onLongClickLabel = "Tùy chọn đổi tên, xóa, xuất, nhập cho ${preset.name}",
                                    onClick = {
                                        selectedPresetId = preset.id
                                        updateConfig(preset.applyTo(config), preservePreset = true)
                                        showPresetPickerDialog = false
                                    },
                                    onLongClick = {
                                        actionTargetPreset = preset
                                    },
                                ),
                        ) {
                            Text(
                                text = preset.name,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            )
                        }
                    }
                    if (presets.isEmpty()) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val restored = withContext(Dispatchers.IO) { SoundstagePresetStore.restoreDefaults(context) }
                                    vm.setPresets(restored)
                                    Toast.makeText(context, "Đã khôi phục Preset mặc định", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Khôi phục danh sách mặc định")
                        }
                    }
                    FilledTonalButton(
                        onClick = {
                            newPresetNameInput = ""
                            showAddPresetDialog = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("+ Thêm mới")
                    }
                    OutlinedButton(
                        onClick = {
                            showPresetPickerDialog = false
                            importPresetLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Nhập Preset từ tệp (.json)")
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showPresetPickerDialog = false }) {
                    Text("Đóng")
                }
            },
        )
    }

    if (showAddPresetDialog) {
        AlertDialog(
            onDismissRequest = { showAddPresetDialog = false },
            title = { Text("Thêm Preset mới") },
            text = {
                OutlinedTextField(
                    value = newPresetNameInput,
                    onValueChange = { newPresetNameInput = it },
                    label = { Text("Tên Preset") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Nhập tên Preset mới" },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val nameSnapshot = newPresetNameInput
                        val cfgSnapshot = config
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    SoundstagePresetStore.addPreset(context, nameSnapshot, cfgSnapshot)
                                }
                            }
                                .onSuccess { (created, updatedList) ->
                                    vm.setPresets(updatedList)
                                    selectedPresetId = created.id
                                    showAddPresetDialog = false
                                    showPresetPickerDialog = false
                                    Toast.makeText(context, "Đã lưu preset ${created.name}", Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Tên không hợp lệ", Toast.LENGTH_SHORT).show()
                                }
                        }
                    },
                ) {
                    Text("OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddPresetDialog = false }) {
                    Text("Hủy")
                }
            },
        )
    }

    actionTargetPreset?.let { target ->
        AlertDialog(
            onDismissRequest = { actionTargetPreset = null },
            title = { Text(target.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            actionTargetPreset = null
                            renameTargetPreset = target
                            renamePresetInput = target.name
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Đổi tên")
                    }
                    OutlinedButton(
                        onClick = {
                            actionTargetPreset = null
                            confirmDeletePreset = target
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Xóa")
                    }
                    OutlinedButton(
                        onClick = {
                            actionTargetPreset = null
                            pendingExportPreset = target
                            val safeName = target.name.replace(Regex("[^\\p{L}\\p{N}_-]+"), "_").trim('_').ifBlank { "preset_3d" }
                            exportPresetLauncher.launch("$safeName.json")
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Xuất")
                    }
                    OutlinedButton(
                        onClick = {
                            actionTargetPreset = null
                            showPresetPickerDialog = false
                            importPresetLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Nhập")
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { actionTargetPreset = null }) {
                    Text("Hủy")
                }
            },
        )
    }

    renameTargetPreset?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTargetPreset = null },
            title = { Text("Đổi tên Preset") },
            text = {
                OutlinedTextField(
                    value = renamePresetInput,
                    onValueChange = { renamePresetInput = it },
                    label = { Text("Tên mới") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Nhập tên mới" },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val nameSnapshot = renamePresetInput
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    SoundstagePresetStore.renamePreset(context, target.id, nameSnapshot)
                                }
                            }
                                .onSuccess { updatedList ->
                                    vm.setPresets(updatedList)
                                    renameTargetPreset = null
                                    Toast.makeText(context, "Đã đổi tên preset", Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Tên không hợp lệ", Toast.LENGTH_SHORT).show()
                                }
                        }
                    },
                ) {
                    Text("OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTargetPreset = null }) {
                    Text("Hủy")
                }
            },
        )
    }

    if (showBrirPickerDialog) {
        AlertDialog(
            onDismissRequest = { showBrirPickerDialog = false },
            title = { Text("Chọn phòng đo thật (BRIR)") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val effectiveRoomId = config.selectedBrirRoomId
                        ?: if (config.brirPreset == BundledBrirPreset.NONE) brirRooms.firstOrNull()?.id
                        else brirRooms.firstOrNull { it.assetFileName != null && it.assetFileName == config.brirPreset.assetFileName }?.id
                    brirRooms.forEach { room ->
                        val isSelected = room.id == effectiveRoomId
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { selected = isSelected }
                                .combinedClickable(
                                    onClickLabel = "Chọn phòng BRIR ${room.name}",
                                    onLongClickLabel = "Tùy chọn đổi tên, xóa, xuất, nhập cho ${room.name}",
                                    onClick = {
                                        updateConfig(
                                            config.copy(
                                                mode = SoundstageMode.BRIR_ROOM,
                                                selectedBrirRoomId = room.id,
                                            ),
                                        )
                                        showBrirPickerDialog = false
                                    },
                                    onLongClick = {
                                        actionTargetBrir = room
                                    },
                                ),
                        ) {
                            Text(
                                text = room.name,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            )
                        }
                    }
                    if (brirRooms.isEmpty()) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val restored = withContext(Dispatchers.IO) { BrirRoomStore.restoreDefaults(context) }
                                    vm.setBrirRooms(restored)
                                    updateConfig(config.copy(selectedBrirRoomId = restored.firstOrNull()?.id))
                                    Toast.makeText(context, "Đã khôi phục BRIR mặc định.", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Khôi phục danh sách mặc định")
                        }
                    }
                    FilledTonalButton(
                        onClick = {
                            newBrirNameInput = ""
                            pendingAddBrirTempFile?.delete()
                            pendingAddBrirTempFile = null
                            showAddBrirDialog = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("+ Thêm mới")
                    }
                    OutlinedButton(
                        onClick = {
                            showBrirPickerDialog = false
                            importBrirLauncher.launch(arrayOf("audio/*", "*/*"))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Nhập phòng BRIR (.wav/.irs)")
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showBrirPickerDialog = false }) {
                    Text("Đóng")
                }
            },
        )
    }

    if (showAddBrirDialog) {
        AlertDialog(
            onDismissRequest = {
                pendingAddBrirTempFile?.delete()
                pendingAddBrirTempFile = null
                showAddBrirDialog = false
            },
            title = { Text("Thêm phòng BRIR mới") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newBrirNameInput,
                        onValueChange = { newBrirNameInput = it },
                        label = { Text("Tên phòng BRIR") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        onClick = { addBrirFilePicker.launch(arrayOf("audio/*", "*/*")) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (pendingAddBrirTempFile == null) {
                                "Chọn tệp BRIR (.wav/.irs — hỗ trợ 2/4/14/16 kênh)"
                            } else {
                                "Đã chọn tệp (.$pendingAddBrirExt) · Chạm để đổi"
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val temp = pendingAddBrirTempFile
                        if (temp == null || !temp.isFile) {
                            Toast.makeText(context, "Vui lòng chọn tệp BRIR (.wav/.irs)", Toast.LENGTH_SHORT).show()
                            return@TextButton
                        }
                        val nameSnapshot = newBrirNameInput
                        val extSnapshot = pendingAddBrirExt
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    BrirRoomStore.addRoom(context, nameSnapshot, temp, extSnapshot)
                                }
                            }
                                .onSuccess { (created, updatedList) ->
                                    temp.delete()
                                    pendingAddBrirTempFile = null
                                    vm.setBrirRooms(updatedList)
                                    updateConfig(
                                        config.copy(
                                            mode = SoundstageMode.BRIR_ROOM,
                                            selectedBrirRoomId = created.id,
                                        ),
                                    )
                                    showAddBrirDialog = false
                                    showBrirPickerDialog = false
                                    Toast.makeText(context, "Đã thêm phòng ${created.name}", Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Không thể thêm phòng BRIR", Toast.LENGTH_SHORT).show()
                                }
                        }
                    },
                ) {
                    Text("OK")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingAddBrirTempFile?.delete()
                        pendingAddBrirTempFile = null
                        showAddBrirDialog = false
                    },
                ) {
                    Text("Hủy")
                }
            },
        )
    }

    actionTargetBrir?.let { target ->
        AlertDialog(
            onDismissRequest = { actionTargetBrir = null },
            title = { Text(target.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            actionTargetBrir = null
                            renameTargetBrir = target
                            renameBrirInput = target.name
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Đổi tên")
                    }
                    OutlinedButton(
                        onClick = {
                            actionTargetBrir = null
                            confirmDeleteBrir = target
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Xóa")
                    }
                    OutlinedButton(
                        onClick = {
                            actionTargetBrir = null
                            pendingExportBrir = target
                            val safeName = target.name.replace(Regex("[^\\p{L}\\p{N}_-]+"), "_").trim('_').ifBlank { "phong_brir" }
                            val ext = BrirRoomStore.exportExtension(target)
                            exportBrirLauncher.launch("$safeName.$ext")
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Xuất")
                    }
                    OutlinedButton(
                        onClick = {
                            actionTargetBrir = null
                            showBrirPickerDialog = false
                            importBrirLauncher.launch(arrayOf("audio/*", "*/*"))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Nhập")
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { actionTargetBrir = null }) {
                    Text("Hủy")
                }
            },
        )
    }

    renameTargetBrir?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTargetBrir = null },
            title = { Text("Đổi tên phòng BRIR") },
            text = {
                OutlinedTextField(
                    value = renameBrirInput,
                    onValueChange = { renameBrirInput = it },
                    label = { Text("Tên mới") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Nhập tên mới" },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val nameSnapshot = renameBrirInput
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    BrirRoomStore.renameRoom(context, target.id, nameSnapshot)
                                }
                            }
                                .onSuccess { updatedList ->
                                    vm.setBrirRooms(updatedList)
                                    renameTargetBrir = null
                                    Toast.makeText(context, "Đã đổi tên phòng BRIR", Toast.LENGTH_SHORT).show()
                                }
                                .onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Tên không hợp lệ", Toast.LENGTH_SHORT).show()
                                }
                        }
                    },
                ) {
                    Text("OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTargetBrir = null }) {
                    Text("Hủy")
                }
            },
        )
    }

    confirmDeletePreset?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDeletePreset = null },
            title = { Text("Xác nhận xóa Preset") },
            text = { Text("Bạn có chắc muốn xóa preset \"${target.name}\" không?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeletePreset = null
                        scope.launch {
                            val updated = withContext(Dispatchers.IO) {
                                SoundstagePresetStore.deletePreset(context, target.id)
                            }
                            vm.setPresets(updated)
                            if (selectedPresetId == target.id) selectedPresetId = null
                            Toast.makeText(context, "Đã xóa ${target.name}", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("Xóa")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeletePreset = null }) {
                    Text("Hủy")
                }
            },
        )
    }

    confirmDeleteBrir?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDeleteBrir = null },
            title = { Text("Xác nhận xóa phòng BRIR") },
            text = { Text("Bạn có chắc muốn xóa phòng \"${target.name}\" không?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteBrir = null
                        scope.launch {
                            val updated = withContext(Dispatchers.IO) {
                                BrirRoomStore.deleteRoom(context, target.id)
                            }
                            vm.setBrirRooms(updated)
                            if (config.selectedBrirRoomId == target.id) {
                                updateConfig(config.copy(selectedBrirRoomId = updated.firstOrNull()?.id))
                            }
                            Toast.makeText(context, "Đã xóa ${target.name}", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("Xóa")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteBrir = null }) {
                    Text("Hủy")
                }
            },
        )
    }
}

private enum class SpatialListeningPage { LISTEN, AUDIO, MODE, EXPORT }

/** The controls are buttons, not read-only edit boxes. */
@Composable
private fun SpatialOptionPicker(
    label: String,
    values: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val current = values.getOrElse(selectedIndex) { "" }
    Box(modifier) {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("$label: $current", modifier = Modifier.weight(1f))
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            values.forEachIndexed { index, value ->
                DropdownMenuItem(
                    text = { Text(value) },
                    modifier = Modifier.semantics { selected = index == selectedIndex },
                    onClick = {
                        expanded = false
                        onSelected(index)
                    },
                )
            }
        }
    }
}

@Composable
internal fun SpatialEqControls(
    config: SoundstageConfig,
    onConfig: (SoundstageConfig) -> Unit,
    onChooseAutoEq: () -> Unit,
) {
    val profiles = HeadphoneEqPreset.entries
    SpatialOptionPicker(
        label = "Cấu hình EQ",
        values = profiles.map { it.label } + "Tùy chỉnh 10 băng",
        selectedIndex = if (config.graphicEqEnabled) profiles.size else config.headphoneEqPreset.ordinal,
        onSelected = { index ->
            if (index == profiles.size) {
                onConfig(config.copy(graphicEqEnabled = true))
            } else {
                val selected = profiles[index]
                if (selected == HeadphoneEqPreset.CUSTOM_AUTOEQ && config.customEqPath == null) {
                    onChooseAutoEq()
                } else {
                    onConfig(config.copy(headphoneEqPreset = selected, graphicEqEnabled = false))
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
    if (!config.graphicEqEnabled && config.headphoneEqPreset == HeadphoneEqPreset.CUSTOM_AUTOEQ) {
        OutlinedButton(onClick = onChooseAutoEq, modifier = Modifier.fillMaxWidth()) {
            Text("Đổi tệp AutoEQ")
        }
    }

    GraphicEqualizer.centerHz.forEachIndexed { index, hz ->
        val gain = config.graphicEqGainsDb.getOrElse(index) { 0f }
        val frequency = when {
            hz >= 1000f -> "${(hz / 1000f).roundToInt()} kHz"
            hz == 31.5f -> "31,5 Hz"
            else -> "${hz.roundToInt()} Hz"
        }
        AccessibleValueSlider(
            label = frequency,
            valueDescription = formatSignedDb(gain),
            value = gain,
            valueRange = GraphicEqualizer.gainRange,
            steps = ((GraphicEqualizer.gainRange.endInclusive - GraphicEqualizer.gainRange.start) /
                GraphicEqualizer.stepDb).roundToInt() - 1,
            onValueChange = { value ->
                val values = GraphicEqualizer.flat.mapIndexed { i, default ->
                    if (i == index) value.roundToInt().toFloat()
                    else config.graphicEqGainsDb.getOrElse(i) { default }
                }
                onConfig(config.copy(graphicEqEnabled = true, graphicEqGainsDb = values))
            },
        )
    }
    if (config.graphicEqEnabled && config.graphicEqGainsDb.any { it != 0f }) {
        TextButton(onClick = { onConfig(config.copy(graphicEqGainsDb = GraphicEqualizer.flat)) }) {
            Text("Đặt EQ về phẳng")
        }
    }
}

@Composable
private fun SpatialPlaybackCard(
    useMultiPlayer: Boolean,
    activePlaying: Boolean,
    activeDurMs: Long,
    player: ExoPlayer,
    multiPlayer: MultiLayerAudioPlayer,
    onTogglePlay: () -> Unit,
) {
    val multiPosMs by multiPlayer.positionMs.collectAsStateWithLifecycle()
    var exoPosMs by remember(player) { mutableLongStateOf(player.currentPosition.coerceAtLeast(0L)) }
    var isSeeking by remember { mutableStateOf(false) }
    var seekDragMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(activePlaying, useMultiPlayer) {
        if (!useMultiPlayer) {
            exoPosMs = player.currentPosition.coerceAtLeast(0L)
            while (activePlaying) {
                if (!isSeeking) {
                    exoPosMs = player.currentPosition.coerceAtLeast(0L)
                }
                delay(200L)
            }
        }
    }

    val livePosMs = if (useMultiPlayer) multiPosMs else exoPosMs
    val displayPosMs = if (isSeeking) seekDragMs else livePosMs

    ToolSectionCard(title = "Nghe trực tiếp") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onTogglePlay) {
                    Icon(
                        imageVector = if (activePlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (activePlaying) "Tạm dừng" else "Phát",
                    )
                }
                Text(
                    text = "${formatTimeMs(displayPosMs)} / ${formatTimeMs(activeDurMs)}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.clearAndSetSemantics { },
                )
            }
        }
        Slider(
            value = if (activeDurMs > 0L) displayPosMs.toFloat().coerceIn(0f, activeDurMs.toFloat()) else 0f,
            onValueChange = { target ->
                isSeeking = true
                seekDragMs = target.toLong()
            },
            onValueChangeFinished = {
                val target = seekDragMs
                isSeeking = false
                if (useMultiPlayer) {
                    multiPlayer.seekTo(target)
                } else {
                    exoPosMs = target
                    player.seekTo(target)
                }
            },
            valueRange = 0f..(activeDurMs.coerceAtLeast(1L).toFloat()),
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = "Vị trí phát"
                stateDescription = "${formatTimeMs(displayPosMs)} trên ${formatTimeMs(activeDurMs)}"
            },
        )
    }
}

private fun formatSignedDeg(deg: Float): String {
    val rounded = deg.roundToInt()
    return if (rounded > 0) "+${rounded}°" else "${rounded}°"
}

private fun formatSignedDb(db: Float): String {
    val rounded = (db * 2f).roundToInt() / 2f
    return if (rounded > 0f) String.format(Locale.US, "+%.1f dB", rounded)
    else String.format(Locale.US, "%.1f dB", rounded)
}

private fun formatTimeMs(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}
