# Google Drive experiments (stage 0)

[Section 4 of the specification](../docs/SPEC.md#4-google-drive-access) explains why they are needed. Python 3 is enough, no packages are required.

The scripts change only the `notes-sync-test` folder in Google Drive: before every change through the API they check that the file is in it. The `notes` folder is neither read nor changed.

## 1. Project for E2, full access

1. Open <https://console.cloud.google.com/auth/overview/personal> with the account whose Drive contains the notes.
2. Create a new project, for example `notes-personal`. Application type: **Desktop app**.
3. Accept the terms, click **Continue**, then **Download JSON**. The secret is not shown again after the dialog is closed.
4. In the same project, enable the [Google Drive API](https://console.cloud.google.com/apis/library/drive.googleapis.com).

## 2. Project for E1, `drive.file` access

This must be a **different** project, one the account has never given full access to.

1. Create a [new project](https://console.cloud.google.com/projectcreate), for example `notes-e1`, and select it at the top of the page.
2. Enable the [Google Drive API](https://console.cloud.google.com/apis/library/drive.googleapis.com) and the [Google Picker API](https://console.cloud.google.com/apis/library/picker.googleapis.com).
3. In the [Google Auth Platform](https://console.cloud.google.com/auth/overview), fill in the name and email and choose the **External** audience. Do not publish; the status stays **Testing**.
4. Under [Audience](https://console.cloud.google.com/auth/audience), add your own account as a test user.
5. Under [Clients](https://console.cloud.google.com/auth/clients), create a **Desktop app** client and download the JSON right away.

## 3. Client files

| Project | File |
|---|---|
| E1 | `~/.config/notes-android/e1-client.json` |
| E2 | `~/.config/notes-android/e2-client.json` |

These are secrets: do not paste them into a chat or add them to the repository. The scripts keep their tokens in the same folder.

## 4. Running

```sh
python3 prepare.py     # test files through Google Drive for Windows
```

Upload `web-upload/web-1.md` to the `notes-sync-test/e1` folder at <https://drive.google.com>.

```sh
python3 e2.py login    # grant full access in the browser
python3 e2.py run
python3 e2.py editor   # then edit pc-editor.md in your usual editor
python3 e1.py login    # in the browser, select only the notes-sync-test/e1 folder
python3 e1.py run
```

`prepare.py` only adds missing files, so it can be run again before each `e2.py run`. E2 waits up to 5 minutes for each change to sync; if Google Drive for Windows is slower, set `NOTES_WAIT` to more seconds.

Run E1 once, on a clean folder: it edits, renames and trashes files. It refuses to start if the folder, the selection or the token could make the result unreliable. "inconclusive" in the verdict means neither yes nor no.

Results are saved to `results/`, one file per run. A file without `"complete": true` is from an interrupted run. They are not committed; the conclusions go into the specification.

## Tests

```sh
python3 -m unittest discover -s tests
```

They run the scripts against a fake Drive on this computer. They never contact Google or open a browser.

## 5. Afterwards

Delete the `notes-sync-test` folder and the `notes-e1` project. Keep `notes-personal` for the personal version. Access can be revoked at <https://myaccount.google.com/connections>.
