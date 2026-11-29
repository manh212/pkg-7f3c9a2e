package com.google.android.accessibility.talkback.recognition

import com.google.android.accessibility.talkback.R
import org.junit.Assert.*
import org.junit.Test

class GuidedPhotoControllerTest {
  private val face = PhotoSubject("face:1", "khuôn mặt", PhotoBox(.32f, .22f, .68f, .66f), PhotoSubjectKind.FACE)
  private fun frame(vararg subjects: PhotoSubject = arrayOf(face)) =
    PhotoObservation(subjects.toList(), 150f, 100f, 0f, true)

  private class Run(val controller: GuidedPhotoController = GuidedPhotoController()) {
    var now = 0L
    val events = mutableListOf<Pair<Long, GuidedPhotoController.Signal>>()
    fun sample(observation: PhotoObservation, acknowledge: Boolean = true): List<GuidedPhotoController.Signal> {
      val result = controller.observe(observation, now)
      result.forEach { signal ->
        events.add(now to signal)
        if (acknowledge && signal is GuidedPhotoController.Signal.Say) {
          controller.started(signal.ticket, now)
          controller.spoken(signal.ticket, true)
        }
      }
      now += 250
      return result
    }
    fun sayings() = events.mapNotNull { it.second as? GuidedPhotoController.Signal.Say }
    fun captures() = events.filter { it.second == GuidedPhotoController.Signal.Capture }
    fun three() = sayings().last { it.message == R.string.guided_photo_three }
  }

  @Test fun prioritizesPrimaryFacesAndFiltersTinyBackgroundPassersby() {
    val primary = face.copy(box = PhotoBox(.25f, .2f, .55f, .6f))
    val companion = face.copy(key = "face:2", box = PhotoBox(.58f, .22f, .84f, .58f))
    val passerby = face.copy(key = "face:3", box = PhotoBox(.04f, .3f, .10f, .4f))
    val objectInCenter = face.copy(key = "object:dog", kind = PhotoSubjectKind.OBJECT)
    val selected = GuidedPhotoController.select(listOf(primary, companion, passerby, objectInCenter))!!
    assertEquals(2, selected.faceCount)
    assertEquals(PhotoBox(.25f, .2f, .84f, .6f), selected.box)
    assertTrue(selected.focusBox in listOf(primary.box, companion.box))
    assertNull(GuidedPhotoController.select(listOf(face.copy(confidence = Float.NaN))))
    assertNull(GuidedPhotoController.select(listOf(face.copy(box = PhotoBox(Float.NaN, 0f, 1f, 1f)))))
  }

  @Test fun centeredGroupFacesCaptureOnceWithThreeTwoOneCountdown() {
    val run = Run()
    repeat(30) { index ->
      run.sample(frame(face.copy(key = "face:$index", box = PhotoBox(.20f, .20f, .48f, .62f)),
        face.copy(key = "face:${index + 50}", box = PhotoBox(.52f, .22f, .80f, .64f))))
    }
    assertEquals(
      listOf(R.string.guided_photo_found_faces, R.string.guided_photo_three, R.string.guided_photo_two, R.string.guided_photo_one),
      run.sayings().map { it.message },
    )
    assertEquals(2, run.sayings().first().number)
    val start = run.events.single { it.second == run.three() }.first
    assertEquals(3_000L, run.captures().single().first - start)
  }

  @Test fun acceptsModerateDriftAndNoAutofocusSuccessWhenSubjectIsSharp() {
    val run = Run()
    repeat(30) { index ->
      val shift = (index % 8) * .005f
      run.sample(frame(face.copy(box = PhotoBox(.32f + shift, .22f, .68f + shift, .66f))).copy(focusReady = false))
    }
    assertEquals(1, run.captures().size)
    assertFalse(run.events.any { it.second == GuidedPhotoController.Signal.CancelCountdown })
  }

  @Test fun countdownUsesActualSpeechStartAndWaitsForAllCompletions() {
    val run = Run()
    repeat(3) { run.sample(frame()) }
    repeat(12) { run.sample(frame(), acknowledge = false) }
    val three = run.three()
    assertFalse(run.sayings().any { it.message == R.string.guided_photo_two })
    val actualStart = run.now
    run.controller.started(three.ticket, actualStart)
    run.controller.spoken(three.ticket, true)
    repeat(4) { run.sample(frame(), acknowledge = false) }
    val two = run.sayings().single { it.message == R.string.guided_photo_two }
    run.controller.spoken(two.ticket, true)
    repeat(4) { run.sample(frame(), acknowledge = false) }
    val one = run.sayings().single { it.message == R.string.guided_photo_one }
    assertTrue(run.captures().isEmpty())
    run.controller.spoken(one.ticket, true)
    repeat(4) { run.sample(frame(), acknowledge = false) }
    assertEquals(3_000L, run.captures().single().first - actualStart)
  }

  @Test fun waitsForSubjectAnnouncementBeforeCounting() {
    val run = Run()
    repeat(12) { run.sample(frame(), acknowledge = false) }
    assertEquals(1, run.sayings().size)
    run.controller.spoken(run.sayings().single().ticket, true)
    repeat(24) { run.sample(frame()) }
    assertEquals(1, run.captures().size)
  }

  @Test fun oneMissedFrameAndBriefQualityDipDoNotRestartTheCount() {
    val run = Run()
    repeat(6) { run.sample(frame()) }
    assertFalse(run.sample(frame().copy(movement = 100f)).contains(GuidedPhotoController.Signal.CancelCountdown))
    assertFalse(run.sample(frame(*emptyArray())).contains(GuidedPhotoController.Signal.CancelCountdown))
    repeat(20) { run.sample(frame()) }
    assertEquals(1, run.captures().size)
    assertEquals(1, run.sayings().count { it.message == R.string.guided_photo_three })
  }

  @Test fun missingLastFrameOrBadLastFrameNeverTriggersTheShutter() {
    for (bad in listOf(frame(*emptyArray()), frame().copy(brightness = 0f), frame().copy(ageMs = 3_000))) {
      val run = Run()
      repeat(15) { run.sample(frame()) }
      assertTrue(run.captures().isEmpty())
      assertFalse(run.sample(bad).contains(GuidedPhotoController.Signal.Capture))
    }
  }

  @Test fun sustainedClippingCancelsAndSpeaksSpecificDirectionsAfterDebounce() {
    val run = Run()
    repeat(6) { run.sample(frame()) }
    val clipped = face.copy(box = PhotoBox(.01f, .25f, .55f, .65f))
    repeat(4) { run.sample(frame(clipped)) }
    assertTrue(run.events.any { it.second == GuidedPhotoController.Signal.CancelCountdown })
    assertTrue(run.events.any { it.second == GuidedPhotoController.Signal.Guide(PhotoGuidance.LEFT) })
    repeat(24) { run.sample(frame()) }
    assertEquals(1, run.captures().size)
    assertEquals(2, run.sayings().count { it.message == R.string.guided_photo_three })
  }

  @Test fun guidesCenteringTwoAxesDistanceTiltFlatPoseAndFocus() {
    // Off-center bottom-left should combine LEFT_DOWN on rear camera and RIGHT_DOWN on front camera.
    val offCenter = face.copy(box = PhotoBox(.06f, .55f, .36f, .92f))
    assertEquals(PhotoGuidance.LEFT_DOWN, GuidedPhotoController.guidance(offCenter, frame(offCenter), false))
    assertEquals(PhotoGuidance.RIGHT_DOWN, GuidedPhotoController.guidance(offCenter, frame(offCenter), true))

    // Too small -> CLOSER; too large -> AWAY.
    val tiny = face.copy(box = PhotoBox(.45f, .40f, .54f, .49f))
    assertEquals(PhotoGuidance.CLOSER, GuidedPhotoController.guidance(tiny, frame(tiny), false))
    val huge = face.copy(box = PhotoBox(.05f, .05f, .92f, .92f))
    assertEquals(PhotoGuidance.AWAY, GuidedPhotoController.guidance(huge, frame(huge), false))

    // Document flatness, head pose, horizon tilt, and soft focus.
    val doc = face.copy(kind = PhotoSubjectKind.DOCUMENT, box = PhotoBox(.25f, .25f, .75f, .75f),
      documentState = DocumentAlignmentState.HOLD_FLAT)
    assertEquals(PhotoGuidance.FLAT, GuidedPhotoController.guidance(doc, frame(doc), false))
    assertEquals(PhotoGuidance.FACE_FORWARD, GuidedPhotoController.guidance(face.copy(facingCamera = false), frame(), false))
    assertEquals(PhotoGuidance.TILT_LEFT, GuidedPhotoController.guidance(face, frame().copy(rollDegrees = 20f), false))
    assertEquals(PhotoGuidance.FOCUS, GuidedPhotoController.guidance(face, frame().copy(focusReady = false, sharpness = 12f), false))
  }

  @Test fun checksEveryFaceRegionInsteadOfBackgroundOrOnlyLargestFace() {
    val leftFace = face.copy(box = PhotoBox(.22f, .22f, .48f, .62f))
    val rightFace = face.copy(key = "face:2", box = PhotoBox(.52f, .22f, .78f, .62f))
    val group = GuidedPhotoController.select(listOf(leftFace, rightFace))!!
    val clear = PhotoRegionQuality(leftFace.box, 100f, 100f, 0f, 100, 100)
    val poor = clear.copy(box = rightFace.box, sharpness = 0f)
    assertEquals(PhotoGuidance.BLUR, GuidedPhotoController.guidance(group,
      frame(leftFace, rightFace).copy(regions = listOf(clear, poor)), false))
    assertEquals(PhotoGuidance.PROCESSING, GuidedPhotoController.guidance(group,
      frame(leftFace, rightFace).copy(regions = listOf(clear)), false))
  }

  @Test fun stickyObjectSelectionDoesNotJumpBetweenNearbyItems() {
    val cup = face.copy(key = "object:cup", kind = PhotoSubjectKind.OBJECT, box = PhotoBox(.2f, .2f, .5f, .6f))
    val apple = cup.copy(key = "object:apple", box = PhotoBox(.4f, .4f, .7f, .8f))
    assertEquals(cup, GuidedPhotoController.select(listOf(apple, cup), cup))
  }

  @Test fun resetIgnoresLateSpeechCallbacksAndAllowsExactlyOneNewPhoto() {
    val run = Run()
    repeat(6) { run.sample(frame()) }
    val old = run.three().ticket
    run.controller.reset()
    repeat(6) { run.sample(frame()) }
    run.controller.started(old, run.now)
    run.controller.spoken(old, false)
    repeat(28) { run.sample(frame()) }
    assertEquals(1, run.captures().size)
  }
}
