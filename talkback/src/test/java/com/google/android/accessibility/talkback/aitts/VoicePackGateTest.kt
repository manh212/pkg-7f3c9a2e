package com.google.android.accessibility.talkback.aitts

import java.util.ArrayDeque
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.nghetruyen.app.audio.localtts.DefaultVoicePack

class VoicePackGateTest {
  private val tasks = ArrayDeque<Runnable>()
  private var invalidations = 0
  private val gate = VoicePackGate(Executor { tasks.addLast(it) }) { invalidations++ }

  @Test fun openingAgainImmediatelyBlocksEvenCachedSpeechUntilTheServerConfirms() {
    val first = gate.request("wifi", true) { true }
    assertFalse(gate.permits(first))
    tasks.removeFirst().run()
    assertTrue(gate.permits(first))
    val again = gate.request("wifi", true) { true }
    assertFalse(gate.permits(first))
    assertFalse(gate.permits(again))
    assertSame(again, gate.request("wifi", false) { error("duplicate") })
    assertEquals(1, tasks.size)
    val callbacks = mutableListOf<Boolean>()
    again.whenReady { callbacks.add(it) }
    assertTrue(callbacks.isEmpty())
    tasks.removeFirst().run()
    assertEquals(listOf(true), callbacks)
    assertEquals(1, invalidations)
  }

  @Test fun aFailureDoesNotAuthorizeTheOldPackAndNextRequestCanRetry() {
    val old = gate.request("wifi", true) { true }
    tasks.removeFirst().run()
    val failed = gate.request("wifi", true) { throw java.io.IOException() }
    tasks.removeFirst().run()
    assertFalse(gate.permits(old))
    assertFalse(failed.await())
    val recovered = gate.request("wifi", false) { true }
    tasks.removeFirst().run()
    assertTrue(gate.permits(recovered))
  }

  @Test fun reconnectDuringAnOfflineCheckCannotReleasePendingAudioEarly() {
    val attempts = mutableListOf<Boolean>()
    val pending = gate.request(null, true) {
      gate.request("wifi", false) { false }
      true
    }
    pending.whenReady { attempts.add(it) }
    tasks.removeFirst().run()
    assertTrue(attempts.isEmpty())
    assertFalse(gate.permits(pending))
    tasks.removeFirst().run()
    assertEquals(listOf(false), attempts)
    val local = gate.request(null, false) { true }
    tasks.removeFirst().run()
    assertTrue(gate.permits(local))
    gate.request("cellular", false) { true }
    assertFalse(gate.permits(local))
  }

  @Test fun bothVersionAndDigestMustMatchTheVerifiedManifest() {
    val digest = "b".repeat(64)
    val manifest = 30L to digest
    assertTrue(DefaultVoicePack.matches(30L, digest, manifest))
    assertFalse(DefaultVoicePack.matches(29L, digest, manifest))
    assertFalse(DefaultVoicePack.matches(31L, digest, manifest))
    assertFalse(DefaultVoicePack.matches(30L, "a".repeat(64), manifest))
  }

  @Test fun errorDuringVerificationReleasesWaitersAsDenied() {
    val ticket = gate.request("wifi", true) { throw OutOfMemoryError("boom") }
    val results = mutableListOf<Boolean>()
    ticket.whenReady { results.add(it) }
    tasks.removeFirst().run()
    assertTrue(ticket.finished)
    assertFalse(ticket.await())
    assertFalse(gate.permits(ticket))
    assertEquals(listOf(false), results)
  }

  @Test fun completedTicketIsImmediatelyReady() {
    val allowed = VoicePackGate.Ticket.completed(true)
    val denied = VoicePackGate.Ticket.completed(false)
    assertTrue(allowed.finished)
    assertTrue(allowed.await())
    assertTrue(denied.finished)
    assertFalse(denied.await())
  }
}
