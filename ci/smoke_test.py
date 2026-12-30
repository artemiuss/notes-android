#!/usr/bin/env python3
"""Installs a release build on a phone or an emulator and uses it like a person.

    ./gradlew :app:assembleRelease :test-launcher:assembleDebug
    ci/smoke_test.py --serial emulator-5554 app/build/outputs/apk/release/app-release.apk

This removes the app with its notes first, and changes the home screen and the language. So it only runs on an emulator.
"""

from pathlib import Path

from apk import Apk
from phone import Adb, Failure, Strings, first_of, first_of_id
from steps import ROOT, Notes, Report, arguments

RESOURCES = ROOT / "app/src/main/res"
LAUNCHER_APK = ROOT / "ci/launcher/build/outputs/apk/debug/test-launcher-debug.apk"


class Smoke:
    def __init__(self, phone):
        self.phone = phone

    def parts(self):
        return [
            ("write and save", self.write_and_save),
            ("do not save", self.do_not_save),
            ("process killed", self.process_killed),
            ("formatted view", self.formatted_view),
            ("settings", self.settings),
            ("shortcut", self.shortcut),
            ("widget", self.widget),
            ("widget with a note", self.note_widget),
            ("shared text", self.shared_text),
            ("rotation", self.rotation),
            ("Russian", lambda: self.language("ru-RU", "ru", right_to_left=False)),
            ("Arabic", lambda: self.language("ar-EG", "ar", right_to_left=True)),
            # Before Android 13, it is the language of the whole phone, and the next test begins with it.
            ("English again", lambda: self.language("en-US", "en", right_to_left=False)),
        ]

    def again(self):
        """Each part begins at the list, whatever the one before has left."""
        self.phone.stop_app()
        self.phone.start_at_list()

    def write_and_save(self):
        self.again()
        self.phone.write_note("Milk and bread")
        self.phone.expect_no_keyboard()
        self.phone.find(self.phone.strings["new_note_name"])

    def do_not_save(self):
        self.again()
        self.phone.write_note("Water")
        self.phone.open_note("Water")
        self.phone.append(" and salt")
        self.phone.leave_note("do_not_save")
        self.phone.expect_no_keyboard()
        self.phone.open_note("Water")
        self.phone.field("Water")

    def process_killed(self):
        self.again()
        self.phone.write_note("Tea")
        self.phone.open_note("Tea")
        text = self.phone.append(" with lemon")
        self.phone.adb.sleep(7)   # docs/SPEC.md, section 7: saved at least every 5 seconds
        self.again()
        self.phone.open_note(text)
        self.phone.field(text)

    def formatted_view(self):
        self.again()
        text = "# Plan\nBuy **good** bread"
        self.phone.begin_note(text)
        self.phone.tap(self.phone.strings["read_note"])
        self.phone.find("Plan")
        self.phone.find_part("Buy good bread")
        self.phone.tap(self.phone.strings["edit_note"])
        self.phone.field(text)
        self.phone.leave_note()

    def settings(self):
        self.again()
        self.phone.open_settings()
        self.phone.choose("theme_dark")
        self.again()
        self.phone.open_settings()
        self.phone.expect_chosen("theme_dark")
        self.phone.choose("theme_system")
        self.phone.tap(self.phone.scroll_down_to(self.phone.strings["licenses"]))
        self.phone.find_part("SIL Open Font License")

    def shortcut(self):
        """The menu of the app icon. In 0.3.2, this ended with "Shortcut could not be started"."""
        self.phone.stop_app()
        self.phone.ask_launcher("--es shortcut new_note")
        self.expect_empty_note()
        self.phone.type("From the icon")
        self.phone.leave_note()
        self.phone.find_part("From the icon")

    def expect_empty_note(self):
        def opened(nodes):
            for node in nodes:
                if node.text.startswith("Failed: "):
                    raise Failure(f"The launcher could not do it: {node.text}")
            return first_of_id(nodes, "note_text")
        self.phone.wait("an empty note", opened)
        self.phone.field("")

    def widget(self):
        self.again()   # Android does not update the widget of an app that was stopped
        self.phone.ask_launcher("--es widget .NewNoteWidget")
        self.phone.find("Widget shown")
        self.tap_widget("widget_new", "new_note", lambda nodes: first_of_id(nodes, "note_text"))
        self.phone.field("")
        self.phone.tap(self.phone.strings["back"])   # nothing was typed, so there is no question
        self.phone.at_list()
        self.phone.back_to_launcher()
        self.tap_widget("widget_notes", "app_name", lambda nodes: first_of(nodes, self.phone.strings["search"]))

    def note_widget(self):
        self.again()
        self.phone.begin_note("* [ ] Cheese")
        self.phone.leave_note()
        self.phone.ask_launcher("--es widget .NoteWidget")
        self.phone.find(self.phone.strings["widget_choose_title"])
        self.phone.tap(self.phone.find_part("Cheese"))
        self.phone.find("Widget shown")
        self.tap_widget("widget_box", "widget_box_open", lambda nodes: first_of(nodes, self.phone.strings["widget_box_done"]))
        self.tap_widget("widget_text", "Cheese", lambda nodes: first_of_id(nodes, "note_text"))
        self.phone.field("* [x] Cheese")
        self.phone.tap(self.phone.strings["back"])   # the tick was saved, so there is no question
        self.phone.at_list()

    def tap_widget(self, half, label, opened):
        """The buttons work only once the app has filled the widget, which happens a moment after it appears."""
        label = self.phone.strings.texts.get(label, label)
        for _ in range(5):
            self.phone.tap(self.phone.wait(half, lambda nodes: first_of_id(nodes, half) or first_of(nodes, label)))
            try:
                return self.phone.wait("an answer to the tap", opened, patience=8)
            except Failure:
                continue
        raise Failure(f"A tap on {half} does nothing")

    def shared_text(self):
        text = "Shared: 2 < 3 & more"
        self.phone.stop_app()
        self.phone.share(text)
        self.phone.field(text)
        self.phone.leave_note_asked_or_not()
        self.phone.find_part(text)

    def rotation(self):
        self.again()
        self.phone.begin_note("Turn me")
        try:
            self.phone.rotate(landscape=True)
            self.phone.field("Turn me")
        finally:
            self.phone.rotate(landscape=False)
        self.phone.field("Turn me")
        self.phone.leave_note()

    def language(self, tag, folder, right_to_left):
        """Mirrored or not depends on the language of the phone, also if the app has no texts in it."""
        self.phone.set_language(tag)
        self.phone.strings = Strings(RESOURCES, folder)
        self.phone.start_at_list()
        nodes = self.phone.screen()
        if (first_of(nodes, self.phone.strings["new_note"]).center[0] < nodes[0].right // 2) != right_to_left:
            raise Failure(f"The button for a new note is on the wrong side for {tag}")
        text = f"Written in {tag}"
        self.phone.write_note(text)
        self.phone.open_note(text)
        self.phone.field(text)
        self.phone.tap(self.phone.strings["back"])
        self.phone.at_list()
        self.phone.open_settings()
        self.phone.find(self.phone.strings["theme_dark"])


def run(phone, apk, version, launcher_apk, only=None):
    phone.prepare()
    phone.adb("uninstall", phone.app, check=False)
    phone.install(apk)
    phone.expect_version(version)
    phone.install_launcher(launcher_apk)
    smoke = Smoke(phone)
    report = Report(phone)
    for name, part in smoke.parts():
        if not only or name in only:
            report.run(name, part)
    report.end()


def main():
    parser = arguments("Uses a release build on an emulator like a person.")
    parser.add_argument("apk", type=Path)
    parser.add_argument("--launcher", type=Path, default=LAUNCHER_APK)
    names = [name for name, _ in Smoke(None).parts()]
    parser.add_argument("--only", action="append", choices=names, help="this part, to look for an error; can be repeated")
    options = parser.parse_args()
    apk = Apk(options.apk)
    phone = Notes(Adb(options.serial), apk.app_id, options.out, Strings(RESOURCES))
    run(phone, options.apk, apk.version_name, options.launcher, options.only)


if __name__ == "__main__":
    main()
