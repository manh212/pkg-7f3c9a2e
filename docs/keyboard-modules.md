# Keyboard plugins (`.mpk`)

The Braille and Vietnamese keyboard implementations live in `keyboard-modules/`
in the companion package repository and are built
independently as `.mpk` plugin packages (`classes.dex` + `assets/` +
`manifest.json`).

The main host APK declares the IME and settings components disabled by
default and loads installed `.mpk` plugins via `PluginManager`,
`PluginAppComponentFactory`, and `PluginFragmentFactory` with:

- Host-version independence (`minHostApi <= PluginManager.HOST_API_VERSION`).
- Direct in-app installation and hot updates without Android's APK installer or
  restarting the application.
- Read-only DEX storage (`setReadOnly()`) for Android 14+ compliance.
- A/B versioned slots (`active` and `previous`) with automatic rollback if a
  newly updated plugin fails to load.

Both repositories build independently: updating the application does not
require rebuilding or reinstalling keyboard plugins, and updating a keyboard
plugin in the companion package repository produces a versioned `.mpk` for publication
without rebuilding the application.
