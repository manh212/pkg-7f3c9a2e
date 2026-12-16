package com.aistudio.mediatool.core.spatial.environment

import com.aistudio.mediatool.core.spatial.environment.EnvironmentAudioPlayer.PlacedAudioDevice
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tanh

/** Share speaker semantics, not DSP state, between live and static offline room renders. */
internal object EnvironmentMixPolicy {
    inline fun applyToRenderer(layoutOnly: Boolean, apply: () -> Boolean): Boolean =
        layoutOnly || try { apply() } catch (failure: RuntimeException) { false }

    fun hasSolo(devices: List<PlacedAudioDevice>, includePaused: Boolean = false): Boolean =
        devices.any { (includePaused || it.isPlaying) && !it.muted && it.totalFrames > 0L && it.solo }

    fun isAudible(device: PlacedAudioDevice, anySolo: Boolean, includePaused: Boolean = false): Boolean =
        (includePaused || device.isPlaying) && !device.muted && device.totalFrames > 0L && (!anySolo || device.solo)

    /**
     * Gentle per-source headroom scaling before multi-speaker summation (1..6 active speakers)
     * so reflections stay clean without collapsing perceived loudness.
     */
    fun multiSpeakerGainScale(activeSpeakerCount: Int): Float =
        if (activeSpeakerCount <= 1) 1.0f
        else (1.0f / sqrt(1.0f + (activeSpeakerCount - 1) * 0.20f))

    /**
     * Output makeup gain paired with [multiSpeakerGainScale] so listening loudness stays full
     * and consistent whether 1, 2, 4, or 6 speakers are active.
     */
    fun multiSpeakerOutputMakeup(activeSpeakerCount: Int): Float =
        if (activeSpeakerCount <= 1) 1.0f
        else sqrt(1.0f + (activeSpeakerCount - 1) * 0.14f)

    /**
     * Transparent soft ceiling above 0.92 full-scale so makeup gain never clips harshly.
     */
    fun applyOutputGainWithSoftCeiling(samples: FloatArray, gain: Float) {
        if (gain in 0.999f..1.001f) return
        val knee = 0.92f
        val head = 0.07f
        for (i in samples.indices) {
            val v = samples[i] * gain
            val av = abs(v)
            samples[i] = if (av <= knee) {
                v
            } else {
                sign(v) * (knee + head * tanh(((av - knee) / head).toDouble()).toFloat())
            }
        }
    }

    /** Export full tracks at the chosen pose. Only when all tracks are paused
     * may an offline render include paused, unmuted tracks. A muted playing
     * track must not cause an unrelated paused track to be substituted. */
    fun forExport(devices: List<PlacedAudioDevice>): List<PlacedAudioDevice> {
        val includePaused = devices.none { it.isPlaying }
        val anySolo = hasSolo(devices, includePaused)
        return devices.filter { isAudible(it, anySolo, includePaused) }.sortedBy { it.slotIndex }
    }

    fun source(
        device: PlacedAudioDevice,
        index: Int,
        active: Boolean,
        room: RoomDimensions,
        activeSpeakerCount: Int = 1,
    ): EnvironmentSource =
        EnvironmentSource(
            index = index, label = device.displayName,
            x = device.x, y = device.y, z = device.z,
            radiusM = device.radiusM,
            gain = if (active) device.gain * multiSpeakerGainScale(activeSpeakerCount) else 0f,
            directivityWeight = device.directivityWeight, directivityPower = device.directivityPower,
            yawDeg = device.yawDeg, pitchDeg = device.pitchDeg, active = active,
            speakerType = device.speakerType,
        ).clampedTo(room)

    fun options(options: EnvironmentSimulationOptions): EnvironmentSimulationOptions = options.copy(
        directMix = options.directMix.coerceIn(0.5f, 1.5f),
        reflectionsMix = options.reflectionsMix.coerceIn(0.0f, 1.5f),
        enableReflections = options.enableReflections && options.reflectionsMix > 0.001f,
    )
}
