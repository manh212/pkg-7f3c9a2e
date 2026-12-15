package com.ngocnhi.meridianmusic

import android.content.Context
import android.os.Build
import com.aistudio.mediatool.core.ml.StemModelRegistry
import com.aistudio.mediatool.core.spatial.*
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

object MmOriginalSpatial {
    private val importRunning = AtomicBoolean(false)

    @Synchronized @JvmStatic fun initialize(context: Context) {
        val app = context.applicationContext
        com.aistudio.mediatool.core.diagnostics.DiagnosticLogger.initialize(app)
        val target = app.getSharedPreferences("soundstage_3d_prefs", Context.MODE_PRIVATE)
        val old = app.getSharedPreferences("meridian_music", Context.MODE_PRIVATE)
        // Determine freshness before removing obsolete keys: don't run the old
        // migration for an existing Soundstage on an upgrade.
        if (target.all.isEmpty()) SoundstagePreferences.save(app, initialConfig(old.all))
        if (target.contains("playback_speed") || target.contains("pitch_semitones")) {
            target.edit().remove("playback_speed").remove("pitch_semitones").apply()
        }
        if (old.contains("speed") || old.contains("pitch")) {
            old.edit().remove("speed").remove("pitch").apply()
        }
        if (Build.VERSION.SDK_INT < 26 || !importRunning.compareAndSet(false, true)) return
        val root = app.filesDir
        val spec = StemModelRegistry.demucsFourStem.modelSpec
        val source = File(root, "meridian_music_models/" + spec.fileName)
        val destination = File(root, "models/" + spec.fileName)
        if (!source.isFile || destination.exists()) {
            importRunning.set(false)
            return
        }
        Thread({
            try {
                copyVerified(source, destination, spec.expectedBytes, spec.sha256)
            } catch (_: IOException) {
            } catch (_: SecurityException) {
            } catch (_: UnsupportedOperationException) {
            } finally { importRunning.set(false) }
        }, "SpatialModelImport").start()
    }

    @androidx.annotation.RequiresApi(26)
    internal fun copyVerified(source: File, target: File, bytes: Long, hash: String): Boolean {
        if (!source.isFile || source.length() != bytes || target.exists()) return false
        return importVerified(target, bytes, hash) { source.inputStream() }
    }

    /** Only a complete, digest-matched checkpoint may become visible under its registry name. */
    @androidx.annotation.RequiresApi(26)
    internal fun importVerified(
        target: File, bytes: Long, hash: String, open: () -> java.io.InputStream?,
    ): Boolean {
        if (target.exists()) return false
        val parent = target.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs()) return false
        if (parent.usableSpace < bytes + 64L * 1024 * 1024) return false
        val temp = File.createTempFile("verified-stem-", ".tmp", parent)
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            (open() ?: return false).buffered().use { input ->
                temp.outputStream().use { out ->
                    val buf = ByteArray(128 * 1024)
                    var count = 0L
                    while (true) {
                        if (Thread.interrupted()) throw java.io.InterruptedIOException()
                        val n = input.read(buf)
                        if (n < 0) break
                        count += n
                        if (count > bytes) return false
                        sha.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                    if (count != bytes) return false
                    out.fd.sync()
                }
            }
            if (sha.digest().joinToString("") { "%02x".format(it) } != hash) return false
            java.nio.file.Files.createLink(target.toPath(), temp.toPath())
            return true
        } finally { temp.delete() }
    }

    internal fun initialConfig(old: Map<String, *>): SoundstageConfig {
        fun number(key: String, fallback: Float): Float =
            (old[key] as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: fallback
        fun text(key: String) = (old[key] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val room = when (old["sp_room"]) {
            0 -> AcousticRoomPreset.OFF
            2 -> AcousticRoomPreset.LIVING_ROOM
            3 -> AcousticRoomPreset.CONCERT_HALL
            else -> AcousticRoomPreset.STUDIO
        }
        val brir = when (old["sp_brir"]) {
            1 -> BundledBrirPreset.WDR_CONTROL_ROOM
            2 -> BundledBrirPreset.BINAURAL_LISTENING_ROOM
            3 -> BundledBrirPreset.KU100_STUDIO
            4 -> BundledBrirPreset.FABIAN_STUDIO
            5 -> BundledBrirPreset.CUSTOM
            else -> BundledBrirPreset.NONE
        }
        val mode = when {
            brir != BundledBrirPreset.NONE -> SoundstageMode.BRIR_ROOM
            else -> SoundstageMode.FULL_MIX
        }
        val eq = when (old["sp_heq"]) {
            1 -> HeadphoneEqPreset.STUDIO_NEUTRAL
            2 -> HeadphoneEqPreset.HARMAN_BALANCED
            8 -> HeadphoneEqPreset.CUSTOM_AUTOEQ
            else -> HeadphoneEqPreset.OFF
        }
        val layers = listOf(SoundstageLayer.VOCALS, SoundstageLayer.DRUMS, SoundstageLayer.BASS, SoundstageLayer.OTHER)
        val poses = buildMap {
            layers.forEachIndexed { i, layer ->
                val prefix = "sp_l" + i + "_"
                if (old.keys.none { it.startsWith(prefix) }) return@forEachIndexed
                val base = SoundstageConfig.defaultLayerPose(layer)
                put(layer, base.copy(
                    widthPercent = number(prefix + "w", base.widthPercent),
                    elevationDeg = number(prefix + "el", base.elevationDeg),
                    azimuthDeg = number(prefix + "az", base.azimuthDeg),
                    distanceM = number(prefix + "d", base.distanceM),
                    gainDb = number(prefix + "g", base.gainDb),
                    muted = old[prefix + "m"] == true,
                    solo = old[prefix + "s"] == true,
                ))
            }
        }
        return SoundstageConfig(
            enabled = old["sp_enabled"] == true,
            mode = mode,
            roomPreset = room,
            roomWet = number("sp_room_wet", 0.25f),
            widthPercent = number("sp_width", 100f),
            elevationDeg = number("sp_elev", 0f),
            azimuthDeg = number("sp_azim", 0f),
            distanceM = number("sp_dist", 1.5f),
            preserveBass = old["sp_preserve_bass"] != false,
            brirPreset = brir,
            selectedBrirRoomId = brir.takeIf { it.assetFileName != null }?.let { "builtin_" + it.name.lowercase() },
            customBrirPath = text("sp_brir_path"),
            customSofaPath = text("sp_sofa_path"),
            headphoneEqPreset = eq,
            customEqPath = text("sp_heq_path"),
            motionMode = if (old["sp_traj"] == 1) SoundstageMotionMode.ORBIT_360 else SoundstageMotionMode.STATIC,
            motionSpeedHz = if (old["sp_traj"] == 1) 1f / number("sp_cycle", 9f).coerceIn(3f,30f) else 0.08f,
            layerPoses = poses,
        ).normalized()
    }
}
