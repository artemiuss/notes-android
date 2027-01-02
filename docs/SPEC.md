# Android notes with Google Drive sync: specification

Status: approved 2026-12-29. Section 6 was revised after a design review and after experiments E1 and E2 on the same day. Stages 1 and 2 were finished on the same day, and so was the first complete version of the app (stage 3). The functions planned for version 2 followed on 2026-12-30 as version 0.2.0. Version 0.3.2 is the first one for the public, as an APK on GitHub.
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
- create, edit, rename, delete, autosave;
- app trash with restore;
- previous versions of a note replaced by sync, kept for 30 days;
- offline work;
- sync on open, after an edit, on demand and in the background;
- sync screen with the last run, errors, conflicts and an activity log;
- light and dark themes, option to hide previews in the list, comfortable or compact list;
- font size and typeface of the note text: system monospace (default), JetBrains Mono or sans serif;
- long lines are wrapped or scroll sideways;
- optional line numbers and highlight of the current line in the editor;
- line spacing, automatic indentation of new lines, and switches for automatic capitals and for the keyboard's word suggestions and corrections. Some keyboards show suggestions even when they are switched off, but do not correct words then;
- optionally, the app opens the note that was open last;
- pulling the list down starts a sync;
- search in names and texts, with matches in names first, and search inside a note;
- undo and redo in the editor, `- [ ]` boxes that can be ticked with a tap, lists continued by Enter;
- text shared from other apps becomes a new note, and a note can be shared;
- pinned notes at the top of the list. The mark stays on the phone and does not change the file;
- optional app lock with the phone's own fingerprint, PIN or password. There is no separate password, because forgetting it would cost the edits that are not in Drive yet;
- Russian and English.

**Added in 0.2.0:**
- a formatted view of `.md` notes for reading. It never changes the text and loads nothing from the network: images are shown as their description and address. Only `http`, `https` and `mailto` links can be opened;
- a row of buttons with Markdown characters above the keyboard, which can be switched off. Each press is one step in the undo history;
- a comparison of the two versions after a conflict, and of a previous version with the current text;
- a new note from a widget or from the menu of the app icon. That widget shows no notes, whether the app is locked or not;
- a full screen mode;
- files in old encodings are readable, and a copy in UTF-8 can be edited.

**Added in 0.3:**
- a save button and Ctrl+S, and a question before a changed note is closed. It is on by default and can be switched off, see section 7;
- a tap on a link in the editor opens it, unless the keyboard is open or text is selected. Links are underlined. The option can be switched off, also for the formatted view. The same kinds of links can be opened as there;
- light highlighting of Markdown in `.md` notes while typing: headings, emphasis, code, lists, quotes. It can be switched off. The marks stay visible, the letters keep their size, and nothing of it gets into the file, the clipboard or the undo history;
- 20 more fonts, 17 of them monospaced, all with Russian and Ukrainian letters. Ligatures are off, so that every character stays visible;
- a font for the note list, separate from the one for the text, and optional lines between the notes;
- the size of the file, which can be switched off, and the full date and time of the last change in the list. A note that is synced, waits for the upload or is only on the phone has just an icon; other states are also written out.

**Added in 0.4:**
- replacing in a note: one match or all of them, see section 7;
- tools for the boxes of a note: move done entries to the end of their list, uncheck all, delete done entries, see section 7;
- a widget that shows one chosen note, with boxes that can be ticked on the home screen, see section 7. There can be several, with the same or different notes;
- a new folder in Google Drive from the choice of the folder, also in My Drive itself, see section 4;
- a check for a new version on GitHub, by a button or, if switched on, once a day, and an update from within the app, see section 8;
- about 60 languages, translated by an AI and not yet read by native speakers, and texts from right to left, see section 7.

**Not included:** subfolders, attachments and images, Google Docs, automatic conflict merging, other cloud services.

## 4. Google Drive access

| | Full (`drive`) | Selected folder (`drive.file` + Google Picker) |
|---|---|---|
| Google's classification | restricted | non-sensitive |
| Personal use | works; Personal mode needs no verification | not usable, see E1 |
| Google Play | verification, own domain, privacy policy, demo video, probably a yearly security assessment | much simpler |
| Sees files created on the computer | yes | **no**, shown by E1 |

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
| "Inconclusive" to any, with no "no" | fix the cause and repeat the experiment |
| "No" to any | use `drive` for personal use; before publishing, decide separately whether to go through verification |

**Result on 2026-12-29: `drive.file` is not enough.** The app could open the selected folder itself and create a file in it. It could neither list, read, edit, rename nor trash any other file in the folder, whether the file was there before the selection or was added later, and whether it came from the web UI or from Google Drive for Windows.

**Decision:** the app uses `drive`, in the personal and in the public build. Before publishing on Google Play, it is decided separately whether to go through verification.

### Experiment E2: how does the real Drive behave?

Section 6 depends on these facts, so they are checked before `sync-core` is written:
- whether `md5Checksum` and `headRevisionId` are present for `.md` and `.txt` files uploaded through the web UI and Google Drive for Windows;
- whether the file ID survives an edit in a desktop editor, or the file is replaced by a new one;
- what a lookup by ID returns for a trashed, a moved and a permanently deleted file;
- whether revisions can be listed, and an old one marked "keep forever" and downloaded;
- what happens when a file is created twice with the same pre-generated ID;
- what Google Drive for Windows does when an editor on the computer saves over a version that changed in Drive in the meantime.

E2 needs `drive` access, so it uses a different project from E1. The script only works inside the test folder.

**Results on 2026-12-29:**

| Question | Answer |
|---|---|
| `md5Checksum` and `headRevisionId` | present for every `.md` and `.txt` file, from the web UI and from Google Drive for Windows |
| CRLF | downloaded bytes are identical to the file on the computer |
| File ID after a save on the computer | kept when the file is rewritten in place, replaced by renaming, or deleted and created again at once. If the deletion syncs before the new file appears, the new file gets a new ID (seen in E1) |
| Lookup by ID | trashed: `trashed` and `explicitlyTrashed`; parent folder trashed: only `trashed`; moved: the new parent; permanently deleted: 404 |
| Revisions | a foreign revision could be downloaded without "keep forever". Setting the mark worked, removing it was refused |
| Order of revisions | **not reliable:** in one case the current text was listed before an older one |
| Second creation with the same ID | 409, no duplicate, the first text stays |
| Stale save on the computer | the file in Drive is overwritten without a warning or a conflict copy, whether or not the computer had already received the newer text. That text stays only in the revision history |

The scripts did not check saves from the owner's own editor.

### A new folder

The choice of the folder can also create one, in the folder that is shown or in My Drive itself. The new folder is then opened, but only "Use this folder" connects it.

- **Never two folders.** Like a new note (6.6), a folder gets its ID in advance. The account, the parent folder, the ID and the name are saved before the request. After a lost answer or a restart, the next attempt in the same place uses the same ID, for which Drive makes one folder at most: a 409 means that it was made. If it is in the trash or in another place now, a new one is made. If the user has changed the name in the meantime, the folder that was made is offered first.
- **Same name.** Drive would allow it. The app looks at the list right before the creation and offers to open the existing folder. Upper and lower case count as the same, as on Windows.
- **Names** are cleaned like the names of notes, because Google Drive puts the folder on the computer as well.
- **My Drive** is asked for its real ID, which is then used as the parent.
- **Nothing happens by itself:** a request that was running when the app was stopped is not sent again until the user taps "Create". The app does not rename or delete folders, so one that is not needed has to be removed in Drive.

`./gradlew :drive:realDriveCheck` checks this in the test folder: the creation, the second one with the same ID, the list, and the ID of My Drive, which it only reads. It passed on 2026-12-30. An ID stays in use while its folder is in the trash.

### Google Cloud projects

- **E1:** a separate External project in Testing mode. Authorization expires after 7 days there, which does not matter for a test.
- **E2:** the project of the personal version. Personal mode allows the `drive` scope with a Desktop client.
- **Personal build:** the project of E2 in Personal mode. Only the owner's account can sign in.
- **Public build:** an External project with the status "In production" that Google has not verified. Users see a warning at sign-in, and at most 100 people can connect Drive over the lifetime of the project. It was created on 2026-12-30, and no verification was requested. [Record](google-cloud-setup.md).
- **Google Play:** postponed. It needs the verification. A Personal project cannot be converted later.

Google accepts an app ID with a signing key in one project only, and both builds are signed with the same key. They therefore have different app IDs:

| Build | App ID | Project |
|---|---|---|
| public (default) | `io.github.artemiuss.mdnotes` | External |
| personal (`-Pnotes.personal`) | `io.github.artemiuss.notes` | Personal mode |

For Android these are two apps. They can be installed side by side, each with its own notes and settings, and neither updates to the other.

## 5. Structure

| Module | Responsibility | Android |
|---|---|---|
| `sync-core` | sync decisions and the order in which they are carried out | not needed |
| `drive` | Drive REST API v3 requests | not needed |
| `updates` | asks GitHub for the latest release and downloads it | not needed |
| `app` | UI, database, files, sign-in, background work | needed |

`app` connects the other modules; `sync-core` depends on none of them. `updates` depends on none of them either, so the code that talks to GitHub cannot see the notes, the account or the token for Drive.

```mermaid
flowchart LR
    subgraph phone["Android phone"]
        app["app<br/>UI, database, files,<br/>sign-in, background work"]
        core["sync-core<br/>sync decisions"]
        drive["drive<br/>Drive REST API requests"]
        app --> core
        app --> drive
        updates["updates<br/>new versions"]
        app --> updates
    end
    github["GitHub releases"]
    updates -->|"only if the user wants it"| github
    folder[("Google Drive folder<br/>.md and .txt files")]
    subgraph pc["Computer"]
        desktop["Google Drive<br/>for Windows"]
        editor["Any text editor"]
        desktop <--> editor
    end
    drive <--> folder
    folder <--> desktop
```

The sync logic can be fully tested on a computer, without a phone or a network.

Stack: Kotlin, Jetpack Compose, Room, WorkManager, DataStore, OkHttp. minSdk 26, targetSdk at least 36 (a Google Play requirement). Exact versions are pinned when the project is created.

### Storage on the phone

- Texts are stored in the app's private storage as files named by the MD5 of their content. A stored text is never changed: an edit adds a new file. Notes, the app trash and previous versions refer to texts by MD5.
- Saving: write the text to a temporary file, `fsync`, rename, then commit one database transaction that refers to it. The transaction is the moment at which a change is saved, so a crash can leave an unused text behind but never a half-made change. Unused texts are removed later.
- The database uses a rollback journal with `synchronous=FULL`. The Android default (WAL with `NORMAL`) can lose the last saved change after a power cut.
- A damaged database file is kept, and the app reports the error. The Android default is to delete it, and an empty database would make the app treat every text as unused.
- When a text is read, its MD5 is checked. A damaged text is never uploaded.
- For each note, the database keeps:
  - `noteId`, name, MD5 of the current text;
  - the Drive file ID and the **base**: name, MD5 and `headRevisionId` of the version on which the phone and Drive last agreed;
  - a mark that the user deleted the note;
  - an unfinished request: a creation (file ID and the MD5s sent), an update (the MD5 sent and the revision IDs that existed before it) or a move to the Drive trash. An update is cleared only after the history check in 6.6.
- The database and the notes are excluded from Android backup, so that an old state does not reappear on a new phone.

### Drive client

Observed on the real Drive on 2026-12-29 with `./gradlew :drive:realDriveCheck`:

- Drive accepts an upload to a file in the trash, and the file stays there. This is why 6.3 treats such an edit as not uploaded.
- Drive accepts a new file in a folder that is in the trash. Right after that, the file itself is not reported as trashed, and neither is a file moved there. The state of the folder is therefore always requested directly.
- Drive takes the type of a file from its last upload, so an update of a `.txt` file has to send `text/plain` again.

A read is repeated after temporary errors. A change whose outcome is unknown is never repeated by the client; the next steps of sync find out what happened. Texts are limited to 5 MB.

## 6. Sync

### 6.1. Rules

1. **Clocks take no part in decisions about texts.** A change is detected by comparing the MD5 with the base. Dates are only displayed. Time only ends what would otherwise never end: saved texts are kept for 30 days, and an old file is waited for just as long (6.6).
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
4. Check the folder again. If it is now unavailable or in the trash, stop the run.

| State | Evidence |
|---|---|
| Unchanged | the MD5 equals the base |
| Changed | the MD5 differs from the base |
| Trashed | `explicitlyTrashed = true` |
| Moved | the file is available but is in another folder |
| Unavailable | 404: the file was permanently deleted **or** access was lost |

Any other response, including 401, 403, 429 and 5xx, is an error, not a state. A file in the folder with `trashed = true` that was not trashed explicitly means that the folder itself was trashed, and the run stops. A file that was moved elsewhere counts as moved, even if its new folder is in the trash.

A known file that gets another extension in Drive keeps syncing under its new name; other phones do not pick it up.

New files are picked up by the `.md` or `.txt` extension, because the MIME type of `.md` depends on what uploaded the file. Google Docs, shortcuts and subfolders are skipped.

### 6.3. Decisions about text

Before the table is used, these checks run in this order:

1. **Unfinished creation.** The file is matched by its saved ID. If it exists, the note is linked to it with the sent text as the base. A 404 for such an ID means "not created yet", not "unavailable".
2. **Unfinished update.** The history check from 6.6 runs first. If the MD5 in Drive equals the MD5 that was sent, this is our own upload whose response was lost, and it becomes the base. If the file has left the folder since, the base stays as it was: the edit counts as not uploaded, so the note stays on the phone.
3. **Same text.** If the note is not marked as deleted, the file is in the folder and both MD5s are equal, update the base; the text needs nothing else.
4. **Replaced file.** Some desktop editors save by deleting a file and creating a new one. If a known file is trashed, exactly one known note had that name in its base, and the folder has exactly one new file with the same name, link the note to the new ID and treat it as changed in Drive. An unavailable file is never matched this way, and neither is a note marked as deleted, because the deletion would then hit the new file.

| Phone ↓ / Drive → | Unchanged | Changed | Trashed or moved | Unavailable |
|---|---|---|---|---|
| **Unchanged** | nothing | download | move to the app trash | keep, ask |
| **Changed** | upload | **conflict** | create again in the folder | keep, ask |
| **Deleted** | move to the Drive trash | cancel the deletion, download | forget | forget |

When a phone note and a Drive file are not linked yet:

- a new note on the phone → create it in Drive;
- a new file in Drive → download it;
- new on both sides with the same name and text → link them;
- new on both sides with the same name but different text → keep both; the note from the phone gets a number.

Additional rules:

- "Ask" means a mark on the note with the choice "delete from the phone" or "upload to Drive again". All other notes sync as usual.
- If one run would remove 5 or more notes from the phone because of Drive, the app asks first. "No" keeps the notes and creates them in Drive again. The answer covers only the notes that were shown.
- A deletion is carried out only if the note still has the text that the user has seen. Otherwise nothing is deleted, and the app says that the note was changed. This is also true for "Don't save" in a new note and for "Keep this version" in a comparison, where neither of the two notes may have changed.
- "Delete from the phone" never touches the file. If the access to the file returns later, the phone downloads it as a new note. Once a sync has seen that the access is back, the question is settled, and an old answer deletes nothing.
- If a cancelled deletion is about to download a new text, and the deleted note had an edit that was never uploaded, that edit is first saved as a separate entry in the app trash.
- Restoring a note from the app trash creates a new note without a link to the old file. If the deletion was never sent to Drive, restoring only takes it back.

### 6.4. Conflicts

The text changed on both sides and the results differ:

1. The Drive version is downloaded and stored.
2. In one transaction, the phone version becomes a new note, `Name (conflict, Pixel 8, 2026-12-29 14-03).md`, and the original note gets the Drive version. An interruption therefore leaves either both changes or neither, and never a second copy.
3. The conflict copy is uploaded to Drive like any other new file.
4. Both notes are marked in the list until the user has looked at them. "Keep this version" in the comparison settles the conflict too. If the app has to say something about the file of a marked note in the meantime, for example that it is unavailable, that is shown first, and the mark comes back afterwards.

A conflict never overwrites the file in Drive.

### 6.5. Names

The name is compared with the base separately from the text. A change on one side is carried over to the other. If both sides changed it, Drive wins and the previous name is written to the activity log. Drive allows equal names, and the app shows both notes. The app itself does not create duplicate names: it adds a number instead. It also keeps the `.md` or `.txt` extension when a note is renamed.

The name is stored before it is sent. If the response is lost, the next run recognizes it in Drive as the phone's own, and a name that the user has chosen since then is not replaced by it.

### 6.6. Execution

**Create.** The file ID is requested in advance and saved in the database before the upload. After an interruption, the retry uses the same ID. A 409 response means the file already exists. In that case the app requests the file and compares the MD5.

**Upload a change.** Read the text and its MD5 → check the version in Drive → upload → compare the MD5 in the response → update the base. If the user kept typing in the meantime, the note stays changed and is uploaded next time.

**Download.** To a temporary file → check the MD5 → make sure the note on the phone has not changed → save the current text as a previous version → replace. Previous versions are kept on the phone for 30 days, counted in days on which the app ran, so that a wrong clock cannot remove them early. The app trash works the same way. This matters when an editor on the computer still has an old text open and saves over an edit made on the phone: to the app, that looks like an ordinary change in Drive.

**Changed in the meantime.** If a note or its file is no longer as it was when the decision was made, nothing is done with it, and the app makes another pass, at most three in one run. A note that the last pass leaves undone for this reason, or whose download never matches its MD5, counts as a failure: the result and the activity log say so.

**Trash a file in Drive.** Check the version → trash → compare the MD5 and the folder in the response. If the file was changed or moved in between, take it out of the trash and decide again.

**Open editor.** All writes go through one place and require the MD5 of the version they started from. If the version is already different, the text from the editor is saved as a conflict copy, and the editor continues in that copy. If the note has been moved to the app trash in the meantime, the text is saved as a new note, and the editor continues there.

**Known window.** The Drive API has no "update only if unchanged". Between the check and the upload there is a fraction of a second in which someone else's edit can be overwritten. The app therefore lists the revision IDs before the upload and again after it, including when the response was lost. A new revision that is not ours is a foreign edit, and the app saves its text as a separate note, `Name (recovered, 2026-12-29 14-03).md`, once per MD5. It is not saved again only if this note itself still has it, as its text or in the app trash, or another recovered note does. The same text in any other note is no reason: that note may change at any time. The order of the list is not used, because E2 showed that it is not reliable. The "keep forever" mark is not used either: it was not needed for the download and could not be removed. Two exceptions:

- If the upload never arrived, nothing was overwritten, and nothing is saved.
- If there are several such texts, most of them are later saves made after a lost response, and nothing shows reliably which one was overwritten. They are all kept on the phone for 30 days as overwritten versions, and the note is marked. If the note itself was deleted, one of them becomes the recovered note and has the others as its versions. A separate note for each would flood the folder.

An overwritten text that is in the file again at that moment gets no note of its own, but is kept as an overwritten version, because the file may change before it is downloaded.

If the file becomes unavailable before this check, the user may answer "Upload again" or "Delete from phone", or may have deleted the note. The app then goes on looking for the old file for up to 30 days, which is about how long Drive keeps old versions, and saves the overwritten edit if the access returns. After that, or if the folder is changed, it gives up and writes this to the activity log.

If Drive refuses to return such a text, the note waits and the app asks again in the next runs. After 5 refusals it gives up and shows this on the sync screen.

**Problems with one note.** A refusal for one file does not stop the others. A lost connection or a server error may also concern only one file, so the run goes on, but stops after 3 such errors.

### 6.7. When sync runs

- when the app is opened and on pull-to-refresh;
- a few seconds after the last edit. While the editor would still ask about the changes (section 7), an edit does not start a sync by itself; it does after the answer, or when the user leaves the app;
- in the background when there is a network, at most once every 15 minutes (the Android minimum).

Only one run is active at a time. After 429 and 5xx, the pauses between attempts grow. If a new sign-in is needed, the app shows this and keeps working offline. The documentation does not describe getting a token in the background without an open screen, so this is checked at stage 3.

A widget does not start a sync by itself and does not wake the phone. It changes when the note does, which only happens while the app or a sync is running.

### 6.8. Changing the folder or account

Changing the folder or account is **never** treated as deleting notes. Notes always leave the phone through the app trash. The old link is closed. Before removing anything, the app checks each file in Drive: the old folder may no longer exist, and the phone may hold the last copy. The old folder itself is looked at before and after the files, because files of a folder that has just gone to the trash still look as if they were there. Notes whose current text is confirmed in Drive are removed from the phone after confirmation. All other notes, including those whose file cannot be checked, are treated as not uploaded: they stay, and the app asks what to do with them. A sync may bring more notes of the old folder while the user reads the question. They are checked in the same way when the folder is changed, so that they do not end up in the new folder.

The answer is about the notes that were shown. Those that were listed as not uploaded are treated as the user has chosen, even if a sync has uploaded them since. If any other note would now be uploaded to the new folder, because it is new, was changed or is no longer confirmed in Drive, the folder is not changed: the app shows the new state and asks again. Without a new folder, as when signing out, such a note simply stays on the phone.

An unfinished upload or deletion is checked first (6.6), because after the change nothing would look for an edit it hit. If the check is impossible, for example without a connection, the folder is not changed. If the user cannot sign in to the old account any more, the app explains this and lets them continue without the check.

## 7. Editor

- The line-ending style is kept. New notes use LF. If a file has both styles, the first edit uses the prevailing one.
- A BOM and a missing final newline are kept.
- A file that is not UTF-8 or is larger than 2 MB opens read-only.
- The encoding of a file that is not UTF-8 is a guess: UTF-16 by its mark, otherwise Windows-1251 or Windows-1252, depending on whether the letters above 127 stand side by side. Because a guess can be wrong, the app never writes such a file. On request it makes a copy in UTF-8 as a new note.
- In a new empty note, the keyboard appears immediately.

**Saving and the question.** The text is saved on the phone by itself: a second after the last key, and at least every 5 seconds while the user types. This is the safety net and does not depend on the question.

- By default, the app asks "Save the changes?" when a note is closed whose text differs from the one the user last agreed to. That is the text from when the note was opened, from the last tap on "Save", or from the last sync that changed the open note.
- "Don't save" gives the note that text and its date back. The discarded text is kept under "Previous versions" for 30 days, and the message offers to undo the choice. A new note that was never saved with the button goes to the app trash instead. If the discarded text cannot be kept, nothing changes and the note stays open.
- The question controls the text of the note, not what Drive may see. Changes are not sent at once while the answer is open, but a sync that runs for another reason uploads what has been saved by itself, and leaving the app sends it too. If the changes had already reached Drive, "Don't save" uploads the text from before again.
- If the app is stopped in the meantime, the text that was saved by itself stays, and there is no question the next time.

**Replacing.** "Replace in the note" in the menu opens a second row below the search.

- What is found and replaced is what the search shows: upper and lower case are the same, and matches do not overlap. The replacement is inserted exactly as it was entered. There are no patterns.
- New text is not searched again, neither by "All" nor when one match is replaced after the other. Both ways give the same text.
- "All" is one step in the undo history. The message says how many places really changed and offers to undo it, as long as nothing else has changed the text.
- A replacement that would make the note larger than 2 MB is refused, because the note could only be read after that.

**Boxes.** If the note has boxes outside of code, the menu has tools for them. They work on the entries that begin in the selected lines, or on the whole note if nothing is selected. Each is one step in the undo history, and its message offers to undo it.

- A box is what a tap can tick. Boxes in quotes and in fenced code are left alone. If the highlighting and the formatted view disagree about what is code, both are believed.
- An entry includes the lines below it that are indented by at least two columns more than its marker. Text with less indentation is not a part of it, although Markdown would join it with the entry: in a plain text it does not look like that, and "Delete" must not take it.
- A list is a row of entries with the same indentation and the same kind of marker. Any other text ends it. So does a blank line, unless there is one between all entries.
- "Move done entries to the end" changes only the order of whole entries. Nested lists are sorted in the same way, and each stays in its entry. Blank lines keep their places, and numbers are not changed.
- "Delete done entries" never deletes an open box. A done entry with an open one inside, at any depth, stays with its text, and only the done entries inside of it that have no open ones are deleted. Here, an open box in a quote counts too, and so does one that only the highlighting or only the formatted view takes for code. All else inside of a done entry is deleted with it: text, code and entries without a box. Of the blank lines around it, those on one side go too. If nothing can be deleted because of open entries, the message says so.
- An entry with a block of code that does not end inside of it is neither moved nor deleted.

**Languages and scripts.** The language of the app decides the layout of the screens. The direction of a text depends on its own letters, so an Arabic note looks right in the English app and the other way round.

- The first letter of a line decides on which side it begins, as everywhere on Android. The x of a ticked box does not count, or the line would change its side with every tap. Before Android 10 it does count in the editor, because the app cannot change it there, and so it does in the view of a previous version. Lines without letters go with the first letter of the note.
- Without wrapping, all lines stand on one side, the one of the first letter of the note. Android would put lines in the other direction at the far end of a very wide page, where nobody finds them. Of a long line in the other direction, the end is seen first.
- In the formatted view, a quote, a table or an entry of a list with all that is inside it has one side. Code is always written from left to right there. In the editor, code follows the rule for lines, so in an Arabic or Hebrew note a line with nothing but a bracket stands on the right, and the bracket is mirrored. The text itself does not change.
- Line numbers are always on the left, in the editor and in the comparison: a note can have lines in both directions.
- Names and beginnings of notes are read in their own direction, but all entries of a list on the screen begin on the same side.
- The arrows for undo and redo and for the indentation are turned round in Arabic and Hebrew. Android itself does not turn those for undo in its own menus, but its newer icons for apps do, and the arrow for "Back" beside them is turned round as well.
- Numbers and dates have the digits that Android uses for the language. Line numbers have those of the computer.
- The search also finds other ways to write the same letters if what was entered is not there: accents as separate signs, as files from a Mac have them, and letters of full width as in Japanese texts. The text is not changed for this, and what is replaced is exactly what is shown.
- A long text is never cut inside a letter: not between a letter and its accents or vowel signs, and not inside an emoji.

**Other rules.**

- Android can show the app twice, for example in two windows. Both show the same text of a note, also while one of them is used for typing.
- Undo goes back to the last sync that changed the open note, not further. Otherwise it could bring back a text that Drive has already replaced.
- Texts from other apps are saved as a new note at once, before the editor opens and even while the app is locked.
- The two versions of a conflict find each other by their names, because nothing else links them, also on another phone. After renaming one of them there is nothing to compare. "Keep this version" only moves the other note to the trash.
- The app lock hides the notes, it does not encrypt them. The app asks again after more than a minute away.

### A note on the home screen

The widget shows the name and the text of one note with light formatting. A tap on a box ticks it, a tap elsewhere opens the note, and "+" begins a new one. Android's own `RemoteViews` are used instead of Jetpack Glance: Glance would be one more dependency for a single list, sends its updates through WorkManager, which leaves it open when a widget is really hidden, and uses the same `RemoteViews` underneath.

**A tap on a box is an edit like any other.** It goes through the editor session of the note, or a new one that ends right after it, and needs the version it started from (6.6). Unlike a typed text, a tick is worth nothing without its note: if the note was changed or deleted during the write, there is no conflict copy and no new note, and nothing is ticked.

- The home screen can show an older text than the note has. The tap therefore says which text the user saw and where the box was in it. The app looks for that line in the current text: everything above it or everything below it must be the same, apart from ticks. For the first and the last line that can mean nothing at all, so if the text was changed, their words must not repeat in it. If the line cannot be found with certainty, nothing is ticked, and the widget shows the current text and says that the note was changed.
- A tap sets the state that the user wanted and does not switch the box back and forth, so the second of two quick taps on one box changes nothing.
- The widget shows a tick only when it is saved. If that fails, for example because the disk is full, the box stays as it was, the widget says so, and nothing is saved later by itself.
- Nobody is asked about a tick, and "Don't save" in an open editor does not take it back. The undo button of that editor does. Only if the entry itself was written or changed since the last answer, "Don't save" gives it back as it was before, without the tick, or removes it.
- If the note was deleted, a tap does not bring it back. A note restored from the app trash returns to its widget, even if it gets a new ID.
- Files that the app must not write can be read in the widget, but not ticked.

**App lock.** Everybody who holds the phone sees the home screen, so while the lock is switched on, a widget shows only "Locked", without name and text. Being unlocked inside the app makes no difference. When the lock is switched on, the widgets are hidden first, and only then is the setting stored. If the setting cannot be read, the widgets are locked. The screen on which a note is chosen asks for the unlock too. The widget asks not to be offered for the lock screen of the phone.

**Limits.** All lines go to the home screen in one call, whose size Android limits. The widget shows at most 100 lines and 6,000 characters, and its last line says that the note goes on in the app. Before Android 12, the home screen fetches the lines one by one from a service that only the system may use.

Which widget shows which note is stored only on this phone and is not in the backup. On a new phone, a restored home screen asks for the note again.

## 8. Privacy

Notes move only between the phone and Google Drive. The only other requests go to GitHub, and only if the user checks for a new version or updates the app. There is no server of our own, no analytics and no advertising. A tap on a link hands its address to the browser or the e-mail app. A widget with a note hands the name and the text of that note to Android and to the app that shows the home screen; without such a widget, neither gets anything. The [privacy policy](https://artemiuss.github.io/notes-android/privacy.html) says this for users. Texts, note names and tokens are never written to the system log.

### New versions

"Check for a new version" asks `https://api.github.com/repos/artemiuss/notes-android/releases/latest`. "Check once a day" does the same when the app is opened, at most once in 24 hours; without a connection it tries again the next time. It is off by default, and it does not run in the background.

- **What GitHub gets:** the IP address, the fixed user agent `notes-android` and nothing about the installed version, the phone or the user. The versions are compared on the phone. There are no cookies, no redirects and no account.
- **What the app takes from the answer:** the tag, and the size and checksum of the APK. The tag must be `v` and a version, and the addresses of the release page and of the APK are made from it. Numbers are compared as numbers, a pre-release is not offered, and any other answer is reported as unexpected.
- **What happens then:** the app shows the version, a button "Update" and one that opens the page in the browser. Without a tap on "Update", nothing is downloaded. After the daily check, the list shows the version until the user taps one of the two buttons, and not again for this version.
- **The personal build** has another app ID, so a release cannot update it. It says so and never asks GitHub.

### Update from within the app

1. **Permission.** Android wants to know from the user whether this app may install apps. If not, the app leads to that setting before it downloads anything, and goes on when the user comes back. Some Android versions end the process at that moment, so the wish is kept for 10 minutes.
2. **Download.** GitHub is asked again for the latest release. The release must have exactly one file `notes-<version>.apk` with a SHA-256 checksum and at most 50 MB. On a network that may cost money, the app names the size and asks. Every address must be `github.com` or `release-assets.githubusercontent.com` over HTTPS, also after a redirect. An interrupted download starts again from the beginning; the file has about 6 MB.
3. **Checks.** Size, checksum, app ID, version name, a higher version code, and the same signing certificate as the installed app. The checksum comes from the same place as the file, so it finds damage but not a stranger who controls the release. **The certificate protects against that,** and Android checks it once more. Any mismatch deletes the file.
4. **Installation.** Android gets the file through `PackageInstaller`, and the copy in the cache is deleted. Then all open texts are saved; if that fails, the update stops. Android closes the app without a further word, so nothing may be left to do after this point. All this happens while a dialog covers the app: nobody can type any more. If the app is in the background or locked, it waits. "Cancel" and Back give the session up. Up to Android 11, that has no effect once the user has agreed to the question, so the dialog stays until Android has ended the session.
5. **Confirmation.** Android 12 and newer may do without it for an app that updates itself. Whether they do is their decision, so the app is always ready to show the question. A refusal changes nothing.
6. **Afterwards** the user opens the app again. Android does not allow it to open itself. Files and sessions that a crash has left behind are removed at the next start.

The code, the texts and the permissions `REQUEST_INSTALL_PACKAGES` and `UPDATE_PACKAGES_WITHOUT_USER_ACTION` are in `app/src/selfUpdate`. `-Pnotes.noSelfUpdate` builds the app without them and without any look at GitHub, for Google Play. The personal build does not have them either.

## 9. Testing

1. **Decision table:** a test for every cell and every check in 6.3.
2. **Simulation:** a fake Drive, two phones and a "computer" perform thousands of random actions. Failures: a lost connection before and after the response, the app stopped at every step, an incomplete listing, 404, 429, duplicate names.
   - *Nothing is lost:* every text the user saved is in a note, a conflict copy, a previous version, the app trash or the Drive trash, unless an edit made on top of it replaced it. Drive revision history does not count, because it is purged and can be incomplete. The fake Drive reproduces these limits.
   - *Review scenarios:* each problem found in the design review is a named test: a deletion over an unsent edit, a lost response to a creation or an update, a folder trashed during a run, a restore from the trash, a replaced file, equal names, an editor open while its note changes or is trashed, a stale save on the computer, and a folder change when the old folder is gone.
   - *Nothing without consent:* a note is uploaded to a new folder, leaves the phone or goes to the Drive trash only as the user was told.
   - *Everything converges:* once edits and failures stop, all devices have the same state.
   - *No needless writes:* a repeated run without changes sends nothing.
   - *The editor tells the truth:* after random typing, undo, answers, ticks, deletions and syncs during slow or failing writes, the disk has what the screen shows, and the editor says so.
3. **Real Drive:** a separate test folder with copies of notes.
4. **Phone:** sign-in, background work, offline mode, stopping the app during sync, and the update within the app ([steps](releases/README.md#try-the-update-within-the-app)).
5. **Release build:** CI uses it on emulators like a person and updates to it from the last release. The note and the settings must still be there. [Details](testing.md).

The real `notes` folder is connected only after a separate backup.

## 10. Stages

| No. | What | Done when | Reasoning |
|---|---|---|---|
| 0 | Google Cloud projects, E1 and E2 | the kind of access is chosen, section 6 is corrected to match the findings | high |
| 1 | `sync-core` and the simulation | items 1 and 2 of section 9 pass | xhigh |
| 2 | `drive` | `sync-core` works with a real test folder | high |
| 3 | `app` | notes can be read, edited and synced on the phone | high |
| 4 | Use on a copy of the notes | dropped by the owner on 2026-12-30 | — |
| 5 | Independent review | findings are fixed | Fable 5.2, high |
| 6 | Google Play | separate decision | high |

Stage 6 needs the app's own name and icon, a license, a privacy policy and a developer account. Personal accounts created after 13 November 2023 must run a closed test with at least 12 testers for 14 days in a row.

**What the owner does:** creates the projects and OAuth clients in Google Cloud, grants access in the browser, tests the app on the phone.

## 11. Agreed decisions

1. **Conflict:** the Drive version stays under the original name, the phone version becomes a conflict copy.
2. **Deleting an unchanged note in Drive** also removes it from the phone, into the app trash for 30 days.
3. **Rendered Markdown** was moved to version 2 and came with 0.2.0.
4. **Subfolders** are not supported in the first version.
5. **Previous versions:** whenever a download replaces a text, or the user chooses "Don't save", that text is kept on the phone for 30 days.
6. **Changing the folder** removes from the phone only the notes whose text is confirmed in Drive.
7. **Saving:** the app asks before it closes a changed note, and still saves by itself all the time. The question must never be a reason to lose text.

## Sources

- [Drive: scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth), [files](https://developers.google.com/workspace/drive/api/reference/rest/v3/files), [files.list](https://developers.google.com/workspace/drive/api/reference/rest/v3/files/list), [files.update](https://developers.google.com/workspace/drive/api/reference/rest/v3/files/update)
- [Drive: uploads and pre-generated IDs](https://developers.google.com/workspace/drive/api/guides/manage-uploads), [trash](https://developers.google.com/workspace/drive/api/guides/delete), [pre-generated IDs for folders](https://developers.google.com/workspace/drive/api/guides/create-file), [revisions](https://developers.google.com/workspace/drive/api/guides/change-overview), [downloading revisions](https://developers.google.com/workspace/drive/api/guides/manage-downloads)
- [Google Picker for Android and desktop](https://developers.google.com/workspace/drive/picker/guides/desktop-mobile-picker)
- [Authorization on Android](https://developer.android.com/identity/authorization), [WorkManager](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work)
- [Personal mode and Testing](https://support.google.com/cloud/answer/15549945), [verification requirements](https://support.google.com/cloud/answer/13464321), [security assessment](https://support.google.com/cloud/answer/13465431)
- [GitHub: latest release](https://docs.github.com/en/rest/releases/releases#get-the-latest-release), [rate limits](https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api)
- Android: [PackageInstaller](https://developer.android.com/reference/android/content/pm/PackageInstaller), [updates without a confirmation](https://developer.android.com/reference/android/content/pm/PackageInstaller.SessionParams#setRequireUserAction(int))
- [Google Play: targetSdk](https://support.google.com/googleplay/android-developer/answer/11926878), [closed testing](https://support.google.com/googleplay/android-developer/answer/14151465)
