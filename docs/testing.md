# Tests

What the tests of the sync have to prove is in the [specification](SPEC.md#9-testing). This page says what GitHub Actions runs, and how to run the same here.

## What runs when

| Job | Every push to a branch | `main`, pull requests, by hand | Nightly | Release published | Time |
|---|---|---|---|---|---|
| Python scripts | yes | yes | | | 1 min |
| App and Kotlin modules: unit tests, lint, 20,000 sync runs | yes | yes | | | 8–10 min |
| Release APK: build and check both versions | yes | yes, with the last release | | | 5–7 min |
| Android API 26, 30 and 36: use the release build, update to it | | yes, after "Release APK" | | | 8–12 min each, side by side |
| Sync simulation with 3 million new seeds | | | yes | | 15–25 min |
| Published release: download and check the APK | | | | yes | 1 min |

The jobs run side by side, so a push to a branch takes about 10 minutes and one to `main` about 20. Only the time of the unit tests is measured; the others are estimates. A tag starts nothing, because its commit was tested before. To test a branch on the emulators before it is merged: `gh workflow run ci.yml --ref <branch>`.

`main` takes only commits that have passed "Python scripts", "App and Kotlin modules" and "Release APK" already. So a change goes to a branch first, and `main` is then moved to the same commit:

```sh
git push origin my-branch          # wait until its run is green
git push origin my-branch:main
```

If `main` has moved in the meantime, rebase the branch on it and let it be tested again. The names of the three jobs are part of the rule on GitHub (Settings → Rules → Rulesets), so a job that gets another name has to be changed there too. Force pushes to `main` are refused.

If a job on an emulator fails, its run has the screenshots, the elements on the screen and the log as a download.

## The release build on Android

The unit tests run the classes on a computer. They see neither what R8 leaves of the app nor how Android reads its files. In 0.3.2, all of them passed, but "New note" in the menu of the app icon did not start.

[`ci/smoke_test.py`](../ci/smoke_test.py) installs the release build and uses it over adb: it reads the screen with `uiautomator`, taps and types. It writes and saves notes, answers "Save the changes?" and looks whether the keyboard has gone, kills the process, looks at the formatted view, changes a setting, shares a text into the app, ticks a box in the widget of a note, turns the phone, and does the main things in Russian and in Arabic. A crash in the log fails the test as well.

- **Why a script and not a test APK with UI Automator:** nothing is added to the app or to the build, and killing the process, updating the app and changing the language are commands of adb anyway.
- **Menu of the app icon and widget:** Android lets only the home screen start the one and show the other. The small app in [`ci/launcher`](../ci/launcher) becomes the home screen and does both with the same functions as a real launcher.
- **Why this finds the error of 0.3.2:** Android reads `shortcuts.xml` with its own resources and not with those of the app (`ShortcutParser` calls `Intent.parseIntent(service.mContext.getResources(), …)`, in Android 8, 11 and 16). A reference such as `@string/…` stays a number, `startShortcut` finds no such activity and throws `ActivityNotFoundException`. The check of the APK finds it too, without an emulator.

[`ci/update_test.py`](../ci/update_test.py) builds the last release from its tag, because the APK on GitHub is signed with another key. It writes a note and changes the theme there, installs the new build over it, and looks for both.

Both tests **remove the app with its notes** first, so they stop if the phone is not an emulator. On a running emulator:

```sh
./gradlew :app:assembleRelease :test-launcher:assembleDebug
ci/smoke_test.py --serial emulator-5554 app/build/outputs/apk/release/app-release.apk
ci/smoke_test.py --serial emulator-5554 --only widget --only rotation app/build/outputs/apk/release/app-release.apk
```

The scripts find buttons by the names of their texts in `strings.xml`. If a text gets another name or a screen another order, [`ci/steps.py`](../ci/steps.py) has to follow.

## The APK file

```sh
ci/check_apk.py public app/build/outputs/apk/release/app-release.apk
ci/check_release.py v0.4.0 <folder with the downloaded APK> --notes <file with the description of the release>
```

The first one checks the app ID, the exact list of permissions, what other apps can start, the menu of the app icon, the size, and that the app cannot be debugged. A new permission has to be added to its list on purpose. The second one compares the certificate with the README, the version with the tag, and the checksum with the description of the release.

## A failure of the nightly simulation

The seeds are new every night. The summary of the run says which ones, and the message of the failure has the command that repeats the failed one:

```sh
./gradlew :sync-core:test --tests '*SimulationTest' -Psimulation.seed=1500000003
./gradlew :sync-core:test --tests '*SimulationTest' -Psimulation.start=1500000001 -Psimulation.runs=3000000
```

GitHub stops nightly runs after 60 days without a commit in the repository and says so in an e-mail.

## Accessibility

`AccessibilityTest` looks at the main screens in the light and the dark theme and with a large font. Everything that can be tapped needs a name and an area of 48 dp by 48 dp, and texts a contrast of 4.5 to 1. The one exception: the buttons above the open note are only 40 dp apart, so that its name has more room.

## Downloads

Maven Central answers 429 if a build asks for too much at once. CI therefore restores what an earlier run has downloaded, also after a change of a version, and Gradle tries again for about 4 minutes. Robolectric loads its copies of Android itself and does not try again; they are in the same cache.
