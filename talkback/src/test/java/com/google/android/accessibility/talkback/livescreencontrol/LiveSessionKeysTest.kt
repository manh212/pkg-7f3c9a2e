package com.google.android.accessibility.talkback.livescreencontrol

import com.google.android.accessibility.talkback.actor.gemini.AiApiKeyPool
import com.google.android.accessibility.talkback.actor.gemini.AiProvider
import com.google.android.accessibility.talkback.directtouch.FakeSharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveSessionKeysTest {
    private val prefs = FakeSharedPreferences()
    private val provider = AiProvider.GEMINI

    @After fun clearHealth() = AiApiKeyPool.clearRuntimeState()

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

    @Test fun anAcceptedSessionNeverReplaysTheRequestUnderAnotherKey() {
        AiApiKeyPool.add(prefs, provider, "first")
        AiApiKeyPool.add(prefs, provider, "second")
        val session = LiveSessionKeys(prefs, "")
        session.ready()
        assertNull(session.retryDelay(LiveFailure.ACCESS, 403))
        assertEquals("first", session.key)
    }
}
