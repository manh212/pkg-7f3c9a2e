# Independent sound events

The sound theme editor exposes 95 events, excluding the tutorial. The selection library offers 69 recordings, including 14 new recorded material samples. A theme can replace each event independently; dictation, notifications, clock reminders, timers, reader pause/resume, pass-through, guided photography, recording and keyboard defaults no longer share their unrelated list-navigation sound slots.

`complete` denotes success, `navigation_boundary` denotes a navigation limit, and `action_failed` denotes a failed action. Related countdown ticks retain one event for their repeated stages.

The clock, countdown and stopwatch keep existing per-feature custom audio files. The previous stopwatch choice remains the milestone sound. Start and stop have their own new choices. Per-feature files take precedence over the active theme. Keyboard custom files also retain priority; themed defaults are used when no custom file has been selected. Recorder's default sound set follows the active theme, while its other selected effect sets and spoken effects remain explicit choices.

Optional modules call the additive `PluginHostBridge.playSound(String)` API through a cached compatibility lookup. A missing host capability falls back to the module's former audio implementation. A supported but muted event is consumed, so it does not trigger an audible fallback. Existing per-feature sound switches are retained. The launcher wait cue is limited to one event every 1.5 seconds.

Older theme files remain valid. Existing files and independent sound choices are kept. Previously muted parent events migrate to muted new children once, after which each new event can be enabled or disabled independently.

The new built-in defaults and the separate Anh Mai Moc 3 preview theme use recorded materials. No pitch shifting, synthesized instruments or added reverb is used. The preview has 95 cues made from 14 CC0 recordings, with at most two recorded hits per cue. Attribution and source-preview details are in `talkback/src/main/assets/sound-design/CREDITS.md`.

Verification covers independent resource identities, isolated theme replacement/removal, mute migration, theme export, custom timer storage and existing affected behavior. Device listening and event recognition remain phone checks.
