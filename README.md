# notes-android

**Plain Markdown notes on Android, synced with a folder in your Google Drive.**

![Screenshots: the note list with a conflict where both versions are kept, the editor in the dark theme, the formatted view of a note, and the comparison of two versions](docs/images/screenshots.png)

> [!NOTE]
> **There is no release yet.** The app is for personal use for now. You can build it yourself, but Google sign-in needs your own Google Cloud project. `notes-android` is a working name.

## The idea

- **Your notes stay ordinary files.** Each note is a `.md` or `.txt` file in a Drive folder. Edit it on the phone, or on a computer with any editor.
- **Sync must never lose text.** If a note changed in two places, both versions are kept. Deleted notes go to a trash, not into the void.
- **It works offline.** Notes live on the phone and sync when there is a network.
- **No server, ads or analytics.** Data moves only between the phone and Google Drive.

## Features

- **Editor:** monospace font by default, line numbers, highlight of the current line, undo and redo, search in the note, `- [ ]` boxes that are ticked with a tap, lists continued by Enter. Long lines wrap or scroll sideways.
- **Markdown:** a row of buttons above the keyboard for boxes, lists, headings, indentation and more, light highlighting while you type, and a formatted view for reading.
- **Conflicts:** compare the two versions line by line and keep one of them. The other goes to the trash.
- **List:** search in names and texts, pinned notes, sorting by date or name, comfortable or compact. Pull it down to sync.
- **Safety net:** autosave, a trash and the previous versions of a note, both for 30 days.
- **Sharing:** text from other apps becomes a new note, and a note can be sent to other apps.
- **Quick note** from a widget or the menu of the app icon, and a full screen mode.
- **App lock** with the fingerprint, face or PIN of the phone.
- Light and dark theme, English and Russian, Android 8 or newer.

## How sync stays safe

- A change is detected by comparing the content of the file, never by comparing clocks.
- A missing file is not treated as a deleted one. The app looks for explicit evidence first.
- An incomplete answer from Drive stops the run instead of leading to a wrong decision.
- Before any overwrite, the app checks that the file is still the version it expects.

```mermaid
flowchart TB
    list["Read the state of the Drive folder"]
    list -->|"error or incomplete"| stop["Stop, change nothing"]
    list -->|"complete"| pre["Rule out false conflicts"]
    pre --> table["Compare both sides with the last common version"]
    table -->|"one side changed"| copy["Upload or download"]
    table -->|"both changed"| conflict["Save a conflict copy,<br/>take the Drive version"]
    table -->|"deleted, trashed<br/>or moved"| del["Keep changed text,<br/>trash unchanged"]
    table -->|"unavailable"| ask["Keep the note, ask the user"]
    copy & conflict & del --> check["Re-check the version, then apply"]
```

This is a simplified view. The full decision table and the known limits are in the [specification](docs/SPEC.md#6-sync).

## Progress

- [x] Specification
- [x] [Experiments with the real Google Drive](docs/SPEC.md#4-google-drive-access)
- [x] Sync engine, tested against a simulated Drive with failures
- [x] Drive client, checked against the real Google Drive
- [x] Android app, tried on an emulator with the real Google Drive
- [ ] Independent review
- [ ] **Google Play:** a name of its own, the check of the Drive access by Google, a closed test (postponed)

## Repository

| Path | Contents |
|---|---|
| [`docs/SPEC.md`](docs/SPEC.md) | what the app does and how sync works |
| [`sync-core/`](sync-core) | notes and sync logic in plain Kotlin, with the simulation |
| [`drive/`](drive) | Google Drive client |
| [`app/`](app) | the Android app: storage, Google sign-in, background sync and screens |
| [`docs/google-play/`](docs/google-play) | what publishing would take, with drafts |
| [`experiments/`](experiments/README.md) | scripts that check how Google Drive really behaves |
| [`design/mockups/`](design/mockups) | the first design, as HTML pages |

## Build and test

JDK 21 or newer and the Android SDK are needed.

```sh
./gradlew check                                      # all tests, with 20,000 random sync runs
./gradlew :app:assembleDebug                         # the app
./gradlew :sync-core:test -Psimulation.runs=600000   # a longer simulation
./gradlew :sync-core:test -Psimulation.seed=1889     # one run again, with a log if it fails
```

`./gradlew :drive:realDriveCheck` works with the real Google Drive. It needs the sign-in described in [`experiments/`](experiments/README.md) and changes only a new subfolder of `notes-sync-test`.

## License

[GNU General Public License, version 3](LICENSE). Libraries and fonts keep their own licenses, which the app lists in its settings.

## Credits

The idea was inspired by [Filenotes](https://github.com/sbs20/filenotes-android) by sbs20. This project shares no code with it. The mockups use the Roboto font, licensed under [Apache 2.0](design/mockups/fonts/LICENSE-Apache-2.0.txt).
