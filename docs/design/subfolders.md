# Subfolders: design

Status: proposal of 2026-12-30, nothing is implemented. It refers to version 0.3.3 and to [SPEC.md](../SPEC.md), mostly sections 4 to 6.

## 1. Recommendation

**Sync the subfolders that the user has chosen, not a tree.** The app syncs the notes folder and a list of chosen subfolders. Each of them is flat and is known by its ID, as the notes folder is today. Nothing is discovered or followed automatically.

Build it in small steps, each useful on its own:

| Step | What the user gets | Size |
|---|---|---|
| 1 | choose subfolders; read, edit, create and delete notes in them; notes moved on the computer are followed | the main part |
| 2 | move a note to another folder on the phone | small |
| 3 | create and rename subfolders on the phone | medium |
| never | delete or move whole folders on the phone | would take files along that the app does not know |

Before step 1: experiment E3 with the real Drive (section 10). Step 1 should be a release of its own, because it also brings the first database migration of the app.

The risk is not so much that a text is lost. It is that a fresh edit ends up **in the app trash** because its folder was trashed at the wrong moment. Section 5 closes the cases that were found.

### What this is based on

The engine and the simulation were changed in a scratch copy, which is not in this branch. "Prototype" below means that copy. It covers steps 1 and 2 in `sync-core`, not the database, the `drive` module or the screens.

| Check | Result |
|---|---|
| All present tests of `sync-core`, including the decision table | pass; no expected result was changed |
| 100,000 random runs with two phones that choose different subfolders, all checks on | no violation |
| 100,000 runs in which Drive sometimes gives old listings and does not say yet that a file is in a trashed folder. Two of the new checks (section 9) were off until the end of each run | no violation |
| 30,000 of these with the check for hidden edits on all the time | no violation when notes leave because of Drive. **Open:** 2 violations when they leave because the user stops syncing a folder or changes it. The prototype lacks the check that section 5.3 asks for |
| All of these with 0.3.3 on one of the phones | the same, with 3 violations of the open kind |
| Each protection removed in turn | some gaps are **not noticed** by the random runs, see section 9 |

The first versions of the prototype had three more faults. All were found by the simulation, two of them only after it had been made stricter. They are marked with **(found)** below.

The fake Drive is only as good as our knowledge of the real one. In particular, it always tells the truth when it is asked for a folder by its ID, and the whole design rests on that. This is why E3 comes first.

## 2. Why not the whole tree

| | Chosen folders | Whole tree |
|---|---|---|
| 0.3.3 user with `archive/` and 5,000 files | nothing happens until it is chosen | needs a switch, and then all of it comes |
| Folder dropped in later | not synced until chosen | downloaded unasked, or needs another question |
| Is a folder still ours? | look at one ID | read the chain of parents up to the notes folder |
| Cycles, depth, shortcuts to folders | cannot matter, nothing is followed | need limits and tests |
| A stale or broken listing of folders | only the screen for choosing is affected | decides which notes leave the phone |

The price: a new subfolder has to be chosen once on each phone. If that turns out to be a nuisance, "also sync new subfolders" can be added later for a chosen folder, on top of the same model. The opposite way, from a tree back to a list, would be hard.

## 3. Model and database

- `Note.folder`: the ID of the chosen subfolder, or null for the notes folder. For a note with a link, only Drive changes it in step 1.
- `Saved.folder`: the same, so that "Undo" and "Restore" put a note back where it was.
- `Note.movedTo`: only while the app asks about a note whose file is now in a subfolder that is not synced. The screen needs it to offer that folder. Not in the prototype.
- A table of subfolders: ID, name, whether it is synced, and whether it is missing (in the Drive trash, or 404). The name is only shown.

**Migration from version 1 to 2.** It only adds things:

```sql
ALTER TABLE notes ADD COLUMN folder TEXT;
ALTER TABLE notes ADD COLUMN movedTo TEXT;
ALTER TABLE saved ADD COLUMN folder TEXT;
CREATE TABLE subfolders (folderId TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, synced INTEGER NOT NULL, missing TEXT);
```

Null means "the notes folder", which is true for every row of 0.3.3. No existing value is read, converted or written, so notes, links, unfinished uploads, the trash and previous versions stay exactly as they are.

- The test builds a version 1 file from `schemas/…/1.json`, fills it with the rows of the present test `every kind of note comes back exactly`, migrates, and compares every row, also after opening it again.
- There must be no destructive fallback, as `NotesRoom.build` already says.
- To check: `DurableCommits` sets `synchronous = FULL` in `onOpen`, which Room should call after the migration. If so, the setting has to move to an earlier moment, so that a power cut cannot damage the migration itself.

**The list is in the database, next to `folderId`, not in the settings.** Damaged settings are replaced by empty ones. Then every note in a subfolder would look as if it had left.

**Step 2** adds `baseFolder` and `pendingFolder` (sections 5.4 and 5.5). Both can be filled from `folder`, because until then the phone never disagrees with Drive about the folder.

### Older versions

- **0.3.3 on the same phone.** Android does not install an older version over a newer one. If it is forced, Room refuses the file; it stays as it is, and the app says that the newer version is needed. The test `a database of a newer version is refused and kept` covers this today.
- **0.3.3 on another phone with the same Drive folder.** Tried with the present engine. No text is lost, but it is untidy, because for 0.3.3 a note in a subfolder has left the folder:

| On the computer | The phone with 0.3.3 |
|---|---|
| unchanged note moved into `Work` | goes to the app trash there; from 5 notes on, the app asks |
| note with an unsent edit moved into `Work` | is created again in the notes folder: two files, the old text in `Work`, the edit outside |
| six notes moved, answer "keep" | all six are created again in the notes folder |

The release notes must say: update all phones before moving notes into subfolders. Nothing is written to Drive that an older version could not read.

## 4. Reading Drive

Each pass:

1. Check the notes folder, as today. List it.
2. For each chosen subfolder: request it by ID. If it is alive, list it. If it is in the trash or gone, do not list it: the list would be empty, or an error that would end every run from then on.
3. For each known note that is in none of the lists, or in two of them, request the file by ID.
4. Check the notes folder again, as today.

**A listing is never the evidence that a subfolder is alive (found).** The prototype first saved requests by trusting the list of the notes folder. With an old list, a subfolder that had just been trashed looked alive for one more pass, and an edit that had landed in it was taken for uploaded. So each subfolder is requested by ID in every pass.

### Number of requests

`k` is the number of chosen subfolders. Counted in the prototype for a run in which nothing changed:

| Way | Requests | |
|---|---|---|
| today | 3 | |
| **one GET and one list per subfolder** | 3 + 2k: 5, 13 or 43 for 1, 5 or 20 subfolders | recommended; an error belongs to one folder |
| several parents in one query | about 3 + k + k/n, with n parents per query | an error concerns all of them; the limit of a query is not known. A later improvement |
| walk through the whole tree | one list per folder, chosen or not | also reads `archive/` |
| one list of all `.md` and `.txt` files in Drive | few | reads the names of files everywhere in Drive, which the README promises not to do |
| Changes API | 1 if nothing changed | covers the whole account and needs a local copy of the tree that must never be wrong |

Other costs:
- A write into a subfolder needs one more GET afterwards (section 5.2).
- **While a question is open or a subfolder is refused, the prototype asks too much:** 44 requests per run for a trashed folder with 20 notes, and 75 for a refused one, because each of up to three passes asks for every note again. This would happen every 15 minutes. In the app, a subfolder is requested once per pass, a refused one does not cause another pass, and the files of a folder that is known to be trashed or refused are not requested one by one until the user has answered.
- Two pages of 1,000 files are two requests, also as today.
- The first download is one request per file, one after another. If Android stops a long background run, the notes that have arrived stay and the next run goes on.
- `downloadNew` reads all notes for each new file. For 2,000 new files, that is 2 million rows. It is the same today, but with subfolders large numbers become likely. A query for one file ID solves it. Not measured on a phone.

### What can happen to a subfolder

| In Drive | What the app sees | What it does |
|---|---|---|
| a new one appears | nothing; it is not looked for | shows it on the screen "Subfolders" |
| renamed | another name for the same ID | shows the new name |
| moved, anywhere | alive under its ID | keeps syncing it. The user chose this folder, not a place. See section 13 |
| trashed | `trashed` for the ID | one question for all its notes (section 6) |
| trashed with a folder above it | `trashed`, but not explicitly | if the notes folder is trashed too, the run stops as today; otherwise the same question |
| restored | alive again | the marks disappear. The links were never cut, so nothing is sent or downloaded |
| permanently deleted, or access lost | 404 | its files give 404 as well: "keep, ask", as today. The screen puts them in one card |
| refused for one run (403 for this folder) | an error for this folder | nothing is done with its notes in this run. The other folders sync, and the run counts a failure |
| no connection, 5xx, 429 | an error | the run stops, as today |
| shared with others | nothing special | their edits look like edits on a computer. Folders of other people are not offered, as today |
| two with the same name | two IDs | both work; the screen shows the number of notes to tell them apart |
| a shortcut to a folder | not a folder | not offered and not followed |

**One subfolder must not stop the rest.** Today every error of `list` stops the run, because it concerns everything. For a chosen subfolder, a refusal has to count as "only this folder", or a single broken one would end the sync of the notes that work today.

**A file with several parents.** If the notes folder is one of them, it counts; otherwise the synced one with the smallest ID. The choice depends on nothing else, so the note does not jump. It leaves only when none of the parents is synced. Google's documentation says that a file can no longer be put into several folders; E3 checks what the API returns.

**Deep and huge trees.** Step 1 offers the direct subfolders of the notes folder. The model does not care how deep a folder is, so deeper ones can be offered later without a change in the engine.

## 5. Decisions

### 5.1. Rules

The rules of SPEC 6.1 stay. Three are added:

1. **A text counts as uploaded only if its subfolder was alive after the write.** It is requested by ID. Drive accepts files in a trashed folder, and does not say at once that they are in the trash.
2. **Nothing leaves the phone without an answer because a chosen subfolder is gone, or because a note was moved into a folder directly inside a synced one,** however few notes there are. A note that was moved deeper or elsewhere has left, as today. The prototype looks only directly inside the notes folder.
3. **While a question is open, the links stay.** If the folder comes back, everything goes on as if nothing had happened.

"In the folder" becomes "in one of the synced folders". This changes `stateOf`, `settleUpdate`, `settleTrash`, `trash` and `create`; the rest of `SyncPass` keeps its logic.

### 5.2. The table

The first three columns are as today, for a file in any synced folder. New or changed parts are bold.

| Phone ↓ / Drive → | Unchanged | Changed | File itself trashed, or moved out of sight | **Trashed with its subfolder** | **Moved into a subfolder that is not synced** | Unavailable | **Folder refused, or answers contradict each other** |
|---|---|---|---|---|---|---|---|
| **Unchanged** | nothing | download | move to the app trash | **keep, always ask** | **keep, always ask, offer to sync that folder** | keep, ask | **nothing in this run** |
| **Changed** | upload | conflict | create again **in its folder** | **create again in the notes folder** | **create again in its old folder** | keep, ask | **nothing in this run** |
| **Deleted** | move to the Drive trash | cancel the deletion, download | forget | forget | forget | forget | **nothing in this run** |

In every cell of the first two columns, the folder of the note follows the file. A note moved between two synced folders keeps its ID, pin, open editor and history, and nothing is downloaded.

Why no text can be lost:

| Cell | Reason |
|---|---|
| Moved between synced folders | only `Note.folder` changes. The text is compared with the same base as before |
| Unchanged, trashed with its subfolder | nothing changes without an answer. After "remove", the state is requested once more, and the text goes to the app trash |
| Changed, trashed with its subfolder | the same as "changed, trashed" today: the link is given up in one transaction, the text stays in the note. `create` looks for a live folder first |
| Unchanged, moved into a subfolder that is not synced | as above. Today, fewer than 5 such notes disappear without a question |
| Changed, moved into such a subfolder | as "changed, moved" today. The old text stays in the moved file, so there are two files |
| Deleted, in any of them | the text was put into the app trash when the user deleted it |
| Refused or contradictory | no transaction and no write |

Whether a file went into a subfolder nearby is decided by requesting its new parent by ID, once per folder and pass. The list can be older than a folder that was just created.

"Contradictory" means that the file was in the trash with its folder when it was requested, and the folder was alive a moment later. The next pass sees one state or the other.

**A remaining case:** the notes folder is trashed and restored exactly between two requests, so that a subfolder looks trashed for some other reason. Unchanged notes only get a question that disappears again. A changed note is created a second time. No text is lost.

### 5.3. Unfinished requests

| Check | Today | With subfolders |
|---|---|---|
| **Creation succeeded** | linked | linked only if the subfolder is alive afterwards. Otherwise the link is not made, and the note is created again in the notes folder |
| **Unfinished creation, file found in a trashed subfolder** | – | counts as not sent, because the file may never have been anywhere else. If somebody trashed the folder later, the result is a second copy, not a loss |
| **Unfinished creation, file itself trashed** | the note follows it | the same: somebody has seen the file and trashed it |
| **After an upload** | the base moves if the file is in the folder and not trashed itself | also the subfolder must be alive. Otherwise the base stays, the note counts as changed, and it is created again |
| **Same text on both sides** | the base moves | the same, in a pass in which the subfolder was requested by ID |
| **Replaced file** | same name in the folder | same name in the **same** folder. Otherwise twenty files called `README.md` would switch this check off, because it needs exactly one |
| **Same new file on both sides** | same name and text | also the same folder |

The check after an upload also runs when the folder is changed (`finishUploads`). There it must only ask whether the subfolder is alive. In the prototype it also checked the notes folder, and a change of the folder failed when that one was in the trash **(found)**.

`planFolderChange` calls a text "confirmed in Drive" if the file is not trashed. For a file in a subfolder, the subfolder must be requested too, for the reason in rule 1. The prototype does not do this yet, and the simulation noticed it (section 1). The present version has the same gap for the notes folder itself: right after it was trashed, its files may still look alive, and the notes would leave through the app trash.

### 5.4. Step 2: moving a note on the phone

The folder is a second name. `Base` gets a folder, and the rules of SPEC 6.5 apply:

| Phone ↓ / Drive → | Not moved | Moved to another synced folder |
|---|---|---|
| **Not moved** | nothing | follow |
| **Moved** | move the file | Drive wins, and the log says so |

- Before the move, the file is requested again. If it is not where it was, there is another pass.
- If the target is in the trash or no longer synced, the note goes back to the folder of its file.
- A lost response needs no special case: next time, the file is already in the new folder, which looks like "moved in Drive".
- A move that hits a folder trashed at the same moment leads to the question of section 6, not to a removal.
- The text is synced afterwards and independently, as with names.

### 5.5. Step 2 also needs the folder of an unfinished creation

A creation is sent to `Work` and the answer is lost. `Work` is trashed. The user moves the note to `Home` and stops syncing `Work`. The file is then found outside the synced folders, and today's rule would say "sent, then moved away by somebody". The note would go to the app trash, although nobody ever saw its text in Drive **(found, 2 of 200,000 runs)**. With `Pending.Create.folder`, a file that is still where the app put it, outside the synced folders, counts as not sent. In step 1 this cannot happen, because the phone does not move notes.

### 5.6. Step 3: folders on the phone

- **Create:** like a note, with an ID requested in advance and saved before the request, if Drive accepts such IDs for folders (E3). A new folder is chosen automatically. Notes are created in it only after it exists.
- **Rename:** like the name of a note, with the last common name in the table. Two folders may have the same name.
- **Delete: not offered.** Trashing a folder takes along pictures, documents, other subfolders and notes that the phone has never seen. The app offers "Stop syncing" and says that folders are deleted in Drive. Moving folders is left out too; Drive does it, and the app follows by ID.

## 6. Many notes disappear at once

When a chosen subfolder is trashed, its notes get the present mark `REMOVAL_ASKED`, in one transaction and whatever their number. Tried in the prototype with 20 notes:

1. Folder trashed: 20 notes marked, nothing else changes, also in later runs.
2. Folder restored in Drive: the marks are gone, no write to Drive, no download.
3. Or the answer "remove": the notes go to the app trash. Notes edited since then stay.
4. Or the answer "keep": the notes are created again **in the notes folder**, because the app does not create folders in step 1. The card has to say so.

If the user never answers and Drive empties its trash after some time, the files give 404. The notes stay, with the question of that state.

Two consequences, both seen in the prototype:

- **"Keep" and then restoring the folder gives every note twice,** because "keep" cuts the links. So the card must offer restoring and keeping as alternatives, not as one after the other.
- **A note deleted on the phone while its folder is in the trash comes back when the folder is restored.** The deletion is forgotten, as today for a file that is already in the trash, and the file is then downloaded as a new one. No text is lost, but the user has to delete it again. The alternative is to let the deletion wait as long as the folder is in the trash.

The question covers only the notes that were shown, as today. The rule "from 5 notes on" stays for files that were trashed or moved one by one.

## 7. Switching it on and off

- After the update no subfolder is chosen, nothing new is downloaded, and a run sends the same requests as in 0.3.3. One thing is different: when a note was moved into a subfolder, the app asks, also for fewer than 5 notes.
- **On:** Settings → "Subfolders" lists the direct subfolders with the number of their notes. Each has its own switch. From 500 notes on, the app asks before it starts.
- The app points to it only once a reason exists: a note was moved into a subfolder that is not synced. The question then offers "Sync this folder too". Tried in the prototype: the notes keep their identity, and nothing is downloaded.
- **Off** works like a change of the folder (SPEC 6.8), only for this subfolder. Unfinished uploads are checked first. Notes confirmed in Drive leave through the app trash. For the others the app asks; kept ones move to the notes folder. The screen for changing the folder can be used again.
- A change of the notes folder, or signing out, also clears the list of subfolders.
- Each phone has its own choice.

Files that are put into a chosen folder later are downloaded without a question, as in the notes folder today.

## 8. Names

- **Equal names:** the rule is per folder. `Work/todo.md` and `Home/todo.md` are both fine. The app itself adds a number only within a folder. This concerns creating, renaming, restoring, saving into a removed note, conflict and recovered copies, and `freeName` before each request.
- **Notes from several subfolders that end up in the notes folder** (answer "keep", switched off) can have the same name. `freeName` gives numbers when they are created, as today.
- **Conflict and recovered copies** are created in the folder of the original.
- **The partner of a conflict** is searched by name only in the same folder. This matters: "Keep this version" moves the other note to the trash, and with a search over all folders it could offer `Home/todo.md` for a conflict in `Work`. If one of the two was moved, there is nothing to compare, as after renaming.
- **Paths** are shown but never stored or parsed as text, because a name in Drive can contain `/`.

## 9. Tests

### Simulation and fakes

- `FakeDrive` already has nested folders. It needs a move by the app (step 2) and a mode with delays: listings that are sometimes old, and files that do not say yet that their folder is in the trash.
- New actions: move a note between folders; create, trash, restore, move and permanently delete a subfolder; choose a subfolder, or stop syncing it. The attacks on a write need "trash the subfolder" and "move the file" at the moment of the request, and creation as a target.
- `Simulation` should take one engine per phone. A copy of the 0.3.3 engine in the tests then covers mixed versions.
- `checkWrite`, `checkSame` and the evidence for removals must use the set of folders, and `checkSame` must compare the folder too.
- A small fault to fix on the way: in `FakeDrive.Client.update` the parameter `name` hides the name of the phone, so the author of an upload is recorded as the file name.

**New invariants.** The present ones accept a text in the app trash as "not lost". That is right for the user's own deletions, but it hides exactly the dangerous case here:

- *Hidden edit:* a text that this phone uploaded, and that has never been in a live folder in Drive, must not leave the visible notes because of Drive.
- *Unasked download:* a new note must come from a folder that was synced during the run.
- *No removal because of a subfolder without an answer.*

**What the random runs notice** when a protection is removed:

| Protection removed | Noticed? |
|---|---|
| question for subfolders | yes, often |
| missing subfolder is not listed | yes, often |
| live folder before a creation | yes, often |
| subfolder checked after an upload | only with the new invariant |
| subfolder checked after a creation | only with the new invariant |
| creation found in a trashed subfolder counts as not sent | only with the new invariant, about 1 in 15,000 runs |
| subfolder requested by ID and not taken from the list | only with delays, about 1 in 3,000 runs |
| new parent requested by ID | only with delays, about 1 in 15,000 runs |
| folder of an unfinished creation (step 2, section 5.5) | only with the new invariant, about 1 in 100,000 runs |
| replaced file and same new file only in the same folder | **no** |
| file in two lists, contradictory answers | **no** |

The usual test run has 20,000 seeds. So the rare rows can be broken while all tests are green. **Every row needs a named test,** and `attackedChange` has to aim at the rare ones: a creation or an upload, the folder trashed at that moment, the response lost, then an old listing or a change of the chosen folders. Only the last row is mere caution: writes and removals check the file again anyway.

The invariant for hidden edits must also cover notes that leave because a folder is changed or no longer synced.

### Other tests

- A row in `DecisionTableTest` for every new cell and check.
- The migration (section 3), and an update from 0.3.3 with unfinished uploads followed by a sync.
- `StorageSyncTest` with subfolders and a restart. All implementations of `Tx` need the new methods: `RoomTx`, `FakePhone`, `TableFakes`, `InMemory`, `GoogleFixtures` and `Phone` in the check with the real Drive.
- The search for the partner of a conflict with equal names in two folders.
- Screenshots of the new screens.

## 10. Experiment E3, before step 1

In the test folder only. `RealDriveCheck` has a guard that already knows subfolders. No. 3 needs a computer with Google Drive for Windows.

| No. | Question | If the answer is bad |
|---|---|---|
| 1 | After a folder is trashed, does a request **by its ID** say so at once? How long do its files, its list and the list above it lag? | Rule 1 depends on this. With a delay, an edit in that window would be asked about with the other notes, and end in the app trash after "remove". Then the check must be repeated in the next run before the edit counts as sent |
| 2 | Upload and creation in a trashed subfolder: the answer, and the state a minute later | only known for a creation so far |
| 3 | Notes and whole folders moved in Google Drive for Windows and in the web UI: is the file ID kept? | with new IDs, notes go to the app trash and come back as new ones. Then link files with the same name **and** text across folders |
| 4 | A trashed and restored folder: the same IDs? Do files that were trashed on their own before stay in the trash? | the question would not disappear by itself |
| 5 | A permanently deleted folder: 404 for the folder and for its files at once? What does the list of a missing folder return? | decides how errors are sorted |
| 6 | A subfolder that can be seen but not opened: which error does the list give, and what parents do its files show? | decides whether "only this folder" can be recognised |
| 7 | Does `parents` ever have more than one entry? | the rule in section 4 is enough |
| 8 | Time of the 13 requests for 5 subfolders on a phone | ask for several parents in one query |
| 9 | *Step 2:* moving a file that somebody has just moved elsewhere, and moving into a trashed folder | decides what is compared in the response |
| 10 | *Step 3:* IDs requested in advance for folders | without them, a lost response can create two folders |

## 11. Screens

One list as today, with a filter. No folders to open and close, so search, sorting, pins and "Back" stay as they are.

```
 All notes v                 (search) (sync) (more)
 Date v                            Synced 14:03
 ------------------------------------------------
 * Shopping.md                               ok      * = pinned
   1 KB · 30 Dec 2026, 14:02
 Plan.md                                     ok
   Work · 3 KB · 30 Dec 2026, 13:40
 todo.md                                     ok
   Home · 1 KB · 29 Dec 2026, 18:15
                                           ( + )

 tap on "All notes":       All notes
                           notes          (the notes folder)
                           Home
                           Work
                           ---------------------
                           Subfolders...
```

- Without chosen subfolders, the title is "Notes" as today, without a menu.
- The app starts with "All notes", so that no note seems to be gone.
- **"+"** creates the note in the folder of the filter, with "All notes" in the notes folder. **The widget, the app icon and shared texts** always use the notes folder.
- **Search** covers all folders, whatever the filter is, and shows the folder of each result.
- **Sorting** and **pinned notes** work on what is shown. Pins belong to the note and survive a move.
- **Editor:** the folder in small letters under the name, only for notes in subfolders.
- **Trash:** shows the folder. If it is no longer synced, the note is restored to the notes folder, and the message says so.

```
 < Subfolders                              < Sync

 Choose what is synced with this phone.    Needs attention
                                           +------------------------------------+
 Home          14 notes          [on ]     | The folder "Work" is in the trash  |
 Work          23 notes          [on ]     | of Google Drive                    |
 Work           2 notes          [off]     | 23 notes are still on this phone.  |
 archive    5,120 notes          [off]     | To get everything back, restore    |
                                           | the folder in Drive.               |
 Notes in other subfolders stay in         | [Remove from phone]                |
 Drive. This phone does not touch them.    | [Keep, in the folder "notes"]      |
                                           +------------------------------------+
                                           | 3 notes were moved to "archive",   |
                                           | which is not synced                |
                                           | [Remove from phone] [Keep a copy]  |
                                           | [Sync "archive" too]               |
                                           +------------------------------------+
```

The cards are grouped by folder. Notes with 404 from one folder also share a card, instead of one card for each.

- *Step 2:* "Move to..." in the menu of a note, with the list of synced folders.
- *Step 3:* "New folder" on the screen "Subfolders", and "Rename" in the menu of a folder there.

### What step 1 leaves out

- **Folders inside a subfolder.** The screen offers only the direct subfolders of the notes folder. If a note is moved from `Work` to `Work/2026` on the computer, the app asks and can add `Work/2026` as another chosen folder, but it does not show the folders as a tree. Notes that were in `Work/2026` before are not seen until then.
- Moving notes between folders on the phone, including shared texts and notes from the widget, which start in the notes folder.
- Creating, renaming, moving and deleting folders on the phone.
- New subfolders are not synced by themselves, and the choice is not carried over to other phones.
- "Keep" cannot restore the folder; the notes go to the notes folder.
- Sorting by folder, colours or icons for folders, and a default folder for new notes.

## 12. Size and risk

Lines in the prototype, main code of `sync-core`: about 210 added and 60 removed for step 1; about 250 and 70 for steps 1 and 2 together. For comparison, the module has about 1,200 lines. The other numbers are estimates:

| | Step 1 | Step 2 | Step 3 |
|---|---|---|---|
| `sync-core`, main code | 210 lines (prototype) | 45 (prototype) | 150 |
| `drive` | 20, and E3 with about 200 | 15 | 30 |
| database, screens, strings | 600 to 800 | 100 | 250 |
| tests | 1,000 to 1,500 | 300 | 500 |

The writing is not the slow part. E3, the review and trying the app on a phone are.

| Risk | How bad | What is done about it |
|---|---|---|
| Drive tells the state of a folder late even by ID | an edit in the app trash | E3 no. 1, before anything is built |
| A protection is lost in a later change, and no test notices | the same | named tests for each row of section 9, new invariants |
| First migration of the database | notes cannot be opened | it only adds columns; test with all kinds of rows; a release of its own |
| A phone with 0.3.3 in the same folder | second copies | release notes |
| A broken subfolder stops the sync of all notes | sync stands still | errors of one subfolder concern only that one |
| Thousands of notes | slow first sync and list | number shown before choosing; query for one file ID |

**Would I do it?** Step 1 yes, if somebody needs it; on its own it is a complete function. The owner's folder had no subfolders on 2026-12-29, and whether other users ask for them is not known. Without such a need, it is better to leave it: the sync is the part of the app where every change costs the most care. Step 2 is cheap once step 1 is there, and people will expect it. I would not start step 3 before step 1 has been used for some weeks, and I would not build the tree.

## 13. Decisions for the owner

| No. | Question | Suggestion |
|---|---|---|
| 1 | Is it needed at all, now or later? | step 1 as its own release after 0.4, if there is a need |
| 2 | Chosen folders, or everything below the notes folder? | chosen folders |
| 3 | A chosen subfolder is moved out of the notes folder: keep syncing it, or ask as if it were gone? | keep syncing; nothing disappears by surprise |
| 4 | A subfolder is trashed while a note in it has an unsent edit: create the note in the notes folder at once, or wait for the answer? | at once, as today for a single file |
| 5 | Answer "keep": may 200 notes land in the notes folder, and exist twice if the folder is restored later? Or should "keep" wait for step 3, which could create the folder again? | allow it, and say it on the card |
| 6 | One list with a filter, or folders to open? | one list |
| 7 | Do phones with 0.3.3 share the folder, and can all be updated at once? | update first, then move notes |
| 8 | Is deleting folders in Drive only acceptable? | yes |

## 14. Questions for a second reviewer

1. Rule 1 in section 5.1: is there still a way for the base to move to a text of the phone without a live subfolder having been seen after the write? The base moves in `settleCreate`, `settleUpdate`, `syncText` and `create`.
2. Is it right that `Pending.Create` needs no folder in step 1, and is the rule in section 5.5 enough for step 2?
3. The cell "changed, moved into a subfolder that is not synced" makes a second file at once. Would waiting for the answer be better, given that a changed note may never be removed?
4. Is a question for even one note the right price for never removing anything because of a subfolder?
5. Which behaviour of the real Drive is missing in E3 and in the delays of the fake?
6. Can the new invariant "hidden edit" be stated more generally, so that it also covers the notes folder?
7. Should a deletion wait while the folder of the note is in the trash, instead of being forgotten (section 6)?

## Sources

- [Drive: search for files](https://developers.google.com/workspace/drive/api/guides/search-files): `in parents` finds only direct children, and there is no recursive search.
- [Drive: files.update](https://developers.google.com/workspace/drive/api/reference/rest/v2/files/update): files can no longer be put into several folders.

Both were read as search results, not in full. What the design needs from them is part of E3.
