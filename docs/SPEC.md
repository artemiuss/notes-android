# Android notes with Google Drive sync: specification

Status: approved 2026-12-29. Section 6 will be refined with the results of experiments E1 and E2. There is no app code yet.
`notes-android` is the working name of the repository, not the name of the app.

## 1. Goal

A simple notes app. Each note is an ordinary `.md` or `.txt` file in a Google Drive folder. Files can be edited on the phone and on a computer, and the app does not impose a format of its own.

**Main requirement: sync never loses text.** When convenience conflicts with keeping text, keeping text wins.

The idea comes from [Filenotes](https://github.com/sbs20/filenotes-android) (GPL-2.0). The code is written from scratch from this specification. Filenotes classes are neither copied nor ported to Kotlin, because that would make the app a derivative work under the GPL.

## 2. Starting point

The `notes` folder on 2026-12-29:

| What | Value | Consequence |
|---|---|---|
| Files | 24 `.md`, 1 `.txt` | both formats are supported |
| Subfolders | none | the first version works with one flat folder |
| Encoding | UTF-8 without BOM | other encodings are read-only |
| Line endings | 16 files CRLF, 9 LF | each file keeps its own style |
| Size | 430 KB in total, largest file 135 KB | full listing and search without an index are fast enough |

On the computer, Google Drive for Windows syncs the folder, so files also change without the app.

## 3. First version

**Included:**
- Google sign-in and folder selection;
- note list with name, beginning of the text, date and sync state, sorted by name or date;
- search in names and text;
- create, edit, rename, delete, autosave;
- app trash with restore;
- offline work;
- sync on open, after an edit, on demand and in the background;
- sync screen with the last run, errors, conflicts and an activity log;
- light and dark themes, font size and typeface, option to hide previews in the list;
- Russian and English.

**Not included:** subfolders, rendered Markdown, attachments and images, Google Docs, automatic conflict merging, a widget, other cloud services. Rendered Markdown is the first candidate for version 1.1, because almost all notes are `.md`.

## 4. Google Drive access

| | Full (`drive`) | Selected folder (`drive.file` + Google Picker) |
|---|---|---|
| Google's classification | restricted | non-sensitive |
| Personal use | works; no verification in Personal mode | depends on E1 |
| Google Play | verification, own domain, privacy policy, demo video, probably a yearly security assessment | much simpler |
| Sees files created on the computer | yes | **unknown, tested in E1** |

The sync code does not know which kind of access is used. Only sign-in and folder selection differ.

### Experiment E1: is `drive.file` enough?

If the user selects a folder in the Picker with `drive.file` access, can the app

1. see files that are already in the folder;
2. see files that Google Drive for Windows or the web UI adds later;
3. edit, rename and trash those files?

The Google Picker also works on a computer, so a short script and a separate test folder are enough. Android is not needed.

A false "yes" would be expensive, so:
- the test files are created through the web UI and Google Drive for Windows, never by the script itself;
- the project is new and the account has never given it `drive` access; the script checks that the token's only scope is `drive.file`;
- both lookup by ID and listing the folder are tested;
- the test is repeated with a new token, with a file added after the folder was selected, and with a file replaced under a new ID.

| Result | Decision |
|---|---|
| "Yes" to all three | use only `drive.file`, for personal use and for Google Play |
| "No" to any | use `drive` for personal use; decide about verification separately before publishing |

### Experiment E2: how does the real Drive behave?

Section 6 depends on these facts, so they are checked before `sync-core` is written:
- whether `md5Checksum` and `headRevisionId` are present for `.md` and `.txt` files uploaded through the web UI and Google Drive for Windows;
- whether the file ID survives an edit in a desktop editor, or the file is replaced by a new one;
- what a lookup by ID returns for a trashed, a moved and a permanently deleted file;
- whether revisions can be listed, and an old one marked "keep forever" and downloaded;
- what happens when a file is created twice with the same pre-generated ID.

E2 needs `drive` access, so it uses a different project from E1. The script only works inside the test folder.

### Google Cloud projects

- **E1:** a separate External project in Testing mode. Authorization expires after 7 days there, which does not matter for a test.
- **E2:** the project of the personal version. This also shows whether Personal mode allows the `drive` scope.
- **Personal version:** Personal mode, sign-in only with the owner's account. The documentation does not say whether it allows an Android client and the `drive` scope, so both must be checked. The fallback is an unverified External project with a warning at sign-in. Also check whether one package name and signing key can be registered in two projects; if not, the personal build gets its own `applicationId` suffix.
- **Google Play:** a separate External project. A Personal project cannot be converted later.

## 5. Structure

| Module | Responsibility | Android |
|---|---|---|
| `sync-core` | sync decisions and the order in which they are carried out | not needed |
| `drive` | Drive REST API v3 requests | not needed |
| `app` | UI, database, files, sign-in, background work | needed |

The sync logic can be fully tested on a computer, without a phone or a network.

Stack: Kotlin, Jetpack Compose, Room, WorkManager, DataStore, OkHttp. minSdk 26, targetSdk at least 36 (a Google Play requirement). Exact versions are pinned when the project is created.

### Storage on the phone

- Text: the file `notes/<noteId>` in the app's private storage. The note name is kept in the database, so renaming does not touch the text and equal names do not collide.
- Writing: temporary file, `fsync`, atomic replacement.
- For each note, the database keeps:
  - `noteId`, name, `driveFileId`, MD5 of the current text;
  - the **base**: name, MD5 and `headRevisionId` of the version on which the phone and Drive last agreed;
  - a mark that the user deleted the note;
  - an unfinished upload: the pre-generated file ID and the MD5 of the text being sent.
- The text MD5 in the database is only a cache. The file and the database are not written in one operation, so the MD5 is recomputed from the file before each sync.
- The database and the notes are excluded from Android backup, so that an old state does not reappear on a new phone.

## 6. Sync

### 6.1. Rules

1. **Clocks take no part in decisions.** A change is detected by comparing the MD5 with the base. Dates are only displayed.
2. **A missing file is not a deleted file.** Explicit evidence is required.
3. **An incomplete listing leads to no decisions.** An error on any page, `incompleteSearch` or an unavailable folder stops the run without changes.
4. **Files are identified by ID,** not by name.
5. **Before any overwrite or deletion,** the app checks that the version is still the one the decision was made for.
6. **Deletion is reversible.** In Drive a file goes to the trash, on the phone to the app trash. The code contains no permanent deletion in Drive.
7. **An edit beats a deletion.** If one side changed the text and the other deleted it, the changed text stays.
8. **An unchanged note is never rewritten,** even if it was opened.

### 6.2. State in Drive

1. Check that the folder is available and not in the trash.
2. Get all pages of the list of non-trashed files in the folder.
3. For each known note missing from the list, request the file by ID.

| State | Evidence |
|---|---|
| Unchanged | the MD5 equals the base |
| Changed | the MD5 differs from the base |
| Trashed | `trashed = true` |
| Moved | the file is available but is in another folder |
| Unavailable | 404: the file was permanently deleted **or** access was lost |

Any other response, including 401, 403, 429 and 5xx, is an error, not a state.

New files are picked up by the `.md` or `.txt` extension, because the MIME type of `.md` depends on what uploaded the file. Google Docs, shortcuts and subfolders are skipped.

### 6.3. Decisions about text

Three checks come first and remove false conflicts:

- The MD5 on the phone and in Drive are equal → update the base, do nothing else.
- The MD5 in Drive equals the MD5 of an unfinished upload → this is our own upload whose response was lost; accept it as the base.
- A known file is trashed or unavailable, and the folder has exactly one new file with the same name → the file was replaced (some desktop editors save this way); link the note to the new ID and treat it as changed in Drive.

| Phone ↓ / Drive → | Unchanged | Changed | Trashed or moved | Unavailable |
|---|---|---|---|---|
| **Unchanged** | nothing | download | move to the app trash | keep, ask |
| **Changed** | upload | **conflict** | create again in the folder | keep, ask |
| **Deleted** | move to the Drive trash | cancel the deletion, download | forget | forget |

When the file exists on one side only, or the two sides are not linked yet:

- a new note on the phone → create it in Drive;
- a new file in Drive → download it;
- new on both sides with the same name and text → link them;
- the same name but different text → keep both, and the note from the phone gets a number.

Additional rules:

- "Ask" means a mark on the note with the choice "delete from the phone" or "upload to Drive again". All other notes sync as usual.
- If one run would remove 5 or more notes from the phone because of Drive, the app asks first.

### 6.4. Conflicts

The text changed on both sides and the results differ:

1. The phone version is durably written as a new note, `Name (conflict, Pixel 8, 2026-12-29 14-03).md`. If a copy of this note with the same MD5 already exists because a run was interrupted, no second copy is created.
2. Only then does the original note get the Drive version.
3. The new note is uploaded to Drive like any other new file.
4. Both are marked in the list until the user has looked at them.

A conflict never overwrites the file in Drive.

### 6.5. Names

The name is compared with the base separately from the text. A change on one side is carried over to the other. If both sides changed it, Drive wins and the previous name is written to the activity log. Drive allows equal names, and the app shows both notes. The app itself does not create duplicates and adds a number instead.

### 6.6. Execution

**Create.** The file ID is requested in advance and saved in the database before the upload. After an interruption, the retry uses the same ID. A 409 response means the file already exists: the app then requests it and compares the MD5.

**Upload a change.** Read the text and its MD5 → check the version in Drive → upload → compare the MD5 in the response → update the base. If the user kept typing in the meantime, the note stays changed and is uploaded next time.

**Download.** To a temporary file → check the MD5 → make sure the note on the phone has not changed → replace.

**Open editor.** All writes go through one place and require the MD5 of the version they started from. If the version is already different, the text from the editor is saved as a conflict copy.

**Known window.** The Drive API has no "update only if unchanged". Between the check and the upload there is a fraction of a second in which someone else's edit can be overwritten. After the upload, the app checks the revision history: if another version appeared between the base and ours, the app saves it as a separate note. Drive usually keeps old revisions for 30 days, and such a revision can only be downloaded after it is marked "keep forever". E2 shows whether this works. If it does not, the window remains a known limitation, and it is decided separately before stage 1.

### 6.7. When sync runs

- when the app is opened and on pull-to-refresh;
- a few seconds after the last edit;
- in the background when there is a network, at most once every 15 minutes (the Android minimum).

Only one run is active at a time. After 429 and 5xx, the pauses between attempts grow. If a new sign-in is needed, the app shows this and keeps working offline. The documentation does not describe getting a token in the background without an open screen, so this is checked at stage 3.

### 6.8. Changing the folder or account

Changing the folder or account is **never** treated as deleting notes. The old link is closed: synced notes are removed from the phone after confirmation, notes that were not uploaded stay, and the app asks what to do with them.

## 7. Editor

- The line-ending style is kept. New notes use LF. If a file has both styles, the first edit uses the prevailing one.
- A BOM and a missing final newline are kept.
- A file that is not UTF-8 or is larger than 2 MB opens read-only.
- In a new empty note, the keyboard appears immediately.

## 8. Privacy

Data moves only between the phone and Google Drive. There is no server of our own, no analytics and no advertising. Texts, note names and tokens are never written to the system log.

## 9. Testing

1. **Decision table:** a test for every cell and every check in 6.3.
2. **Simulation:** a fake Drive, two phones and a "computer" perform thousands of random actions. Failures: a lost connection before and after the response, the app stopped at every step, an incomplete listing, 404, 429, duplicate names.
   - *Nothing is lost:* every text the user saved is in a note, a conflict copy, the app trash or the Drive trash, unless an edit made on top of it replaced it. Drive revision history does not count, because it is purged and can be incomplete. The fake Drive reproduces these limits.
   - *Everything converges:* once edits and failures stop, all devices have the same state.
   - *No needless writes:* a repeated run without changes sends nothing.
3. **Real Drive:** a separate test folder with copies of notes.
4. **Phone:** sign-in, background work, offline mode, stopping the app during sync.

The real `notes` folder is connected only after stage 4 and a separate backup.

## 10. Stages

| No. | What | Done when | Reasoning |
|---|---|---|---|
| 0 | Google Cloud projects, E1 and E2 | the kind of access is chosen, section 6 is corrected by the facts | high |
| 1 | `sync-core` and the simulation | items 1 and 2 of section 9 pass | xhigh |
| 2 | `drive` | `sync-core` works with a real test folder | high |
| 3 | `app` | notes can be read, edited and synced on the phone | high |
| 4 | Use on a copy of the notes | 1–2 weeks without losses | — |
| 5 | Independent review | findings are fixed | Fable 5.2, high |
| 6 | Google Play | separate decision | high |

Stage 6 needs the app's own name and icon, a license, a privacy policy and a developer account. Personal accounts created after 13 November 2023 must run a closed test with at least 12 testers for 14 days in a row.

**The owner:** creates the projects and OAuth clients in Google Cloud, grants access in the browser, tests the app on the phone.

## 11. Agreed decisions

1. **Conflict:** the Drive version stays under the original name, the phone version becomes a copy.
2. **Deleting an unchanged note in Drive** also removes it from the phone, into the app trash for 30 days.
3. **Rendered Markdown** moves to version 1.1.
4. **Subfolders** are not supported in the first version.

## Sources

- [Drive: scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth), [files](https://developers.google.com/workspace/drive/api/reference/rest/v3/files), [files.list](https://developers.google.com/workspace/drive/api/reference/rest/v3/files/list), [files.update](https://developers.google.com/workspace/drive/api/reference/rest/v3/files/update)
- [Drive: uploads and pre-generated IDs](https://developers.google.com/workspace/drive/api/guides/manage-uploads), [trash](https://developers.google.com/workspace/drive/api/guides/delete), [revisions](https://developers.google.com/workspace/drive/api/guides/change-overview), [downloading revisions](https://developers.google.com/workspace/drive/api/guides/manage-downloads)
- [Google Picker for Android and desktop](https://developers.google.com/workspace/drive/picker/guides/desktop-mobile-picker)
- [Authorization on Android](https://developer.android.com/identity/authorization), [WorkManager](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work)
- [Personal mode and Testing](https://support.google.com/cloud/answer/15549945), [verification requirements](https://support.google.com/cloud/answer/13464321), [security assessment](https://support.google.com/cloud/answer/13465431)
- [Google Play: targetSdk](https://support.google.com/googleplay/android-developer/answer/11926878), [closed testing](https://support.google.com/googleplay/android-developer/answer/14151465)
