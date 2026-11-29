package com.google.android.accessibility.talkback.recognition

import com.google.android.accessibility.talkback.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class PhotoBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
  val width get() = right - left
  val height get() = bottom - top
  val area get() = width * height
  val cx get() = (left + right) / 2
  val cy get() = (top + bottom) / 2
  val valid get() = listOf(left, top, right, bottom).all { it.isFinite() } && width > 0 && height > 0
  val centerDistance get() = (cx - .5f) * (cx - .5f) + (cy - .5f) * (cy - .5f)
  fun overlaps(other: PhotoBox): Float {
    val area = max(0f, min(right, other.right) - max(left, other.left)) *
      max(0f, min(bottom, other.bottom) - max(top, other.top))
    return area / max(.00001f, width * height + other.width * other.height - area)
  }
  fun stableAgainst(other: PhotoBox): Boolean =
    abs(cx - other.cx) <= .1f && abs(cy - other.cy) <= .1f &&
      abs(width - other.width) <= .18f && abs(height - other.height) <= .18f
}

internal enum class PhotoSubjectKind { FACE, DOCUMENT, OBJECT }

internal enum class AlignmentZone { NONE, OUTER, NEAR, LOCKED }

internal data class PhotoSubject(
  val key: String,
  val label: String,
  val box: PhotoBox,
  val kind: PhotoSubjectKind,
  val confidence: Float = 1f,
  val documentState: DocumentAlignmentState? = null,
  val facingCamera: Boolean = true,
  val members: List<PhotoSubject> = emptyList(),
) {
  val regions get() = members.ifEmpty { listOf(this) }
  val faceCount get() = if (kind == PhotoSubjectKind.FACE) regions.size else 0
  val focusBox get() = regions.minBy { it.box.centerDistance }.box
}

internal data class PhotoRegionQuality(
  val box: PhotoBox,
  val brightness: Float,
  val sharpness: Float,
  val movement: Float,
  val pixelWidth: Int,
  val pixelHeight: Int,
)

internal data class PhotoObservation(
  val subjects: List<PhotoSubject>,
  val brightness: Float,
  val sharpness: Float,
  val movement: Float,
  val focusReady: Boolean,
  val regions: List<PhotoRegionQuality> = emptyList(),
  val imageWidth: Int = 0,
  val imageHeight: Int = 0,
  val ageMs: Long = 0,
  val rollDegrees: Float = 0f,
)

internal enum class PhotoGuidance(val message: Int) {
  SEARCH(R.string.guided_photo_search),
  LOW_LIGHT(R.string.guided_photo_low_light),
  BLUR(R.string.guided_photo_blur),
  STEADY(R.string.guided_photo_steady),
  FOCUS(R.string.guided_photo_focus),
  CLOSER(R.string.guided_photo_closer),
  AWAY(R.string.guided_photo_away),
  LEFT(R.string.guided_photo_left),
  RIGHT(R.string.guided_photo_right),
  UP(R.string.guided_photo_up),
  DOWN(R.string.guided_photo_down),
  LEFT_UP(R.string.guided_photo_left_up),
  LEFT_DOWN(R.string.guided_photo_left_down),
  RIGHT_UP(R.string.guided_photo_right_up),
  RIGHT_DOWN(R.string.guided_photo_right_down),
  TILT_LEFT(R.string.guided_photo_tilt_left),
  TILT_RIGHT(R.string.guided_photo_tilt_right),
  FLAT(R.string.guided_photo_flat),
  FACE_FORWARD(R.string.guided_photo_face_forward),
  PROCESSING(R.string.guided_photo_processing),
}

internal class GuidedPhotoController {
  sealed class Signal {
    data class Say(val ticket: Int, val message: Int, val argument: String? = null, val number: Int? = null) : Signal()
    data class Guide(val guidance: PhotoGuidance) : Signal()
    data class Zone(val zone: AlignmentZone) : Signal()
    data object CancelSpeech : Signal()
    data object CancelCountdown : Signal()
    data object Capture : Signal()
  }
  private enum class Speech { SUBJECT, THREE, TWO, ONE }
  private var subject: PhotoSubject? = null
  private var candidate: PhotoSubject? = null
  private var candidateSince = 0L
  private var candidateFrames = 0
  private var missingSince: Long? = null
  private var subjectTicket: Int? = null
  private var subjectSpoken = false
  private var serial = 0
  private val tickets = mutableMapOf<Int, Speech>()
  private var lastFrame = Long.MIN_VALUE
  private var stableSince: Long? = null
  private var countdownSince: Long? = null
  private var phase = 0
  private var threeSpoken = false
  private var twoSpoken = false
  private var oneSpoken = false
  private var problemSince: Long? = null
  private var pendingGuide: PhotoGuidance? = null
  private var pendingGuideSince = 0L
  private var lastGuide: PhotoGuidance? = null
  private var lastGuideAt = Long.MIN_VALUE
  private var lastZone = AlignmentZone.NONE
  private var lastZoneAt = Long.MIN_VALUE
  private var captured = false
  var reason: PhotoGuidance? = PhotoGuidance.SEARCH
    private set

  fun started(ticket: Int, now: Long) {
    if (tickets[ticket] == Speech.THREE && phase == 3 && countdownSince == null) countdownSince = now
  }

  fun spoken(ticket: Int, completed: Boolean) {
    val kind = tickets.remove(ticket) ?: return
    when (kind) {
      Speech.SUBJECT -> { subjectTicket = null; subjectSpoken = completed }
      Speech.THREE -> threeSpoken = completed
      Speech.TWO -> twoSpoken = completed
      Speech.ONE -> oneSpoken = completed
    }
    if (!completed) clearCountdown()
  }

  fun observe(frame: PhotoObservation, now: Long, frontCamera: Boolean = false): List<Signal> {
    if (captured || (lastFrame != Long.MIN_VALUE && now <= lastFrame)) return emptyList()
    val signals = mutableListOf<Signal>()
    if (lastFrame != Long.MIN_VALUE && now - lastFrame > MAX_FRAME_GAP_MS) cancel(signals)
    lastFrame = now
    if (frame.ageMs > MAX_ANALYSIS_AGE_MS) {
      problem(PhotoGuidance.PROCESSING, now, signals)
      return signals
    }
    val next = select(frame.subjects, subject)
    val current = subject
    if (current == null || next == null || !sameTarget(current, next)) {
      if (missingSince == null) missingSince = now
      if (next != null) {
        if (candidate == null || !sameTarget(candidate!!, next)) {
          candidate = next
          candidateSince = now
          candidateFrames = 1
        } else {
          candidate = next
          candidateFrames++
        }
        val confirmed = candidateFrames >= 2 && now - candidateSince >= CONFIRM_MS
        if (confirmed && (current == null || now - missingSince!! >= LOST_GRACE_MS)) {
          cancel(signals)
          if (subjectTicket != null || subjectSpoken) signals.add(Signal.CancelSpeech)
          tickets.clear()
          subjectTicket = null
          subjectSpoken = false
          subject = next
          candidate = null
          candidateFrames = 0
          missingSince = null
          stableSince = null
          problemSince = null
          pendingGuide = null
          lastZone = AlignmentZone.NONE
        } else {
          if (current != null && now - missingSince!! >= LOST_GRACE_MS) cancel(signals)
          reason = PhotoGuidance.SEARCH
          return signals
        }
      } else {
        reason = PhotoGuidance.SEARCH
        if (now - missingSince!! >= LOST_GRACE_MS) {
          cancel(signals)
          lastZone = AlignmentZone.NONE
          guide(PhotoGuidance.SEARCH, now, signals)
        }
        return signals
      }
    } else {
      subject = next
      missingSince = null
      candidate = null
      candidateFrames = 0
    }
    val selected = subject ?: return signals
    if (!subjectSpoken && subjectTicket == null) {
      val ticket = ++serial
      tickets[ticket] = Speech.SUBJECT
      subjectTicket = ticket
      signals.add(if (selected.faceCount > 1)
        Signal.Say(ticket, R.string.guided_photo_found_faces, number = selected.faceCount)
        else Signal.Say(ticket, R.string.guided_photo_found, selected.label))
    }
    val needed = guidance(selected, frame, frontCamera)
    if (needed != null) {
      val zone = alignmentZone(selected, needed)
      if (subjectSpoken && phase == 0) emitZone(zone, now, signals)
      problem(needed, now, signals)
      return signals
    }
    reason = null
    problemSince = null
    pendingGuide = null
    if (!subjectSpoken) return signals
    if (stableSince == null) stableSince = now
    if (now - stableSince!! < SETTLE_MS) return signals
    if (phase == 0) {
      phase = 3
      emitZone(AlignmentZone.LOCKED, now, signals)
      signals.add(Signal.CancelSpeech)
      say(Speech.THREE, R.string.guided_photo_three, signals)
      return signals
    }
    val start = countdownSince ?: return signals
    if (phase == 3 && threeSpoken && now - start >= 1_000L) {
      phase = 2
      say(Speech.TWO, R.string.guided_photo_two, signals)
    } else if (phase == 2 && twoSpoken && now - start >= 2_000L) {
      phase = 1
      say(Speech.ONE, R.string.guided_photo_one, signals)
    } else if (phase == 1 && oneSpoken && now - start >= COUNTDOWN_MS) {
      captured = true
      tickets.clear()
      signals.add(Signal.Capture)
    }
    return signals
  }

  fun reset() {
    subject = null
    candidate = null
    candidateFrames = 0
    missingSince = null
    subjectTicket = null
    subjectSpoken = false
    tickets.clear()
    lastFrame = Long.MIN_VALUE
    stableSince = null
    problemSince = null
    pendingGuide = null
    lastGuide = null
    lastGuideAt = Long.MIN_VALUE
    lastZone = AlignmentZone.NONE
    lastZoneAt = Long.MIN_VALUE
    captured = false
    reason = PhotoGuidance.SEARCH
    clearCountdown()
  }

  private fun emitZone(zone: AlignmentZone, now: Long, signals: MutableList<Signal>) {
    if (zone == AlignmentZone.NONE) return
    val changed = zone != lastZone
    val interval = if (zone == AlignmentZone.LOCKED) 0L else ZONE_CUE_INTERVAL_MS
    if (changed && (zone == AlignmentZone.LOCKED || lastZoneAt == Long.MIN_VALUE || now - lastZoneAt >= interval)) {
      lastZone = zone
      lastZoneAt = now
      signals.add(Signal.Zone(zone))
    }
  }

  private fun say(kind: Speech, message: Int, signals: MutableList<Signal>) {
    val ticket = ++serial
    tickets[ticket] = kind
    signals.add(Signal.Say(ticket, message))
  }

  private fun clearCountdown() {
    countdownSince = null
    stableSince = null
    phase = 0
    threeSpoken = false
    twoSpoken = false
    oneSpoken = false
    tickets.entries.removeAll { it.value != Speech.SUBJECT }
  }

  private fun cancel(signals: MutableList<Signal>) {
    if (phase != 0) signals.add(Signal.CancelCountdown)
    if (lastZone == AlignmentZone.LOCKED) lastZone = AlignmentZone.NONE
    clearCountdown()
  }

  private fun problem(value: PhotoGuidance, now: Long, signals: MutableList<Signal>) {
    reason = value
    if (problemSince == null) problemSince = now
    if (now - problemSince!! >= BAD_GRACE_MS) cancel(signals)
    if (subjectSpoken || value == PhotoGuidance.PROCESSING) guide(value, now, signals)
  }

  private fun guide(value: PhotoGuidance, now: Long, signals: MutableList<Signal>) {
    if (pendingGuide != value) {
      pendingGuide = value
      pendingGuideSince = now
    }
    if (now - pendingGuideSince < GUIDE_SETTLE_MS) return
    val interval = if (value == lastGuide) 5_000L else 1_800L
    if (lastGuideAt == Long.MIN_VALUE || now - lastGuideAt >= interval) {
      lastGuide = value
      lastGuideAt = now
      signals.add(Signal.Guide(value))
    }
  }

  companion object {
    const val COUNTDOWN_MS = 3_000L
    const val MAX_FRAME_GAP_MS = 3_000L
    const val MAX_ANALYSIS_AGE_MS = 2_000L
    const val MIN_BRIGHTNESS = 15f
    const val MIN_SHARPNESS = 6f
    const val FOCUS_BYPASS_SHARPNESS = 22f
    const val MAX_ROLL_DEGREES = 15f
    private const val EDGE_MARGIN = 0.025f
    private const val CONFIRM_MS = 250L
    private const val SETTLE_MS = 250L
    private const val LOST_GRACE_MS = 650L
    private const val BAD_GRACE_MS = 450L
    private const val GUIDE_SETTLE_MS = 450L
    private const val ZONE_CUE_INTERVAL_MS = 900L

    fun select(subjects: List<PhotoSubject>, previous: PhotoSubject? = null): PhotoSubject? {
      val valid = subjects.filter { it.box.valid && it.confidence.isFinite() && it.confidence >= .5f }
      val faces = valid.filter { it.kind == PhotoSubjectKind.FACE }
      if (faces.isNotEmpty()) {
        // Filter out tiny background passersby (< 22% area of the primary face).
        val primary = if (faces.size > 1) {
          val maxArea = faces.maxOf { it.box.area }
          faces.filter { it.box.area >= maxArea * 0.22f }.ifEmpty { faces }
        } else {
          faces
        }
        return primary.first().copy(key = "faces", box = PhotoBox(
          primary.minOf { it.box.left }, primary.minOf { it.box.top },
          primary.maxOf { it.box.right }, primary.maxOf { it.box.bottom }),
          members = primary.sortedBy { it.box.cx })
      }
      previous?.takeIf { it.kind != PhotoSubjectKind.FACE }?.let { old ->
        valid.filter { it.key == old.key && it.box.overlaps(old.box) >= .2f }
          .maxByOrNull { it.box.overlaps(old.box) }?.let { return it }
      }
      return valid.minWithOrNull(compareBy<PhotoSubject> { if (it.kind == PhotoSubjectKind.DOCUMENT) 1 else 0 }
        .thenBy { it.box.centerDistance }.thenByDescending { it.confidence })
    }

    private fun sameTarget(a: PhotoSubject, b: PhotoSubject): Boolean {
      if (a.kind != b.kind) return false
      if (a.kind != PhotoSubjectKind.FACE) return a.key == b.key && a.box.overlaps(b.box) >= .2f
      if (a.faceCount != b.faceCount) return false
      val remaining = b.regions.toMutableList()
      return a.regions.all { face ->
        val match = remaining.maxByOrNull { it.box.overlaps(face.box) } ?: return@all false
        if (match.box.overlaps(face.box) < .2f) false else { remaining.remove(match); true }
      }
    }

    internal fun alignmentZone(subject: PhotoSubject, needed: PhotoGuidance?): AlignmentZone {
      if (needed == null) return AlignmentZone.LOCKED
      val box = subject.box
      val clipped = box.left < EDGE_MARGIN || box.right > 1f - EDGE_MARGIN ||
        box.top < EDGE_MARGIN || box.bottom > 1f - EDGE_MARGIN
      if (clipped || needed == PhotoGuidance.AWAY || needed == PhotoGuidance.CLOSER ||
        needed == PhotoGuidance.SEARCH || needed == PhotoGuidance.LOW_LIGHT) {
        return AlignmentZone.OUTER
      }
      val targetCy = if (subject.kind == PhotoSubjectKind.FACE) 0.44f else 0.50f
      val dx = abs(box.cx - 0.50f)
      val dy = abs(box.cy - targetCy)
      return if (dx <= 0.24f && dy <= 0.24f) AlignmentZone.NEAR else AlignmentZone.OUTER
    }

    private fun combineDirection(horizontal: Int, vertical: Int, frontCamera: Boolean): PhotoGuidance? {
      val mappedH = if (frontCamera) -horizontal else horizontal
      return when {
        mappedH < 0 && vertical < 0 -> PhotoGuidance.LEFT_UP
        mappedH < 0 && vertical > 0 -> PhotoGuidance.LEFT_DOWN
        mappedH > 0 && vertical < 0 -> PhotoGuidance.RIGHT_UP
        mappedH > 0 && vertical > 0 -> PhotoGuidance.RIGHT_DOWN
        mappedH < 0 -> PhotoGuidance.LEFT
        mappedH > 0 -> PhotoGuidance.RIGHT
        vertical < 0 -> PhotoGuidance.UP
        vertical > 0 -> PhotoGuidance.DOWN
        else -> null
      }
    }

    fun guidance(subject: PhotoSubject, frame: PhotoObservation, frontCamera: Boolean): PhotoGuidance? {
      val box = subject.box
      val left = box.left < EDGE_MARGIN
      val right = box.right > 1f - EDGE_MARGIN
      val up = box.top < EDGE_MARGIN
      val down = box.bottom > 1f - EDGE_MARGIN
      if ((left && right) || (up && down)) return PhotoGuidance.AWAY
      if (subject.kind == PhotoSubjectKind.DOCUMENT && subject.documentState == DocumentAlignmentState.MOVE_AWAY) {
        return PhotoGuidance.AWAY
      }
      if (subject.kind == PhotoSubjectKind.FACE && subject.faceCount == 1 && (box.width > 0.80f || box.height > 0.80f)) {
        return PhotoGuidance.AWAY
      }
      val clipH = if (left) -1 else if (right) 1 else 0
      val clipV = if (up) -1 else if (down) 1 else 0
      combineDirection(clipH, clipV, frontCamera)?.let { return it }

      val qualities = subject.regions.mapNotNull { member ->
        frame.regions.filter { it.box.overlaps(member.box) >= .5f }
          .maxByOrNull { it.box.overlaps(member.box) }
      }
      if (frame.regions.isNotEmpty() && qualities.size != subject.regions.size) return PhotoGuidance.PROCESSING

      // Distance check (too far / too small).
      if (subject.kind == PhotoSubjectKind.DOCUMENT && subject.documentState == DocumentAlignmentState.MOVE_CLOSER) {
        return PhotoGuidance.CLOSER
      }
      if (qualities.any { it.pixelWidth < 48 || it.pixelHeight < 48 }) return PhotoGuidance.CLOSER
      if (subject.kind == PhotoSubjectKind.FACE && subject.faceCount == 1) {
        val minSize = if (frontCamera) 0.15f else 0.11f
        if (box.width < minSize && box.height < minSize) return PhotoGuidance.CLOSER
      } else if (subject.kind == PhotoSubjectKind.OBJECT && box.width < 0.15f && box.height < 0.15f) {
        return PhotoGuidance.CLOSER
      }

      // Active centering into target sweet spot (with 2-axis combined prompts).
      val targetCy = if (subject.kind == PhotoSubjectKind.FACE) 0.44f else 0.50f
      val tolX = if (subject.faceCount > 1) 0.22f else 0.16f
      val tolY = if (subject.faceCount > 1) 0.22f else 0.18f
      val dx = box.cx - 0.50f
      val dy = box.cy - targetCy
      val centerH = if (dx < -tolX) -1 else if (dx > tolX) 1 else 0
      val centerV = if (dy < -tolY) -1 else if (dy > tolY) 1 else 0
      combineDirection(centerH, centerV, frontCamera)?.let { return it }

      // Document flatness.
      if (subject.kind == PhotoSubjectKind.DOCUMENT && subject.documentState == DocumentAlignmentState.HOLD_FLAT) {
        return PhotoGuidance.FLAT
      }

      // Phone horizon tilt (for upright shots, not flat top-down documents).
      if (subject.kind != PhotoSubjectKind.DOCUMENT && frame.rollDegrees.isFinite() && abs(frame.rollDegrees) > MAX_ROLL_DEGREES) {
        return if (frame.rollDegrees > 0f) PhotoGuidance.TILT_LEFT else PhotoGuidance.TILT_RIGHT
      }

      // Face pose check for single portraits/selfies.
      if (subject.kind == PhotoSubjectKind.FACE && subject.faceCount == 1 && !subject.facingCamera) {
        return PhotoGuidance.FACE_FORWARD
      }

      val dark = if (qualities.isEmpty()) frame.brightness < MIN_BRIGHTNESS
        else qualities.any { !it.brightness.isFinite() || it.brightness < MIN_BRIGHTNESS }
      if (dark || !frame.brightness.isFinite()) return PhotoGuidance.LOW_LIGHT

      val minSharpness = if (qualities.isEmpty()) frame.sharpness
        else qualities.minOf { if (it.sharpness.isFinite()) it.sharpness else 0f }
      if (!minSharpness.isFinite() || minSharpness < MIN_SHARPNESS) return PhotoGuidance.BLUR

      if (!frame.focusReady && minSharpness < FOCUS_BYPASS_SHARPNESS) return PhotoGuidance.FOCUS

      val motion = if (qualities.isEmpty()) frame.movement > 28f
        else qualities.any { !it.movement.isFinite() || it.movement > 28f }
      if (motion || !frame.movement.isFinite()) return PhotoGuidance.STEADY
      return null
    }
  }
}
