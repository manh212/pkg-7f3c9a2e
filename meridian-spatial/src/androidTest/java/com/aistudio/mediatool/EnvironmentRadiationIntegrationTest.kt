package com.aistudio.mediatool

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aistudio.mediatool.core.spatial.environment.AcousticEnvironmentConfig
import com.aistudio.mediatool.core.spatial.environment.EnvironmentQualityTier
import com.aistudio.mediatool.core.spatial.environment.EnvironmentSimulationOptions
import com.aistudio.mediatool.core.spatial.environment.EnvironmentSource
import com.aistudio.mediatool.core.spatial.environment.ListenerPose
import com.aistudio.mediatool.core.spatial.environment.RoomDimensions
import com.aistudio.mediatool.core.spatial.environment.SpeakerType
import com.aistudio.mediatool.core.spatial.environment.SteamAudioEnvironmentBridge
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EnvironmentRadiationIntegrationTest {
    private val options = EnvironmentSimulationOptions(
        qualityTier = EnvironmentQualityTier.HIGH_FIDELITY,
        enableReflections = false, enableOcclusion = false,
        enableTransmission = false, enableAirAbsorption = false,
    )
    private val listener = ListenerPose(x = 0f, y = 0f, z = 1.4f)

    private fun energy(source: EnvironmentSource, frequency: Double): Pair<Double, Double> {
        checkNotNull(SteamAudioEnvironmentBridge.create(maxSources = 1,
            qualityTier = options.qualityTier)).use { bridge ->
            assertTrue(bridge.applyConfig(AcousticEnvironmentConfig(
                room = RoomDimensions(), listener = listener, sources = listOf(source), options = options,
            ), runSync = true))
            bridge.resetAudioState()
            val input = FloatArray(512)
            val output = FloatArray(1024)
            var left = 0.0
            var right = 0.0
            repeat(26) { block ->
                for (i in input.indices) input[i] =
                    (.012 * sin(2 * PI * frequency * (block * 512 + i) / 48000)).toFloat()
                assertTrue(bridge.processMultiSourcePlanar(input, 1, output, 512))
                assertTrue(output.all { it.isFinite() && abs(it) <= 1.00001f })
                if (block >= 12) for (i in 0 until 512) {
                    left += output[2*i].toDouble() * output[2*i]
                    right += output[2*i+1].toDouble() * output[2*i+1]
                }
            }
            repeat(100) { if (bridge.hasPendingTail()) assertTrue(bridge.processTail(output, 512)) }
            assertFalse(bridge.hasSourceTail(0))
            return left to right
        }
    }

    @Test fun offAxisHornLosesMoreHighFrequencyThanLowFrequency() {
        val horn = EnvironmentSource(0, "Horn", 0f, 2f, z = 1.4f,
            directivityWeight = .65f, directivityPower = 3.5f, yawDeg = 180f,
            speakerType = SpeakerType.HORN)
        fun ratio(freq: Double): Double {
            val front = energy(horn, freq)
            val side = energy(horn.copy(yawDeg = 90f), freq)
            return (side.first + side.second) / (front.first + front.second)
        }
        assertTrue(ratio(5200.0) < ratio(140.0) * .5)
    }

    @Test fun nearbyLateralSourceEnhancesCorrectEarAndFarBoundaryIsContinuous() {
        val right = EnvironmentSource(0, "Right", 1f, 0f, z = 1.4f,
            speakerType = SpeakerType.OMNIDIRECTIONAL_360)
        fun ild(v: Pair<Double, Double>): Double = ln((v.second + 1e-18) / (v.first + 1e-18))
        val far = energy(right, 180.0)
        val close = energy(right.copy(x = .25f), 180.0)
        val left = energy(right.copy(x = -.25f), 180.0)
        assertTrue(ild(close) > ild(far) + .25)
        assertTrue(ild(left) < -.25)
        val below = energy(right.copy(x = .99f), 1000.0)
        val above = energy(right.copy(x = 1.01f), 1000.0)
        assertTrue(abs(ln((below.first + below.second) / (above.first + above.second))) < .15)
    }
}
