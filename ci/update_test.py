#!/usr/bin/env python3
"""Installs an older version, writes a note and changes a setting, and installs the new version over it.

    ci/update_test.py --old-resources ../old/app/src/main/res old.apk new.apk

Both files need the same signature, or Android refuses the update. The app is removed first, so this is only for an emulator.
"""

from pathlib import Path

from apk import Apk
from phone import Adb, Strings
from steps import ROOT, Notes, Report, arguments

TEXT = "Written before the update"


def run(phone, old, old_strings, new, new_strings):
    """[old] and [new] are pairs of a file and its version."""
    def before():
        phone.start_at_list()
        phone.write_note(TEXT)
        phone.open_settings()
        phone.choose("theme_dark")
        phone.leave_settings()

    def after():
        phone.stop_app()
        phone.install(new[0])
        phone.expect_version(new[1])
        phone.strings = new_strings
        phone.start_at_list()
        phone.open_note(TEXT)
        phone.field(TEXT)
        phone.tap(phone.strings["back"])
        phone.at_list()
        phone.open_settings()
        phone.expect_chosen("theme_dark")

    phone.prepare()
    phone.adb("uninstall", phone.app, check=False)
    phone.install(old[0])
    phone.expect_version(old[1])
    phone.strings = old_strings
    report = Report(phone)
    report.run(f"write with {old[1]}", before)
    if not report.failed:
        report.run(f"update to {new[1]}", after)
    report.end()


def main():
    parser = arguments("Updates the app on an emulator and looks for the note and the setting from before.")
    parser.add_argument("old", type=Path)
    parser.add_argument("new", type=Path)
    parser.add_argument("--old-resources", type=Path, required=True, help="app/src/main/res of the old version")
    options = parser.parse_args()
    old, new = Apk(options.old), Apk(options.new)
    if (old.app_id, old.certificate_digests()) != (new.app_id, new.certificate_digests()):
        parser.error("The files have different app IDs or signatures, so one cannot update the other")
    phone = Notes(Adb(options.serial), new.app_id, options.out, None)
    run(
        phone,
        (options.old, old.version_name), Strings(options.old_resources),
        (options.new, new.version_name), Strings(ROOT / "app/src/main/res"),
    )


if __name__ == "__main__":
    main()
