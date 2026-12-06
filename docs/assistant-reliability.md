# Assistant reliability follow-up

This change addresses the expanded audit from 7 December 2026. The audit described
21 concrete control-flow defects and 10 conditional risk groups, rather than 31
independent failures observed on a phone.

## Request and conversation lifetime

Partial ASR hypotheses cannot execute commands. New external requests replace old
screen tasks, queued catalog actions, contact lookups and launcher requests.
Internal commands executed by a screen sequence do not replace their own caller.
Stop also cancels pending recognition and answer-listening callbacks.

Spoken confirmations have both acceptance and rejection callbacks. Rejection,
timeout and recognition errors settle the waiting operation. Listening waits for
both speech paths to finish; the response timeout starts when listening begins.
Voice-origin AI questions and confirmations use the same conversation channel.
Typed task questions retain their editable form.

Catalog actions from direct speech, taught macros and AI share the same execution
gate. Submitting composed text always requires confirmation and cannot be repeated
by a numeric repeat suffix. Queued actions carry a generation, stop after a known
failure, and wait for tracked asynchronous work. A dialogue ends the remaining
generic chain rather than leaving unrelated actions queued behind a question.

## Audit coverage

| Audit items | Change |
| --- | --- |
| A01 | Shared catalog confirmation gate, one submission per repeat request |
| A02, A08, A09, A19 | Terminal rejection callback, cancellable microphone timer, speech-aware answer listening |
| A03 | Stable semantic fingerprint across structural captures; resolve drag targets on the fresh tree |
| A04, A05 | Message/search/input routing before legacy substring matching; final results only |
| A06, A07 | Generation-guarded catalog queue, sequential chain cancellation, replacement of old screen tasks |
| A10, A11 | Recipient evidence from headers; explicit recipient/body separators and ambiguous-name selection |
| A12, A13 | Absolute/relative brightness parsing; reject negative values; distinguish started from completed changes |
| A14, A18 | Repeat-search verification distinct from changed-query verification; ambiguous search fields and lists fail closed |
| A15, A16 | Utility intent boundaries; plugin action/cancel precedence and conversation clearing |
| A17 | Contact and SMS pending states; bounded contact lookup wait |
| A20, A21 | Speech configuration refresh, current catalog entries and action failure propagation |
| B01 | Accent-sensitive exact matching, collision rejection, scored-target margins and plugin/widget ambiguity handling |
| B02 | Goal-aware completion checks, verified submitted draft, observable call and switch states |
| B03, B04 | Broader ad exclusion, stricter video title comparison, explicitly selected media session with UI fallback |
| B05 | Clear control context after unrelated commands; reject mixed speech/media volume targets |
| B06 | Checked duration bounds, reject negative values, clarify ambiguous clock/countdown requests |
| B07 | Plugin data watchdog, bounded response reader, bounded cache, explicit plugin teardown |
| B08 | Independent freshness clocks for assist metadata and screenshots |
| B09 | Shared voice answer channel and host command routing, with compatibility fallback for older hosts |
| B10 | Bounded request-stage diagnostics without new copies of message bodies |

## Validation scope

GitHub Actions selects affected tests and dependent consumers. Added regressions
exercise confirmation rejection/timeout/cancellation, final-result handling, AI
submission gating, response-reading limits, ambiguous contacts, misleading message
bodies, brightness semantics, repeated searches, multiple search fields, video
title comparison, goal completion and structural screen fingerprints.

These checks do not replace device tests for microphone/audio timing, notification
access, app-specific recipient headers, third-party media metadata, or changing
YouTube layouts. Unverifiable states stop or ask for clarification. They are not
reported as successful delivery or completion.
