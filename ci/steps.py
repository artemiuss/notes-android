"""What a user does in the app, for the tests on a phone. The names of the texts are those in strings.xml."""

import argparse
import sys
from pathlib import Path

from phone import Failure, Phone, first_of, is_checked

ROOT = Path(__file__).parent.parent


class Notes(Phone):
    def at_list(self):
        """Only the list has the button for the search."""
        return self.find(self.strings["search"])

    def start_at_list(self):
        self.start_app()
        self.at_list()

    def begin_note(self, text):
        self.tap(self.strings["new_note"])
        self.field("")
        self.type(text)
        self.field(text)

    def append(self, more):
        """At the end of the last line. The tap is below a short text, which puts the cursor into that line."""
        before = self.typed(self.field())
        self.tap(self.field())
        self.key("MOVE_END")
        self.type(more)
        return self.typed(self.field(before + more))

    def leave_note(self, answer="save"):
        """Closes a changed note and answers the question, which has to come."""
        self.tap(self.strings["back"])
        self.find(self.strings["save_question"])
        self.tap(self.strings[answer])
        self.at_list()
        self.expect_no_keyboard()

    def expect_no_keyboard(self):
        """It would hide the button for a new note, and [screen] does not show it."""
        self.wait("the keyboard to go", lambda _: "mInputShown=false" in self.shell("dumpsys input_method", check=False))

    def leave_note_asked_or_not(self):
        self.tap(self.strings["back"])
        question = self.strings["save_question"]
        shown = self.wait(
            "the list or the question",
            lambda nodes: first_of(nodes, self.strings["search"], question),
        )
        if shown.text == question:
            self.tap(self.strings["save"])
        self.at_list()

    def write_note(self, text):
        self.begin_note(text)
        self.leave_note()
        self.find_part(text.split("\n")[0])

    def open_note(self, text):
        """[text] is what the list shows of it."""
        self.tap(self.find_part(text))
        self.field()

    def open_settings(self):
        self.tap(self.strings["more_options"])
        self.tap(self.strings["settings"])
        self.find(self.strings["theme"])

    def leave_settings(self):
        self.tap(self.strings["back"])
        self.at_list()

    def choose(self, option):
        self.tap(self.strings[option])
        self.expect_chosen(option)

    def expect_chosen(self, option):
        self.wait(f"the choice of {self.strings[option]!r}", lambda nodes: is_checked(nodes, self.strings[option]))

    def scroll_down_to(self, text):
        """The end of a long screen."""
        for _ in range(12):
            nodes = self.screen()
            if found := first_of(nodes, text):
                return found
            width, height = nodes[0].right, nodes[0].bottom
            self.shell(f"input swipe {width // 2} {height * 3 // 4} {width // 2} {height // 4} 300")
        raise Failure(f"{text!r} is not on this screen")

    def expect_version(self, name):
        installed = self.shell(f"dumpsys package {self.app} | grep -m1 versionName")
        if installed != f"versionName={name}":
            raise Failure(f"Expected version {name}, but {installed} is installed")


class Report:
    """Runs one part after the other. A failed one does not stop the rest, because every run on GitHub takes minutes."""

    def __init__(self, phone):
        self.phone = phone
        self.failed = []
        self.crashes = 0

    def run(self, name, part):
        started = self.phone.adb.now()
        problem = None
        try:
            part()
        except Failure as failure:
            problem = str(failure)
        crashes = self.phone.crashes()
        if len(crashes) > self.crashes:
            problem = "\n".join(filter(None, [problem, "The app crashed or hung:", *crashes[self.crashes:]]))
        self.crashes = len(crashes)
        seconds = self.phone.adb.now() - started
        print(f"{'FAILED' if problem else 'ok':6} {name} ({seconds:.0f} s)", flush=True)
        if problem:
            print("       " + problem.replace("\n", "\n       "), flush=True)
            self.failed.append(name)
            self.phone.record(f"{len(self.failed)}-{name.replace(' ', '-')}")

    def end(self):
        if self.failed:
            print(f"{len(self.failed)} failed: {', '.join(self.failed)}. Screenshots and logs: {self.phone.folder}")
            sys.exit(1)
        print("Everything works.")


def arguments(description):
    parser = argparse.ArgumentParser(description=description)
    parser.add_argument("--serial", help="which phone, as in `adb devices`")
    parser.add_argument("--out", type=Path, default=ROOT / "build/phone", help="where screenshots and logs of failures go")
    return parser
