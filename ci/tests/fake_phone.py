"""A pretended phone behind the interface of adb, so that the scripts can be tested without an emulator. It knows only the
commands that they use and a rough copy of the screens. Every other command is an error."""

import re
import shlex
import sys
from pathlib import Path
from xml.sax.saxutils import quoteattr

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from phone import CODE, LAUNCHER, Failure, Strings  # noqa: E402

RESOURCES = Path(__file__).resolve().parents[2] / "app/src/main/res"
APP = "io.github.artemiuss.mdnotes"


class FakePhone:
    """[broken] is a set of defects: what the test on a real phone must find."""

    def __init__(self, api=30, broken=()):
        self.api, self.broken = api, set(broken)
        self.time = 0
        self.installed = {}
        self.versions = {}
        self.home = None
        self.may_bind = False
        self.language = "en-US"
        self.landscape = False
        self.log = []
        self.crash_log = ""
        self.notes = []
        self.theme = "theme_system"
        self.screen = "launcher"
        self.status = "Test launcher"
        self.widget = None   # the end of its class name
        self.running = False
        self.process = 123
        self.editor = None
        self.dump = ""

    # --- adb ---

    def now(self):
        return self.time

    def sleep(self, seconds):
        self.time += seconds

    def __call__(self, *arguments, check=True, timeout=0, binary=False):
        self.time += 0.1
        if binary:
            return b"picture"
        command, *rest = arguments
        if command == "shell" and len(rest) == 1:
            return "".join(self.shell(part.strip()) for part in split_commands(rest[0]))
        if command == "exec-out":
            return self.dump
        if command == "install":
            self.installed[APP if "launcher" not in rest[-1] else LAUNCHER] = self.versions.get(rest[-1], "")
            if "loses notes" in self.broken and self.notes:
                self.notes = []
            return "Success"
        if command == "uninstall":
            self.installed.pop(rest[0], None)
            return ""
        if command == "logcat":
            return self.crash_log if "crash" in rest else "\n".join(self.log) if "events" in rest and "-d" in rest else ""
        if command in ("root", "wait-for-device"):
            return ""
        raise AssertionError(f"Unknown: adb {arguments}")

    def shell(self, command):
        words = shlex.split(command.removesuffix(" 2>&1"))
        match words:
            case ["getprop", "ro.build.version.sdk"]: return str(self.api)
            case ["getprop", "ro.hardware"]: return "husky" if "real phone" in self.broken else "ranchu"
            case ["getprop", "ro.boot.qemu" | "ro.kernel.qemu"]: return ""
            case ["getprop", "sys.boot_completed"]: return "1"
            case ["getprop", "persist.sys.locale"]: return self.language
            case ["setprop", "persist.sys.locale", tag]:
                assert self.api < 33
                self.language = tag
            case ["cmd", "locale", "set-app-locales", app, "--user", "0", "--locales", tag]:
                assert app == APP and self.api >= 33
                self.language = tag
            case ["cmd", "locale", "get-app-locales", *_]: return f"Locales for {APP} for user 0 are [{self.language}]"
            case ["setprop", "sys.boot_completed", "0"] | ["stop"] | ["svc", *_] | ["wm", "dismiss-keyguard"] | ["logcat", *_]: pass
            case ["start"]: self.running, self.screen = False, "launcher"
            case ["settings", "put", "system", "user_rotation", value]: self.landscape = value == "1"
            case ["settings", "put", *_] | ["rm", *_]: pass
            case ["uiautomator", "dump", _]: self.dump = self.draw()
            case ["pm", "path", app]: return f"package:/data/{app}" if app in self.installed else ""
            case ["pidof", _]: return str(self.process) if self.running else ""
            case ["dumpsys", "input_method"]: return "  mShowRequested=false mInputShown=false"
            case ["id", "-u"]: return "0"
            case ["dumpsys", "package", *_]: return f"    versionName={self.installed[APP]}"
            case ["cmd", "package", "set-home-activity", "--user", "0", home]:
                self.home = home
                return "Success"
            case ["appwidget", "grantbind", "--package", app, "--user", "0"]: self.may_bind = app == LAUNCHER
            case ["am", "force-stop", _]:
                # Android starts it again at once, to fill the widget on the home screen.
                self.running, self.editor = self.running and self.widget is not None, None
                self.process += 1
                if "still runs" in self.broken:
                    self.running, self.process = True, 123
                if self.screen != "launcher":
                    self.screen = "launcher"
            case ["am", "start", *rest]: return self.start(rest)
            case ["input", "tap", x, y]: self.tap(int(x), int(y))
            case ["input", "text", text]: self.type(text.replace("%s", " "))
            case ["input", "swipe", *_]: self.scrolled = True
            case ["input", "keyevent", key]: self.key(key)
            case _: raise AssertionError(f"Unknown: adb shell {command}")
        return ""

    def start(self, words):
        options = dict(zip(words[::2], words[1::2]))
        extras = {words[i + 1]: words[i + 2] for i, word in enumerate(words) if word in ("--es", "--ez")}
        if options["-n"] == f"{LAUNCHER}/.HomeActivity":
            self.screen = "launcher"
            if not extras:
                return "Starting: Intent"
            assert extras["app"] == APP
            if "shortcut" in extras:
                if "shortcut" in self.broken or self.home != f"{LAUNCHER}/.HomeActivity":
                    self.status = "Failed: android.content.ActivityNotFoundException: Shortcut could not be started"
                else:
                    self.status = "Started new_note"
                    self.open_editor(None)
            elif self.may_bind:
                self.widget, self.taps = extras["widget"], 0
                if self.widget == ".NoteWidget":
                    self.screen = "chooser"
                else:
                    self.status = "Widget shown"
        elif options["-n"] == f"{APP}/{CODE}.MainActivity":
            self.show_list()
        elif options["-n"] == f"{APP}/{CODE}.ShareActivity":
            self.notes.insert(0, extras["android.intent.extra.TEXT"])
            self.open_editor(0)
        else:
            return f"Error type 3\nError: Activity class {options['-n']} does not exist."
        return "Starting: Intent"

    # --- the app ---

    @property
    def strings(self):
        return Strings(RESOURCES, self.language.split("-")[0])

    def show_list(self):
        if "crash" in self.broken:
            self.log.append(f"I/am_crash( 500): [123,0,{APP},0,java.lang.IllegalStateException,Oops,App.kt,1]")
            self.crash_log = f"FATAL EXCEPTION: main\nProcess: {APP}, PID: 123\njava.lang.IllegalStateException: Oops\n"
            return
        self.running, self.screen, self.scrolled = True, "list", False

    def open_editor(self, index):
        self.running, self.screen = True, "editor"
        self.editor = index
        self.text = self.before = "" if index is None else self.notes[index]

    def type(self, text):
        assert self.screen == "editor"
        self.text += text
        if "not saved" not in self.broken:
            self.keep()

    def keep(self):
        if self.editor is None:
            self.notes.insert(0, self.text)
            self.editor = 0
        self.notes[self.editor] = self.text

    def key(self, key):
        if key == "KEYCODE_ENTER":
            self.type("\n")
        else:
            assert key in ("KEYCODE_MOVE_END", "KEYCODE_WAKEUP"), key

    def tap(self, x, y):
        action = next((action for (left, top, right, bottom), action in reversed(self.places) if left <= x < right and top <= y < bottom), None)
        if action:
            action()

    # --- what is on the screen ---

    def draw(self):
        width, height = (2400, 1080) if self.landscape else (1080, 2400)
        self.places = []
        self.nodes = [f'<node class="android.widget.FrameLayout" package="{APP}" bounds="[0,0][{width},{height}]">']
        self.y = 100
        getattr(self, f"draw_{self.screen}")(self.strings, width)
        return f"<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">{''.join(self.nodes)}</node></hierarchy>"

    def add(self, text="", description="", action=None, id="", x=100, checked=None):
        bounds = (x, self.y, x + 200, self.y + 80)
        self.y += 100
        inner = f'<node class="android.widget.TextView" text={quoteattr(text, {chr(10): "&#10;"})} content-desc={quoteattr(description)} ' \
                f'resource-id="{APP + ":id/" + id if id else ""}" bounds="[{bounds[0]},{bounds[1]}][{bounds[2]},{bounds[3]}]" />'
        if checked is not None:   # as Compose does it: the state is on the row and the words are inside
            inner = f'<node checkable="true" checked="{str(checked).lower()}" bounds="[0,{bounds[1]}][900,{bounds[3]}]">{inner}</node>'
        self.nodes.append(inner)
        if action:
            self.places.append((bounds, action))

    def draw_launcher(self, strings, width):
        self.add(self.status)
        def tap(action):
            self.taps += 1   # the first tap comes before the app has filled the widget
            if self.taps > 1:
                action()
        if self.widget == ".NoteWidget":
            done = "[x]" in self.notes[self.shown]
            self.add(description=strings["widget_box_done" if done else "widget_box_open"], id="widget_box", action=lambda: tap(self.tick))
            self.add(self.notes[self.shown][6:], id="widget_text", action=lambda: tap(lambda: self.open_editor(self.shown)))
        elif self.widget:
            self.add(strings["app_name"], id="widget_notes", action=lambda: tap(self.show_list))
            self.add(description=strings["new_note"], id="widget_new", action=lambda: tap(lambda: self.open_editor(None)))

    def tick(self):
        if "ticks are lost" not in self.broken:
            self.notes[self.shown] = self.notes[self.shown].replace("[ ]", "[x]")

    def draw_chooser(self, strings, width):
        def choose(index):
            self.shown, self.status, self.screen = index, "Widget shown", "launcher"
        self.add(strings["widget_choose_title"])
        for index, note in enumerate(self.notes):
            self.add(note, action=lambda index=index: choose(index))

    def draw_list(self, strings, width):
        self.add(strings["notes"])
        self.add(description=strings["search"])
        self.add(description=strings["more_options"], action=lambda: self.go("menu"))
        for index, note in enumerate(self.notes):
            self.add(strings["new_note_name"])
            self.add(note.replace("\n", " "), action=lambda index=index: self.open_editor(index))
        mirrored = self.language.startswith("ar") and "not mirrored" not in self.broken
        self.add(description=strings["new_note"], action=lambda: self.open_editor(None), x=50 if mirrored else width - 250)

    def go(self, screen):
        self.screen = screen

    def draw_menu(self, strings, width):
        self.add(strings["settings"], action=lambda: self.go("settings"))

    def draw_settings(self, strings, width):
        self.add(description=strings["back"], action=self.show_list)
        if self.scrolled:
            self.add(strings["licenses"], action=lambda: self.go("licenses"))
            return
        self.add(strings["theme"])
        for theme in ("theme_system", "theme_light", "theme_dark"):
            self.add(strings[theme], action=lambda theme=theme: setattr(self, "theme", theme), checked=self.theme == theme)

    def draw_licenses(self, strings, width):
        self.add("JetBrains Mono, SIL Open Font License 1.1")

    def draw_editor(self, strings, width):
        def back():
            self.go("question" if self.text != self.before else "list")
        self.add(description=strings["back"], action=back)
        self.add(description=strings["read_note"], action=lambda: self.go("reading"))
        self.add(self.text or strings["note_text"], id="note_text")

    def draw_reading(self, strings, width):
        self.add(description=strings["edit_note"], action=lambda: self.go("editor"))
        for line in self.text.split("\n"):
            self.add(re.sub(r"^# |\*\*", "", line))

    def draw_question(self, strings, width):
        def answer(keep):
            self.text = self.text if keep or "always saves" in self.broken else self.before
            self.keep()
            self.show_list()
        self.add(strings["save_question"])
        self.add(strings["save"], action=lambda: answer(True))
        self.add(strings["do_not_save"], action=lambda: answer(False))


def split_commands(line):
    """At semicolons outside of quotes."""
    return re.findall(r"(?:[^;']|'[^']*')+", line)


__all__ = ["APP", "RESOURCES", "Failure", "FakePhone", "Strings"]
