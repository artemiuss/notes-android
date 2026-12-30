# Releases

One file per version. Its text becomes the description of the release on GitHub.

## Checklist

Written for 0.3.2 and used again for 0.4.0, both released on 2026-12-30. Step 8 was done with 0.4.0 and Obtainium 1.7.6 on Android 16.

Do the steps in this order. CI only [tests](../testing.md); the APK, the tag and the release are made by hand.

1. **Sign-in:** the public build connects to Google Drive on a phone and syncs a note in both directions. Use a folder with copies of notes. Compare what Google's screens show with the README.
2. **Screenshots:** if the app looks different, replace [`screenshots.png`](../images/screenshots.png). It is put together from three screens: list with a conflict, editor in the dark theme, comparison. `./gradlew :app:recordRoborazziDebug` writes single screens to `app/build/outputs/roborazzi`.
3. **Merge:** push the branch, test it on the emulators too (`gh workflow run ci.yml --ref <branch>`), and move `main` to the same commit when everything is green. `main` [refuses untested commits](../testing.md#what-runs-when). Open the README on GitHub and try its links.
4. **Tag** that commit as `v0.3.2`, for now only locally.
5. **APK:** build it from the tag, on the computer with the signing key and without `-Pnotes.personal`:

   ```sh
   ./gradlew :app:assembleRelease
   cd app/build/outputs/apk/release
   cp app-release.apk notes-0.3.2.apk
   aapt2 dump badging notes-0.3.2.apk | head -1     # io.github.artemiuss.mdnotes, versionCode 6, 0.3.2
   apksigner verify --print-certs notes-0.3.2.apk   # the SHA-256 digest from the README
   sha256sum notes-0.3.2.apk
   ../../../../../ci/check_apk.py public notes-0.3.2.apk
   ```

   `aapt2` and `apksigner` are in the `build-tools` of the Android SDK. Install this file over the build from step 1. Notes, settings and the sign-in must still be there. The checksum depends on the commit, so do not take it from an earlier build.
6. **Release:** push the tag and create the release for it on GitHub: title `Notes 0.3.2`, text from [`0.3.2.md`](0.3.2.md) with the checksum added under "Check the file", file `notes-0.3.2.apk`. Mark it as the latest release, not as a pre-release, or `releases/latest` does not find it. From 0.4 on, the app itself looks there too: the tag must be `v` and the `versionName`, such as `v0.4.0`, and a tag with a suffix, such as `v0.4.0-rc.1`, is not announced to users. The button "Update" also needs a file with exactly the name `notes-<versionName>.apk`, a higher `versionCode` and the same signing key. Attach the APK before the release is published, or the first users find a release without a file.
7. **Download:** open <https://github.com/artemiuss/notes-android/releases/latest> without being signed in to GitHub, download the APK, and compare its checksum with step 5. The workflow "Published release" checks the same file, so it has to be green too. Try the link on the [home page](https://artemiuss.github.io/notes-android/) as well.
8. **Obtainium:** on an emulator without an account, install the release before this one and write a note. Add the repository to Obtainium and update. The note must still be there. Then let the app update itself, as described below: Obtainium must show the new version as installed.
9. **Profile README** (repository `artemiuss/artemiuss`): replace "In development, no public release yet." with a link to the latest release.

### Try the update within the app

Only a real installation shows what Android does. The app asks nobody but GitHub, so a published release is needed. Use an emulator with a Google account that has no real notes, or no account at all, and repeat the steps on Android 8 (API 26), 11 (API 30) and the newest version. Android 8 always asks for a confirmation; on Android 12 and newer, the first update may ask and the later ones should not.

1. In a second worktree, set `versionCode = 1` and `versionName = "0.0.1"` in `app/build.gradle.kts`, without a commit. Build it with the signing key and without `-Pnotes.personal`: `./gradlew :app:assembleRelease`.
2. `adb install` this APK. Write two notes, change a setting, and open one of the notes again. Type a few letters and go back to the list at once.
3. Settings → **Check for a new version** → **Update**. Android leads to its permission for this app. Turn it on and go back. The update must go on by itself. On Android 11, the permission may end the app; it goes on after you have opened it again.
4. After the installation, open the app. `adb shell dumpsys package io.github.artemiuss.mdnotes | grep version` shows the version of the release. The notes with the last letters and the setting must be there.
5. Nothing may be left: `adb shell dumpsys package install-sessions` (or `dumpsys package` on older versions) shows no open session of the app.
6. Refusals: repeat steps 1 to 3 and decline the question of Android; the app says that nothing has changed. Then build 0.0.1 with the debug key of another computer; the app must say that the key is wrong, and Android must not ask at all. Then switch the emulator to flight mode during the download and try again afterwards.

Until 0.4 is published, the release that is found is 0.3.3. It cannot update itself, but shows that the installation works. This is a step back in the code: if 0.4 has changed the database, 0.3.3 cannot open the notes afterwards. Then step 4 only counts when the release that is found is 0.4 or newer. From 0.4 on, install the released 0.4.0 itself and let it update to the next version.

For the next version: raise `versionCode` and `versionName` in `app/build.gradle.kts`, and write its release notes here.
