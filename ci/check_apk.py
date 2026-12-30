#!/usr/bin/env python3
"""Checks what is inside a release APK. The unit tests see the sources, but not what the build makes of them.

    ./gradlew :app:assembleRelease
    ci/check_apk.py public app/build/outputs/apk/release/app-release.apk

A new permission or exported component has to be added here on purpose, and usually to PRIVACY.md as well.
"""

import argparse
import sys
from pathlib import Path

from apk import Apk

APP_IDS = {"public": "io.github.artemiuss.mdnotes", "personal": "io.github.artemiuss.notes"}
CODE = "io.github.artemiuss.notes"   # the package of the classes, the same in both builds

PERMISSIONS = {
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    # The app lock.
    "android.permission.USE_BIOMETRIC",
    "android.permission.USE_FINGERPRINT",
    # WorkManager, for the sync in the background.
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.RECEIVE_BOOT_COMPLETED",
    "android.permission.WAKE_LOCK",
    # Only the app itself has it. AndroidX protects its receivers with it.
    "{app}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
}

# The update from within the app. Only the public version is on GitHub, so the personal one cannot use it.
UPDATE_PERMISSIONS = {
    "android.permission.REQUEST_INSTALL_PACKAGES",
    "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION",
}

# What other apps can start, with the permission that they need for it.
EXPORTED = {
    f"{CODE}.MainActivity": None,
    f"{CODE}.ShareActivity": None,
    # From the libraries. Only Android or Google Play services have these permissions.
    "androidx.work.impl.background.systemjob.SystemJobService": "android.permission.BIND_JOB_SERVICE",
    "androidx.work.impl.diagnostics.DiagnosticsReceiver": "android.permission.DUMP",
    "androidx.profileinstaller.ProfileInstallReceiver": "android.permission.DUMP",
    "com.google.android.gms.auth.api.signin.RevocationBoundService":
        "com.google.android.gms.auth.api.signin.permission.REVOCATION_NOTIFICATION",
}

SHORTCUTS = [("new_note", f"{CODE}.NewNoteActivity")]

# Version 0.3.2 had 5.6 MB, most of it fonts. In 0.4, about 60 languages came to it.
MAX_BYTES = 8_000_000


def problems(apk, build, max_bytes=MAX_BYTES):
    """Returns a sentence for everything that is not as expected."""
    app = APP_IDS[build]
    found = []

    def compare(what, expected, actual):
        if expected != actual:
            found.append(f"{what}: expected {expected}, but it is {actual}")

    compare("App ID", app, apk.app_id)
    compare("minSdk", "26", next(apk.manifest.all("uses-sdk")).get("minSdkVersion"))
    # aapt2 writes the attribute only if it was set.
    for attribute in ("debuggable", "testOnly", "usesCleartextTraffic", "profileable"):
        if apk.application.get(attribute, "false") != "false":
            found.append(f"The application is {attribute}")
    compare("allowBackup", "false", apk.application.get("allowBackup"))

    permissions = {element.get("name") for name in ("uses-permission", "uses-permission-sdk-23") for element in apk.manifest.all(name)}
    expected = {name.format(app=app) for name in PERMISSIONS | (UPDATE_PERMISSIONS if build == "public" else set())}
    found += [f"New permission: {name}" for name in sorted(permissions - expected)]
    found += [f"Missing permission: {name}" for name in sorted(expected - permissions)]

    components = [element for name in ("activity", "activity-alias", "service", "receiver", "provider") for element in apk.application.all(name)]
    # Without the attribute, a component with an intent filter would be exported on older Android versions.
    exported = {
        element.get("name"): element.get("permission") for element in components
        if element.get("exported", "true" if any(element.all("intent-filter")) else "false") != "false"
    }
    for name in sorted(exported.keys() | EXPORTED.keys()):
        if name not in exported:
            found.append(f"Not exported any more: {name}")
        elif name not in EXPORTED:
            found.append(f"Newly exported, so other apps can start it: {name}")
        else:
            compare(f"Permission to start {name}", EXPORTED[name], exported[name])

    found += shortcut_problems(apk, app, {element.get("name") for element in components})
    size = apk.path.stat().st_size
    if size > max_bytes:
        found.append(f"The file has {size:,} bytes, more than {max_bytes:,}")
    return found


def shortcut_problems(apk, app, components):
    """The menu of the app icon. Android reads this file without the resources of the app, so a reference to a string is not
    replaced by its value: it stays something like `@2131755075`, no app has that ID, and the launcher cannot start it."""
    launcher = [
        element.get("resource") for activity in apk.application.all("activity") for element in activity.all("meta-data")
        if element.get("name") == "android.app.shortcuts"
    ]
    if not launcher:
        return ["The app icon has no menu"]
    found = []
    shortcuts = []
    for shortcut in apk.xml(apk.resource_file(launcher[0])).all("shortcut"):
        for intent in shortcut.all("intent"):
            shortcuts.append((shortcut.get("shortcutId"), intent.get("targetClass")))
            if intent.get("targetPackage") != app:
                found.append(f"A launcher cannot start the shortcut {shortcut.get('shortcutId')}: targetPackage must be literally {app}, but it is {intent.get('targetPackage')}")
            if intent.get("targetClass") not in components:
                found.append(f"The shortcut {shortcut.get('shortcutId')} starts {intent.get('targetClass')}, which is not in the manifest")
    if shortcuts != SHORTCUTS:
        found.append(f"Shortcuts: expected {SHORTCUTS}, but there are {shortcuts}")
    return found


def main():
    parser = argparse.ArgumentParser(description="Checks the contents of a release APK.")
    parser.add_argument("build", choices=APP_IDS)
    parser.add_argument("apk", type=Path)
    arguments = parser.parse_args()
    apk = Apk(arguments.apk)
    found = problems(apk, arguments.build)
    print(f"{arguments.apk}: {apk.app_id} {apk.version_name} ({apk.version_code}), {arguments.apk.stat().st_size:,} bytes")
    for problem in found:
        print(f"- {problem}")
    if found:
        sys.exit(1)
    print("As expected.")


if __name__ == "__main__":
    main()
