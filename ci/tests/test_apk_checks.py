"""The checks of an APK, with contents as aapt2 prints them. Neither the Android SDK nor an APK is needed."""

import hashlib
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import check_apk  # noqa: E402
import check_release  # noqa: E402
from apk import Apk, build_tool, parse_xmltree  # noqa: E402

APP = check_apk.APP_IDS["public"]
ANDROID = "http://schemas.android.com/apk/res/android:"


def element(depth, tag, /, **attributes):
    lines = [f"{'  ' * depth}E: {tag} (line=1)"]
    for key, value in attributes.items():
        text = value if value in ("true", "false") or value[0] in "@0123456789" else f'"{value}" (Raw: "{value}")'
        lines.append(f"{'  ' * depth}  A: {ANDROID}{key}(0x01010003)={text}")
    return "\n".join(lines)


def manifest(app=APP, application=(), permissions=(), components=(), updates=True):
    known = check_apk.PERMISSIONS | (check_apk.UPDATE_PERMISSIONS if updates else set())
    parts = [
        "N: android=http://schemas.android.com/apk/res/android (line=2)",
        f'  E: manifest (line=2)\n    A: package="{app}" (Raw: "{app}")',
        element(2, "uses-sdk", minSdkVersion="26"),
        *(element(2, "uses-permission", name=name.format(app=app)) for name in [*known, *permissions]),
        element(2, "application", allowBackup="false", **dict(application)),
        element(3, "activity", name=f"{check_apk.CODE}.MainActivity", exported="true"),
        element(4, "meta-data", name="android.app.shortcuts", resource="@0x7f140002"),
        element(3, "activity", name=f"{check_apk.CODE}.NewNoteActivity", exported="false"),
        *(element(3, "service", name=name, exported="true", **({"permission": permission} if permission else {}))
          for name, permission in check_apk.EXPORTED.items() if not name.endswith(".MainActivity")),
        *components,
    ]
    return "\n".join(parts)


def shortcuts(package=APP):
    return "\n".join((
        element(0, "shortcuts"),
        element(1, "shortcut", shortcutId="new_note"),
        element(2, "intent", targetClass=f"{check_apk.CODE}.NewNoteActivity", targetPackage=package),
    ))


class CheckApkTest(unittest.TestCase):
    def problems(self, build="public", package=APP, size=5_000_000, **changes):
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder, "app.apk")
            with file.open("wb") as opened:
                opened.truncate(size)
            files = {"AndroidManifest.xml": manifest(**changes), "res/Eq.xml": shortcuts(package)}
            with mock.patch.object(Apk, "xml", lambda _, name: parse_xmltree(files[name])), \
                    mock.patch.object(Apk, "resource_file", lambda _, reference: {"@0x7f140002": "res/Eq.xml"}[reference]):
                return check_apk.problems(Apk(file), build)

    def test_as_expected(self):
        self.assertEqual([], self.problems())
        personal = check_apk.APP_IDS["personal"]
        self.assertEqual([], self.problems("personal", personal, app=personal, updates=False))

    def test_the_shortcut_of_0_3_2(self):
        problem, = self.problems(package="@0x7f110024")
        self.assertIn("A launcher cannot start the shortcut new_note", problem)

    def test_only_the_public_version_can_update_itself(self):
        personal = check_apk.APP_IDS["personal"]
        self.assertEqual([f"New permission: {name}" for name in sorted(check_apk.UPDATE_PERMISSIONS)], self.problems("personal", personal, app=personal))
        self.assertEqual([f"Missing permission: {name}" for name in sorted(check_apk.UPDATE_PERMISSIONS)], self.problems(updates=False))

    def test_the_wrong_build(self):
        self.assertIn("App ID: expected io.github.artemiuss.notes, but it is io.github.artemiuss.mdnotes", self.problems("personal"))

    def test_changes_that_somebody_has_to_agree_to(self):
        self.assertEqual(["The application is debuggable"], self.problems(application={"debuggable": "true"}))
        self.assertEqual(["New permission: android.permission.CAMERA"], self.problems(permissions=["android.permission.CAMERA"]))
        opened = element(3, "receiver", name="x.Open", exported="true")
        self.assertEqual(["Newly exported, so other apps can start it: x.Open"], self.problems(components=[opened]))
        forgotten = element(3, "receiver", name="x.Old") + "\n" + element(4, "intent-filter")
        self.assertEqual(["Newly exported, so other apps can start it: x.Old"], self.problems(components=[forgotten]))
        self.assertEqual(1, len(self.problems(size=9_000_000)))

    def test_the_newest_tools_are_used(self):
        with tempfile.TemporaryDirectory() as sdk, mock.patch.dict("os.environ", ANDROID_HOME=sdk):
            for version in ("9.0.0", "36.0.0", "36.1.0"):
                Path(sdk, "build-tools", version).mkdir(parents=True)
            for version in ("9.0.0", "36.0.0"):
                Path(sdk, "build-tools", version, "aapt2").touch()
            self.assertEqual(f"{sdk}/build-tools/36.0.0/aapt2", build_tool("aapt2"))


class CheckReleaseTest(unittest.TestCase):
    KEY = "ca" * 32

    def problems(self, file="notes-0.4.0.apk", key=KEY, version="0.4.0", app=APP, notes=None):
        with tempfile.TemporaryDirectory() as folder:
            Path(folder, file).write_bytes(b"apk")
            apk = mock.Mock(path=Path(folder, file), app_id=app, version_name=version)
            apk.certificate_digests.return_value = [key]
            with mock.patch.object(check_release, "Apk", return_value=apk):
                checksum = hashlib.sha256(b"apk").hexdigest()
                return check_release.problems("v0.4.0", Path(folder), f"```\n{self.KEY}\n```", checksum if notes is None else notes)

    def test_as_expected(self):
        self.assertEqual([], self.problems())

    def test_everything_that_can_be_wrong(self):
        self.assertIn("Certificate", self.problems(key="0" * 64)[0])
        self.assertIn("App ID", self.problems(app=check_apk.APP_IDS["personal"])[0])
        self.assertIn("Version", self.problems(version="0.3.3")[0])
        self.assertIn("checksum", self.problems(notes="")[0])
        self.assertIn("exactly the file notes-0.4.0.apk", self.problems(file="app-release.apk")[0])


if __name__ == "__main__":
    unittest.main()
