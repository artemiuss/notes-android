# notes-android

**Plain Markdown notes on Android, synced with a folder in your Google Drive.**

![Screenshots: the note list with a conflict where both versions are kept, the editor with highlighted Markdown in the dark theme, and the comparison of two versions](docs/images/screenshots.png)

## Install

1. Download the `.apk` file from the [latest release](https://github.com/artemiuss/notes-android/releases/latest). Android 8 or newer is needed.
2. Open the file. Android asks whether your browser or file manager may install unknown apps. Allow it; you can take the permission back afterwards.
3. Start writing. Without Google Drive, the app is a local notepad.
4. To sync, tap **Connect Google Drive** and choose a folder, or create one with **New folder**. Notes from the phone are uploaded to it, and the `.md` and `.txt` files in it are downloaded.

> [!IMPORTANT]
> **Google warns that it has not verified this app.** That is true: no verification has been requested. To go on, choose **Go to Notes (unsafe)** and then **Continue**.
> - **The app asks for access to your whole Drive.** Google's narrower permission does not show files that you add from a computer ([tested](docs/SPEC.md#experiment-e1-is-drivefile-enough)). The app lists your folders so that you can choose one, creates a folder only when you ask for it, and then works only with the notes in the chosen folder. The code is open, so this can be checked.
> - **At most 100 people can connect Drive.** This is [Google's limit](https://support.google.com/cloud/answer/15549945) for the whole life of an unverified project. After that, new users can use the app only without Drive.
>
> If you do not want to give this access, do not connect Drive. See also the [privacy policy](https://artemiuss.github.io/notes-android/privacy.html).

> [!WARNING]
> **Uninstalling the app deletes everything that it keeps on the phone:** the notes, the trash and the previous versions. What is in your Drive folder stays there. Notes that are not in Drive are gone, and Android does not back them up or move them to a new phone. The app is young, so keep a backup of your notes in any case.

**Updates:** from version 0.4 on, tap **Check for a new version** in the settings, then **Update**. The app downloads the APK of the latest release from GitHub, checks it and hands it to Android, which asks for your permission the first time. Nothing is downloaded before you tap **Update**. The app can also check once a day; this is off by default. You can as well use [Obtainium](https://github.com/ImranR98/Obtainium) with `https://github.com/artemiuss/notes-android`, or install a newer APK over the old one, without uninstalling the app. Your notes and settings stay.

**Is the APK genuine?** `apksigner verify --print-certs <file>`, from the Android SDK, must show this SHA-256 digest of the certificate:

```
cae6ead29fefca19df323e2e8f92cbfc3dd50bac8dc6cfca36f7ce7f514bdf9b
```

**Help:** the [help page](https://artemiuss.github.io/notes-android/help.html) shows every step with pictures.

**Questions and problems:** [open an issue](https://github.com/artemiuss/notes-android/issues) or write to notes-apk-support@googlegroups.com.

## The idea

- **Your notes stay ordinary files.** Each note is a `.md` or `.txt` file in a Drive folder. Edit it on the phone, or on a computer with any editor.
- **Sync must never lose text.** If a note changed in two places, both versions are kept. Deleted notes go to a trash, not into the void.
- **It works offline.** Notes live on the phone. They sync when you open the app, after an edit, and about every 15 minutes in the background.
- **No server, ads or analytics.** Your notes move only between the phone and Google Drive. Only if you check for a new version or update the app, it also asks GitHub, and these requests have nothing about you or your notes in them.

## Features

- **Editor:** monospace font by default, line numbers, highlight of the current line, undo and redo, search and replace in the note, `- [ ]` boxes that are ticked with a tap, lists continued by Enter. Long lines wrap or scroll sideways. A tap on a link opens it while the keyboard is closed; this can be switched off.
- **Long notes:** drag the scroll bar at the edge of the screen, or open the menu and tap **Go to end** or **Go to beginning**. This also works in the formatted view and in read-only files.
- **Markdown:** a row of buttons above the keyboard for boxes, lists, headings, indentation and more, light highlighting while you type, and a formatted view for reading.
- **Boxes:** move done entries to the end of their list, uncheck all, or delete done entries (never an open one), in the whole note or in the selected lines. Each can be undone.
- **Conflicts:** compare the two versions line by line and keep one of them. The other goes to the trash.
- **List:** size, date and time of each note, search in names and texts, pinned notes, sorting by date or name, comfortable or compact. Pull it down to sync.
- **Fonts:** 23 to choose from, 19 of them monospace, such as JetBrains Mono, Fira Code, Iosevka and Hack, separately for the text and for the list.
- **Saving:** the text is saved by itself every few seconds. When you close a changed note, the app asks whether to keep the changes, unless you have tapped **Save** or switched the question off.
- **Safety net:** a trash and the previous versions of a note, both for 30 days. Changes that you chose not to save are kept there too.
- **Sharing:** text from other apps becomes a new note, and a note can be sent to other apps.
- **A note on the home screen:** a widget with a note of your choice, for example a shopping list whose boxes you can tick there. While the app lock is on, it shows only "Locked".
- **Quick note** from a widget or the menu of the app icon, and a full screen mode.
- **App lock** with the fingerprint, face or PIN of the phone.
- Light and dark theme, and about 60 languages, also from right to left. All but English and Russian were translated by an AI, and no native speaker has read them yet: [corrections](https://github.com/artemiuss/notes-android/issues) are welcome.
- English, Arabic, Chinese (simplified), Hebrew, Hindi, Indonesian, Japanese, Korean, Russian and Vietnamese. Notes can be in any language, also from right to left.

## Limits

- One folder in My Drive, without its subfolders. No shared drives, folders shared with you or shortcuts.
- Text only: no attachments, and images are not shown.
- Files that are larger than 2 MB or not in UTF-8 can only be read. Files larger than 5 MB are not synced.
- Sync needs Google Play services.
- If an editor on the computer still shows an old text and saves it, it overwrites a newer one in Drive. The app cannot prevent that, but keeps the version that it had for 30 days.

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
- [x] Android app; the personal build was tried on an emulator with the real Google Drive
- [x] First public release, 0.3.2, on GitHub
- [x] Independent review
- [ ] **Google Play:** a name of its own, the check of the Drive access by Google, a closed test (postponed)

## Repository

| Path | Contents |
|---|---|
| [`docs/SPEC.md`](docs/SPEC.md) | what the app does and how sync works |
| [`sync-core/`](sync-core) | notes and sync logic in plain Kotlin, with the simulation |
| [`drive/`](drive) | Google Drive client |
| [`updates/`](updates) | the requests to GitHub for a new version, separate from the Drive client |
| [`app/`](app) | the Android app: storage, Google sign-in, background sync and screens |
| [`ci/`](ci) | scripts that check the built app, on an emulator and as a file |
| [`docs/testing.md`](docs/testing.md) | which tests run when, and how to repeat them |
| [`docs/releases/`](docs/releases) | release notes and the checklist for a release |
| [`docs/google-cloud-setup.md`](docs/google-cloud-setup.md) | the Google Cloud project of the public app |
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

GitHub also uses the release build on emulators with Android 8, 11 and 16 and checks the APK: see [Tests](docs/testing.md).

The app builds and runs without further setup, but Google sign-in in your own build needs a Google Cloud project of your own, because Google ties it to the signing key. `-Pnotes.personal` builds the app with the ID `io.github.artemiuss.notes` instead of `io.github.artemiuss.mdnotes`. `-Pnotes.noSelfUpdate` leaves out the look for new versions, the update and the permissions for it, as Google Play demands.

`./gradlew :drive:realDriveCheck` works with the real Google Drive. It needs the sign-in described in [`experiments/`](experiments/README.md) and changes only a new subfolder of `notes-sync-test`.

## License

[GNU General Public License, version 3](LICENSE). Libraries and fonts keep their own licenses, which the app lists in its settings.

## Credits

The idea was inspired by [Filenotes](https://github.com/sbs20/filenotes-android) by sbs20. This project shares no code with it. The mockups use the Roboto font, licensed under [Apache 2.0](design/mockups/fonts/LICENSE-Apache-2.0.txt).
