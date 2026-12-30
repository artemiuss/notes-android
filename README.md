# notes-android

**Plain Markdown notes on Android, synced with a folder in your Google Drive.**

![Design mockup: note list, editor, sync screen and a conflict where both versions are kept](docs/images/overview.png)

> [!NOTE]
> **There is no release yet.** The app is being tested on a copy of real notes. You can build it yourself, but Google sign-in needs your own Google Cloud project. `notes-android` is a working name.

## The idea

- **Your notes stay ordinary files.** Each note is a `.md` or `.txt` file in a Drive folder. Edit it on the phone, or on a computer with any editor.
- **Sync must never lose text.** If a note changed in two places, both versions are kept. Deleted notes go to a trash, not into the void.
- **It works offline.** Notes live on the phone and sync when there is a network.
- **No server, ads or analytics.** Data moves only between the phone and Google Drive.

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

## Mockups

| Conflict | Sync | Editor | Trash |
|---|---|---|---|
| ![Design mockup: the Drive version and the phone version of a conflicting note in the note list](docs/images/mockup-conflict.png) | ![Design mockup: sync screen with the last run, a note that is not in Drive, a conflict and the activity log](docs/images/mockup-sync.png) | ![Design mockup: editor in the dark theme showing a recipe as plain Markdown text](docs/images/mockup-editor.png) | ![Design mockup: app trash with the reason, days left and a Restore button for each note](docs/images/mockup-trash.png) |

The sources are in [`design/mockups`](design/mockups).

## Progress

- [x] Specification
- [x] [Experiments with the real Google Drive](docs/SPEC.md#4-google-drive-access)
- [x] Sync engine, tested against a simulated Drive with failures
- [x] Drive client, checked against the real Google Drive
- [ ] **Android app** ← next
- [ ] Two weeks of use on a copy of real notes
- [ ] Independent review
- [ ] Google Play, decided separately

## Repository

| Path | Contents |
|---|---|
| [`docs/SPEC.md`](docs/SPEC.md) | what the app does and how sync works |
| [`sync-core/`](sync-core) | notes and sync logic in plain Kotlin, with the simulation |
| [`drive/`](drive) | Google Drive client |
| [`app/`](app) | the Android app: storage, Google sign-in, background sync and screens |
| [`experiments/`](experiments/README.md) | scripts that check how Google Drive really behaves |
| [`design/mockups/`](design/mockups) | HTML sources of the mockups |

## Build and test

JDK 21 or newer and the Android SDK are needed.

```sh
./gradlew check                                      # all tests, with 20,000 random sync runs
./gradlew :app:assembleDebug                         # the app
./gradlew :sync-core:test -Psimulation.runs=600000   # a longer simulation
./gradlew :sync-core:test -Psimulation.seed=1889     # one run again, with a log if it fails
```

`./gradlew :drive:realDriveCheck` works with the real Google Drive. It needs the sign-in described in [`experiments/`](experiments/README.md) and changes only a new subfolder of `notes-sync-test`.

## Credits

The idea was inspired by [Filenotes](https://github.com/sbs20/filenotes-android) by sbs20. This project shares no code with it. The mockups use the Roboto font, licensed under [Apache 2.0](design/mockups/fonts/LICENSE-Apache-2.0.txt).
