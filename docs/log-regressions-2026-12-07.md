# Update, dial-pad and speech-input regressions

The December 7 reports are addressed in the host application and Assistant 23.
Recorder 12 already addresses projection-policy startup failure, duplicate
permission requests and post-recording review delivery in the Data repository.

## Home after an APK update

The Samsung trace shows both the application processes stopped for PACKAGE_UPDATED,
followed by One UI, while Android's default-app screen still marks the application as
selected. Home recovery is armed only for five minutes after an APK update.
It checks the live Home role, installed Launcher, unlocked screen and the active
window before opening the application. Only a visible alternative Home app qualifies;
it does not replace a user-selected default, interrupt the installer, unlock the
phone or pull another application to the background. Recovery is bounded to two
attempts. The diagnostic export records role, component state, resolved Home and
recovery outcome. Device testing must cover installer Done, another app in front,
a changed default, a locked phone and an absent Launcher package.

## Dial-pad labels

Known complete labels for 1/voicemail, 0/plus, star/comma and pound/semicolon are
reduced to their primary key in dialer packages. Exact anchored patterns preserve
ordinary numbers and unrelated descriptions. This changes speech only; click
and long-click actions are unchanged. Unit tests include the Realme Vietnamese
labels and English equivalents.

## Speech input

Host API 16 loads the Assistant's bundled Silero VAD model off the main thread.
It uses speech probability, relative energy and an adaptive noise floor, then
waits two seconds without detected speech before closing capture and recognizing
the request. Audio capture and recognition have separate lifecycle traces.
A user interaction still cancels and discards the pending request.

Host unit coverage includes noisy/quiet transitions, low-level high-confidence
speech, sustained speech, impulses, fragmented PCM, invalid detector output,
endpoint timing and Home recovery policy. Data CI also checks the actual pinned
model's input/output contract and a public speech fixture. Tests do not establish
phone microphone performance or prove that remote call audio is capturable.
