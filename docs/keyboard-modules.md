# Meridian keyboard modules

The Braille and Vietnamese keyboard implementations live in the `keyboard-modules/`
directory in [meridian-data](https://github.com/manh212/meridian-data). The main
repository pins that source as a Git submodule. Check out with submodules initialized.

The build produces the base APK and two signed feature splits for the same application
ID. The base APK can be installed by itself. CI checks the base DEX files and the
Vietnamese lexicon before publishing. It publishes the initial keyboard catalog for
each base version and channel before the corresponding base release.

The store fetches only compatible modules from the data repository. Android validates
the package ID, version code and signature and handles confirmation. The store shows
a revision from each installed split. Uninstalling a split keeps keyboard preferences
and personal dictionaries. Users switch away from an active keyboard before removal.

For a keyboard-only release, commit the keyboard fix in the data repository. Run
**Publish a keyboard update** from `master` and select the published base version code
and channel, the keyboard, its next revision, and the data commit. The workflow
rebuilds against the original base, runs the selected keyboard tests and verifies the
rebuilt base APK contents against the published fingerprint before uploading a new
split. The original source commit and the keyboard revision remain independent.
A keyboard change that alters the base APK requires adjusting the linkage to that
base before publishing a compatible keyboard-only update.

The built-in Meridian updater stages installed keyboard splits with the next
compatible base. Manual installs of a base APK and the first upgrade from a version
that bundled the two keyboards may require reinstalling the keyboards in the store.
The first modular release keeps their existing stored settings.
