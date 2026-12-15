package com.aistudio.mediatool.ui.screens

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aistudio.mediatool.core.spatial.GraphicEqualizer
import com.aistudio.mediatool.core.spatial.HeadphoneEqParser
import com.aistudio.mediatool.core.spatial.HeadphoneEqPreset
import com.aistudio.mediatool.core.spatial.MUSIC_EQ_GRAPHIC
import com.aistudio.mediatool.core.spatial.MUSIC_EQ_LAST_PROFILE
import com.aistudio.mediatool.core.spatial.MUSIC_EQ_UI_PREFS
import com.aistudio.mediatool.core.spatial.SoundstageConfig
import com.aistudio.mediatool.core.spatial.musicEqProfile
import com.aistudio.mediatool.core.spatial.withMusicEqProfile
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class MusicSettingsPanel(val title: String) {
    SPATIAL("Không gian 3D"),
    LEGACY_AUDIO("Âm thanh"),
    EQUALIZER("Bộ chỉnh âm"),
    SPEED_PITCH("Tốc độ và cao độ"),
    BASS_TREBLE("Âm trầm và âm cao");

    companion object {
        fun from(value: String?) = when (value) {
            "audio" -> LEGACY_AUDIO
            "eq" -> EQUALIZER
            "speed_pitch" -> SPEED_PITCH
            "bass_treble" -> BASS_TREBLE
            else -> SPATIAL
        }
    }
}

@Composable
internal fun MusicSpeedPitchSettings(config: SoundstageConfig, update: UpdateMusicConfig) {
    val speed = String.format(Locale.US, "%.2f", config.playbackSpeed).replace('.', ',')
    CompactMusicSlider("Tốc độ", config.playbackSpeed, 0.5f..2f, "lần", visible = "${speed}×", spoken = "$speed lần") { v ->
        update { it.copy(playbackSpeed = v) }
    }
    CompactMusicSlider("Cao độ", config.pitchSemitones, -12f..12f, "nửa cung", 23) { v ->
        update { it.copy(pitchSemitones = v.roundToInt().toFloat()) }
    }
}

@Composable
internal fun MusicBassTrebleSettings(config: SoundstageConfig, update: UpdateMusicConfig) {
    CompactMusicSlider("Âm trầm", config.bassBoostDb, -6f..9f, "dB") { v -> update { it.copy(bassBoostDb = v) } }
    CompactMusicSlider("Âm cao", config.trebleBoostDb, -6f..6f, "dB") { v -> update { it.copy(trebleBoostDb = v) } }
}

@Composable
internal fun MusicEqualizerSettings(config: SoundstageConfig, update: UpdateMusicConfig) {
    val context = LocalContext.current
    val preference = remember(context) { context.getSharedPreferences(MUSIC_EQ_UI_PREFS, Context.MODE_PRIVATE) }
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
                        check(HeadphoneEqParser.parse(bytes.toString(Charsets.UTF_8)).bands.isNotEmpty())
                        target.writeBytes(bytes)
                        target.absolutePath
                    } catch (error: Exception) {
                        target.delete()
                        throw error
                    }
                }.getOrNull()
            }
            if (newPath == null) importError = true else update { current ->
                val chosen = current.copy(customEqPath = newPath)
                if (current.musicEqProfile() == null) chosen
                else chosen.withMusicEqProfile(HeadphoneEqPreset.CUSTOM_AUTOEQ.name)
            }
        }
    }
    val profile = config.musicEqProfile()
    CompactMusicSwitch("Bật bộ chỉnh âm", profile != null) { enabled ->
        importError = false
        if (!enabled) {
            profile?.let { preference.edit().putString(MUSIC_EQ_LAST_PROFILE, it).apply() }
            update { it.withMusicEqProfile(null) }
        } else {
            val previous = preference.getString(MUSIC_EQ_LAST_PROFILE, null) ?: MUSIC_EQ_GRAPHIC
            update { it.withMusicEqProfile(previous) }
        }
    }
    if (profile == null) return

    val presets = HeadphoneEqPreset.entries.filter { it != HeadphoneEqPreset.OFF }
    val selected = when {
        profile != MUSIC_EQ_GRAPHIC -> presets.indexOfFirst { it.name == profile } + 2
        config.graphicEqGainsDb == GraphicEqualizer.flat -> 1
        else -> 0
    }
    MusicChoice("Cấu hình", listOf("Tùy chỉnh", "Phẳng") + presets.map { it.label } + "Đổi tệp AutoEQ", selected) { index ->
        val preset = presets.getOrNull(index - 2)
        val needsFile = index == presets.size + 2 ||
            (preset == HeadphoneEqPreset.CUSTOM_AUTOEQ && config.customEqPath.isNullOrBlank())
        if (needsFile) {
            runCatching { picker.launch(arrayOf("text/*", "*/*")) }.onFailure { importError = true }
        } else {
            importError = false
            update {
                when (index) {
                    0 -> it.withMusicEqProfile(MUSIC_EQ_GRAPHIC)
                    1 -> it.withMusicEqProfile(MUSIC_EQ_GRAPHIC).copy(graphicEqGainsDb = GraphicEqualizer.flat)
                    else -> it.withMusicEqProfile(preset?.name ?: MUSIC_EQ_GRAPHIC)
                }
            }
        }
    }
    if (importError) Text("Không đọc được tệp AutoEQ.")
    GraphicEqualizer.centerHz.forEachIndexed { index, hz ->
        val label = when {
            hz >= 1000f -> "${(hz / 1000f).roundToInt()} kHz"
            hz == 31.5f -> "31,5 Hz"
            else -> "${hz.roundToInt()} Hz"
        }
        val gain = config.graphicEqGainsDb.getOrElse(index) { 0f }
        val db = (if (gain > 0) "+" else "") + gain.roundToInt() + " dB"
        CompactMusicSlider(label, gain, GraphicEqualizer.gainRange, "dB", 23, visible = db, spoken = db) { v ->
            update { current ->
                current.withMusicEqProfile(MUSIC_EQ_GRAPHIC).copy(graphicEqGainsDb =
                    GraphicEqualizer.centerHz.indices.map { i ->
                        if (i == index) v.roundToInt().toFloat() else current.graphicEqGainsDb.getOrElse(i) { 0f }
                    })
            }
        }
    }
}

/** Text shares the slider row visually; only the Slider is exposed to the screen reader. */
@Composable
internal fun CompactMusicSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    unit: String,
    steps: Int = 0,
    visible: String? = null,
    spoken: String? = null,
    onUpdate: (Float) -> Unit,
) {
    val number = if (unit == "mét") String.format(Locale.US, "%.1f", value).replace('.', ',') else value.roundToInt().toString()
    val display = visible ?: when (unit) {
        "phần trăm" -> "$number%"
        "độ" -> "$number°"
        "mét" -> "$number m"
        "nửa cung" -> number
        else -> "$number $unit"
    }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, Modifier.width(92.dp).clearAndSetSemantics { }, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Slider(
            value = value,
            onValueChange = onUpdate,
            valueRange = range,
            steps = steps,
            modifier = Modifier.weight(1f).semantics {
                contentDescription = label
                stateDescription = spoken ?: "$number $unit"
            },
        )
        Text(display, Modifier.width(54.dp).clearAndSetSemantics { }, maxLines = 1,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun CompactMusicSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .semantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f).clearAndSetSemantics { })
        Switch(checked = checked, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics { })
    }
}
