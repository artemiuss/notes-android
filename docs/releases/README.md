# Releases

One file per version. Its text becomes the description of the release on GitHub.

## Checklist

Written for 0.3.2, which was released on 2026-12-30. Everything was done except step 8, the update with Obtainium.

Do the steps in this order. CI only tests; the APK, the tag and the release are made by hand.

1. **Sign-in:** the public build connects to Google Drive on a phone and syncs a note in both directions. Use a folder with copies of notes. Compare what Google's screens show with the README.
2. **Screenshots:** if the app looks different, replace [`screenshots.png`](../images/screenshots.png). It is put together from three screens: list with a conflict, editor in the dark theme, comparison. `./gradlew :app:recordRoborazziDebug` writes single screens to `app/build/outputs/roborazzi`.
3. **Merge** `features-0.3` and the documents into `main`, push, and wait until CI is green. Open the README on GitHub and try its links.
4. **Tag** that commit as `v0.3.2`, for now only locally.
5. **APK:** build it from the tag, on the computer with the signing key and without `-Pnotes.personal`:

   ```sh
   ./gradlew :app:assembleRelease
   cd app/build/outputs/apk/release
   cp app-release.apk notes-0.3.2.apk
   aapt2 dump badging notes-0.3.2.apk | head -1     # io.github.artemiuss.mdnotes, versionCode 6, 0.3.2
   apksigner verify --print-certs notes-0.3.2.apk   # the SHA-256 digest from the README
   sha256sum notes-0.3.2.apk
   ```

   `aapt2` and `apksigner` are in the `build-tools` of the Android SDK. Install this file over the build from step 1. Notes, settings and the sign-in must still be there. The checksum depends on the commit, so do not take it from an earlier build.
6. **Release:** push the tag and create the release for it on GitHub: title `Notes 0.3.2`, text from [`0.3.2.md`](0.3.2.md) with the checksum added under "Check the file", file `notes-0.3.2.apk`. Mark it as the latest release, not as a pre-release, or `releases/latest` does not find it. From 0.4 on, the app itself looks there too: the tag must be `v` and the `versionName`, such as `v0.4.0`, and a tag with a suffix, such as `v0.4.0-rc.1`, is not announced to users.
7. **Download:** open <https://github.com/artemiuss/notes-android/releases/latest> without being signed in to GitHub, download the APK, and compare its checksum with step 5. Try the link on the [home page](https://artemiuss.github.io/notes-android/) as well.
8. **Obtainium:** on a phone or emulator without the app, install an older public build and write a note: check out commit `344f039` (0.3.1) in a second worktree and build it as in step 5. Add the repository to Obtainium and update to 0.3.2. The note must still be there.
9. **Profile README** (repository `artemiuss/artemiuss`): replace "In development, no public release yet." with a link to the latest release.

For the next version: raise `versionCode` and `versionName` in `app/build.gradle.kts`, and write its release notes here.
