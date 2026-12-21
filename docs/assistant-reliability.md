# Assistant reliability follow-up

This change addresses the expanded audit from 7 December 2026. The audit described
21 concrete control-flow defects and 10 conditional risk groups, rather than 31
independent failures observed on a phone.

## Sound and request lifecycle

The recorder owns the microphone-ready cue and the microphone-closed cue. A
greeting, permission prompt or scheduled restart cannot report that the
microphone is ready before capture starts. Closing capture precedes decoding;
it is distinct from the success, error or cancellation of the requested task.
Cancelling a greeting, denying microphone access and stopping an unopened
recorder restore the screen reader speech suppression owned by that session.
Permission approval has one capture-start owner.

Assistant effects use the shared feedback controller, including sound themes,
individual mute/volume settings and the global sound policy. The sound settings
include the assistant states. Existing greeting sound resources remain compatible
with installed packages but do not add another cue before microphone capture.
Each assistant state also has its own vibration pattern and switch, including
fallback timing, amplitude control and supported haptic primitives.

Host API 13 exposes `AssistantHostCallbacks.reportAssistantEvent(Context, String)`.
The Assistant package reports `processing`, `waiting`, `success`, `error` and
`cancel`; waiting for an answer stops the processing pulse without an error cue.
Terminal reports stop that pulse. Package request tokens reject stale callbacks.
The host retains the legacy effect class, enum and play method for older installed
packages, and the APK ABI gate verifies them after R8 processing. New Assistant
packages require API 13 and verify the callback in the exported SDK before build.

Speech playback completion waits for AudioTrack's playback head to drain all
queued frames, with cancellation and a bounded stalled-device timeout. A finished
write does not mean that the user has heard its final samples. Greetings hand over
to recognition after speech completion; an arbitrary greeting timer cannot cut
active speech short.

The locked conversation retains general-knowledge follow-ups within the same
privacy state. Lock-state transitions clear prior history and assist context.
Clarification retains the original user request for a visible, explicit unlock
handoff. A changed input invalidates that handoff, and delayed execution checks
the active service, lock state and assistant availability again.

Regression coverage belongs to the microphone lifecycle, permission/cancellation,
speech playback progress, sound settings and conversation integration tests. CI
runs these checks; actual acoustic output, microphone handoff and Android device
behavior remain owner validation on the published dev build.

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

## System assistant and combined requests

The assistant requires the host application to be active, unpaused and
licensed. Choosing the application as Android's assistant does not bypass this gate.
Disabling or pausing the screen reader stops the wake service, clears assist
context, cancels native requests and closes the locked-screen conversation UI.
The physical display does not have to stay on.

Information questions no longer need a whitelisted opening phrase. A combined
action and question can finish with `answer` after the action result has passed
native completion validation and a fresh screen comparison. Answers cannot bypass
an unverified send, call, input, or switch state. Both planner modes receive these
rules. Current-information source checks remain enabled.

The system session disables its empty window instead of immediately hiding the
session. Assist callbacks and invocation launch have separate lifetimes. Each
invocation invalidates old text, links, images and Direct Actions. Context expires
automatically, image copies are capped at 1024 pixels on the longer side, password
input text is excluded, and app reference text is matched to its source package.
Reference content and published action names cannot prove task completion.
Screenshots are attached only for explicit screen/image questions and compatible
local models, or the selected cloud endpoint. A cloud model may reject image input;
there is no automatic switch of provider or credentials.

On the lock screen the conversation activity has no screen-action executor or
personal-data tools, clears prior history/context and accepts only answer, ask or
unlock replies. Unlock uses Android's authentication UI. The original user request
can be handed to the executor only after authentication and an explicit button
press. Turning the screen reader off invalidates outstanding replies.

Supported application-published Direct Actions are exposed as non-coordinate
controls for the current source activity. Every invocation requires native
confirmation, rejects stale descriptors and has a cancellable deadline. The app
callback triggers a new screen observation; it does not establish completion.
Confirmation and option requests through VoiceInteractor have bounded accessible
button/voice dialogs; unsupported custom commands are explicitly cancelled.

Wake listening is opt-in, off by default, and requires the default assistant role,
microphone permission, the existing offline dictation package and its Zipformer
model. The default phrase is `Trợ lý ơi`; users can save a two-to-five-word phrase.
A microphone foreground service and persistent stop action identify background
listening. Silence retains only a bounded pre-roll. Speech is segmented on-device;
waiting audio is neither uploaded nor saved. Detection yields the microphone for
recognition, assistant work, speech output and audio call modes. Models are loaded
only for a bounded speech segment. It uses software recognition, not a claim of
hardware DSP wake support or a battery/recognition-accuracy guarantee.

CI regressions cover out-of-list questions, combined answers and cancellation,
Direct Action validation, conversation-only output, stale assist callbacks,
context expiry, bounded images, private input filtering, wake word boundaries,
bounded speech segmentation and refusal to start without the screen reader.
Device validation is still required for lock-screen behavior, microphone handoff,
manufacturer background limits, phrase recognition and actual battery use.

## Complete spoken data responses

The default wake phrase is now `Trợ lý ơi`. Unset preferences and the previous
the previous branded default resolve to this phrase; other saved phrases remain unchanged.
Ordinary weather queries include today's minimum, maximum and rain probability
alongside current conditions. Explicit detailed forecasts still add the following
two days. A new cache key prevents reuse of the earlier compact response.

History reads the launcher's complete current-day `w_otd_list`, rather than its
single-event `w_otd_summary`. Missing or stale lists take the existing lookup path,
which is instructed to read the list and disclose incomplete results. Structured
AI answers allow up to 6000 characters while retaining the overall reply bound.

The shared speech chunk producer rejects missing audio instead of silently
skipping a sentence. Normal and cached playback use their existing speech fallback
on synthesis failure. Incomplete or cancelled synthesis is never saved as a full
WAV, and completion requires playback of every chunk. CI regressions cover complete
weather fields, all 15 cached history events, stale data, long answers, missing
middle audio, cancellation and wake-phrase preference migration. Physical device
speech playback remains an owner validation step.

## Basic questions, settings and packaged speech

Clock, relative Gregorian calendar, battery and charging, current audio levels,
speech rate, brightness, network connectivity and single-operation arithmetic
are resolved before either AI tier. Matching uses bounded question grammars,
accent folding and polite wrappers; message bodies, searches, app launches,
alarms and compound requests are not reinterpreted as status questions. Clock
and calendar answers use the phone's current time zone. Arithmetic uses decimal
numbers and explicitly rejects division by zero. Missing system readings are
reported instead of guessed.

The system conversation resolves clock, calendar and arithmetic without any AI
configuration, including on the lock screen. Device status queries require
unlocking. Its unlocked command path uses the existing direct executor before
conversational AI. A direct command probe cannot start the command-interpretation
AI fallback. Basic queries are also guarded at the task AI entry point. Replies
use AssistantVoiceSpeaker with the screen reader speech fallback.

Assistant settings use four groups on one page: speech, AI, commands and
communication, and system assistant. Rows contain names and current values;
repeated help entries, model notices and the separate system configuration page
are removed. System assistant selection opens Android's voice-input settings,
then default-app settings or general settings if an activity is unavailable.
Wake listening remains off by default, requires microphone permission and an
active screen reader, and keeps the default phrase `Trợ lý ơi`.

Offline Dictation packages contain the verified Vietnamese Zipformer files.
Runtime selection prefers the complete installed package assets and falls back
to a complete legacy download for compatibility. Package installation does not
start a second model download. Removing a legacy model cannot delete package
assets. Assistant recognition is bundled independently in the Assistant package; it has no separate settings row or Offline Dictation dependency.
Assistant speech synthesis voices and optional local AI models remain separate.

CI regression coverage includes question routing without AI, time-zone and date
boundaries, decimal arithmetic, lock-screen limits, fresh battery readings,
packaged model selection, system-settings navigation and AI-picker contents.
Device speech output, OEM settings screens and microphone behavior require the
owner's phone checks.


## Remembered user location

Weather and air-quality questions without an explicit place resolve the user's
current position through the existing location reader when permission and system
location are available. The last valid coordinates remain usable after fifteen
minutes and across restarts, with a timestamp disclosure when a fresh position
cannot be obtained. No city is silently substituted. A named place applies to
that request and never overwrites the user's remembered coordinates. A new
explicit weather question returns to the user location; a conversational date
follow-up retains its named topic.

Current-position questions use the same resolver and address backend, while
named-position questions geocode the requested place. New requests cancel
pending location listeners, stale callbacks cannot answer a later question, and
location data remains unavailable while the phone is locked or the reader is
inactive. Position updates occur on demand, without continuous background
tracking. Regression tests cover persistence, invalid fixes, movement, old-data
disclosure and named-versus-current query routing.


## Assistant recognition ownership and live screen commands

Assistant recognition uses its own installed package assets and the shared
Zipformer implementation compiled into that package. Both local and online task
AI use the same Vietnamese recognizer. Task recording, the system conversation,
app prompts and wake listening use this recognizer without falling back to the
screen reader dictation settings or Android's external recognition activity.
The normal screen reader voice reads responses when the assistant synthesis
voice is unavailable. Speech output and recognition are independent concerns.

The Assistant package's CI verifies the compiled recognizer descriptor and every
bundled model file against the pinned length and SHA-256. The same feature and
token tests run for the Assistant and Offline Dictation packages. The screen
reader's standalone dictation feature keeps its separate package and settings.

Read-screen requests run locally through the accessibility screen capture.
Clickable items are numbered by their visible position; screen reading and
ordinal clicking share the same index, including screens without collections.
The accented click verb `nhấp` cannot become a typing command. Reading includes
static text, excludes password fields, and explicitly reports missing or
truncated content. Item clicks retain the existing confirmation and fresh-node
guards. A changed foreground window invalidates the captured target.

The system assistant closes its conversation activity before executing screen
requests, so that reading and clicking target the user's underlying app. Capture
can use the active root when the window inventory is unavailable. Secure or
inaccessible app content is reported unavailable; the assistant cannot override
Android's restrictions.


## Continuous listening interruption and legacy help removal

A physical touch, motion-down event or recognized gesture ends the active
continuous-listening session. Stopping clears queued recognition restarts,
pending answer listening and the microphone session. The preference remains the
default for the next explicitly started session; it cannot restart the current
session after manual interruption. Manual interruption preserves an open task
form while settling any pending voice-only answer. Synthetic gestures sent by the application are
tracked until completion or cancellation and do not count as user interruption.

The old TalkBack voice-command training page and its page mappings are removed,
as is the help row on the legacy command settings screen. Legacy help intents
open the current assistant settings. The first-use prompt describes starting
recognition and interrupting continuous listening without linking to the deleted
page. Regression tests cover pending restart removal, synthetic-versus-manual
input, removed training mappings and legacy intent handling.


Continuous voice-command sessions prefer the Assistant package recognizer when
that package is installed. A recognition failure never falls back to another
recognizer. Stopping or cancelling invalidates outstanding results and closes
the owned recorder; microphone permission completion returns through the same
recognizer selection. System-assistant entry retains continuous-session behavior
while using the Assistant package. Unmatched speech and recognition timeout
feedback use the concise Vietnamese retry message without a help-page hint.

