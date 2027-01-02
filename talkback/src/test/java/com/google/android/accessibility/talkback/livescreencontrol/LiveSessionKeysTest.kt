package com.google.android.accessibility.talkback.livescreencontrol

import com.google.android.accessibility.talkback.actor.gemini.AiApiKeyPool
import com.google.android.accessibility.talkback.actor.gemini.AiProvider
import com.google.android.libraries.accessibility.utils.log.LogUtils
import com.oai.geminilivetranslate.network.GeminiScreenDescriptionLiveClient
import com.google.android.accessibility.talkback.directtouch.FakeSharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveSessionKeysTest {
    private val prefs = FakeSharedPreferences()
    private val provider = AiProvider.GEMINI

    @After fun clearHealth() {
        AiApiKeyPool.clearRuntimeState()
        AiApiKeyPool.nowMs = { System.currentTimeMillis() }
        LiveControlTrace.clear()
    }

    @Test fun rotatesAtSessionStartAndUsesEachKeyOnlyOnceForQuota() {
        AiApiKeyPool.add(prefs, provider, "first")
        AiApiKeyPool.add(prefs, provider, "second")
        AiApiKeyPool.setRotationMode(prefs, provider, AiApiKeyPool.RotationMode.ROUND_ROBIN)
        val session = LiveSessionKeys(prefs, "")
        assertEquals("second", session.key)
        assertNotNull(session.retryDelay(LiveFailure.QUOTA, 429))
        assertEquals("first", session.key)
        assertNull(session.retryDelay(LiveFailure.KEY, 401))
    }

    @Test fun transientFailuresAreBoundedAndDoNotRotateKeys() {
        val session = LiveSessionKeys(prefs, "fallback")
        assertNotNull(session.retryDelay(LiveFailure.NETWORK, 0))
        assertNotNull(session.retryDelay(LiveFailure.BUSY, 503))
        assertNull(session.retryDelay(LiveFailure.NETWORK, 0))
        assertEquals("fallback", session.key)
    }

    @Test fun providerAndMeridianFailuresStaySeparate() {
        val classify = LiveFailure.Companion
        assertEquals(LiveFailure.QUOTA, classify.classify(1011, "quota_or_rate_limit"))
        assertEquals(LiveFailure.KEY, classify.classify(1008, "api_key_invalid_or_unauthenticated"))
        assertEquals(LiveFailure.ACCESS, classify.classify(1008, "permission_denied"))
        assertEquals(LiveFailure.CONFIG, classify.classify(1007, "model_not_supported"))
        assertEquals(LiveFailure.BUSY, classify.classify(1011, "upstream_unavailable"))
        assertEquals(LiveFailure.POLICY, classify.classify(1008, "upstream_policy"))
        assertEquals(LiveFailure.SESSION, classify.classify(403, "meridian_session"))
        assertEquals(LiveFailure.MERIDIAN_ACCESS, classify.classify(403, "meridian_access_denied"))
        assertEquals(LiveFailure.SERVER_RATE, classify.classify(403, "meridian_rate_limited"))
        assertEquals(LiveFailure.TLS, classify.classify(0, "meridian_tls", true))
        assertEquals(LiveFailure.NETWORK, classify.classify(0, "socket timeout", true))
        assertFalse(LiveFailure.QUOTA.recoverable)
        assertFalse(LiveFailure.KEY.recoverable)
        assertFalse(LiveFailure.SESSION.recoverable)
        assertTrue(LiveFailure.NETWORK.recoverable)
    }

    @Test fun handshakeMarkersAreWhitelistedAndLegacyDenialsDoNotRotateKeys() {
        val detail = GeminiScreenDescriptionLiveClient.Companion::handshakeDetail
        assertEquals("meridian_session", detail(403, null))
        assertEquals("meridian_session", detail(403, "private-unknown-value"))
        assertEquals("meridian_rate_limited", detail(403, "meridian_rate_limited"))
        assertEquals("api_key_invalid_or_unauthenticated", detail(403, "api_key_invalid_or_unauthenticated"))
        AiApiKeyPool.add(prefs, provider, "first")
        AiApiKeyPool.add(prefs, provider, "second")
        val session = LiveSessionKeys(prefs, "")
        assertNull(session.retryDelay(LiveFailure.SESSION, 403))
        assertEquals("first", session.key)
        assertNull(session.retryDelay(LiveFailure.SERVER_RATE, 403))
        assertEquals("first", session.key)
    }

    @Test fun cooldownAndInvalidKeysAreNotRetriedAcrossNewSessions() {
        var now = 1000L
        AiApiKeyPool.nowMs = { now }
        AiApiKeyPool.add(prefs, provider, "first")
        AiApiKeyPool.add(prefs, provider, "second")
        val first = LiveSessionKeys(prefs, "")
        assertNotNull(first.retryDelay(LiveFailure.QUOTA, 1008))
        assertEquals("second", first.key)
        assertNull(first.retryDelay(LiveFailure.KEY, 1008))
        val blocked = LiveSessionKeys(prefs, "")
        assertEquals("", blocked.key)
        assertEquals(LiveFailure.QUOTA, blocked.initialFailure)
        now += AiApiKeyPool.DEFAULT_COOLDOWN_MS + 1
        assertEquals("first", LiveSessionKeys(prefs, "").key)
    }

    @Test fun builtInFallbackUsesTheSameCooldown() {
        val session = LiveSessionKeys(prefs, "fallback")
        assertNull(session.retryDelay(LiveFailure.QUOTA, 1008))
        val blocked = LiveSessionKeys(prefs, "fallback")
        assertEquals("", blocked.key)
        assertEquals(LiveFailure.QUOTA, blocked.initialFailure)
    }

    @Test fun diagnosticConnectionFailureIsSafeEvenWithoutVerboseLogging() {
        val wasEnabled = LogUtils.isEnabled()
        LogUtils.setEnabled(false)
        try {
            val session = LiveSessionKeys(prefs, "private-test-key")
            assertNull(session.retryDelay(LiveFailure.KEY, 1008))
            val report = LiveControlTrace.snapshot()
            assertTrue(report.contains("live failure=KEY code=1008"))
            assertFalse(report.contains("private-test-key"))
            LiveControlTrace.clear()
            assertEquals("", LiveControlTrace.snapshot())
        } finally {
            LogUtils.setEnabled(wasEnabled)
        }
    }

    @Test fun anAcceptedSessionNeverReplaysTheRequestUnderAnotherKey() {
        AiApiKeyPool.add(prefs, provider, "first")
        AiApiKeyPool.add(prefs, provider, "second")
        val session = LiveSessionKeys(prefs, "")
        session.ready()
        assertNull(session.retryDelay(LiveFailure.ACCESS, 403))
        assertEquals("first", session.key)
    }
}
