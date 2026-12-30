"""Drives a phone or an emulator over adb, as a user would: it looks at what is on the screen, taps and types.

The screen comes from `uiautomator dump`, which every Android has. Nothing is added to the app under test, so it can be the
release build exactly as users get it.
"""

import re
import subprocess
import time
import xml.etree.ElementTree as ElementTree
from pathlib import Path

LAUNCHER = "io.github.artemiuss.notes.launcher"
CODE = "io.github.artemiuss.notes"


class Failure(Exception):
    """The app did not do what it should."""


class Adb:
    """Runs adb. The tests of these scripts put a pretended phone in its place."""

    def __init__(self, serial=None):
        self.start = ["adb", *(["-s", serial] if serial else [])]

    def __call__(self, *arguments, check=True, timeout=120, binary=False):
        try:
            done = subprocess.run([*self.start, *arguments], capture_output=True, timeout=timeout)
        except subprocess.TimeoutExpired:
            raise Failure(f"adb {' '.join(arguments)} did not end") from None
        output = done.stdout if binary else done.stdout.decode(errors="replace")
        if check and done.returncode:
            raise Failure(f"adb {' '.join(arguments)}: {output!r} {done.stderr.decode(errors='replace')}")
        return output

    now = staticmethod(time.monotonic)
    sleep = staticmethod(time.sleep)


class Node:
    """One element of the screen."""

    def __init__(self, xml):
        self.text = xml.get("text", "")
        self.description = xml.get("content-desc", "")
        self.id = xml.get("resource-id", "").rpartition("/")[2]
        self.kind = xml.get("class", "").rpartition(".")[2]
        self.app = xml.get("package", "")
        self.checkable = xml.get("checkable") == "true"
        self.checked = xml.get("checked") == "true"
        self.focused = xml.get("focused") == "true"
        self.left, self.top, self.right, self.bottom = map(int, re.findall(r"-?\d+", xml.get("bounds", "[0,0][0,0]")))

    @property
    def center(self):
        return (self.left + self.right) // 2, (self.top + self.bottom) // 2

    @property
    def area(self):
        return (self.right - self.left) * (self.bottom - self.top)

    def contains(self, point):
        return self.left <= point[0] < self.right and self.top <= point[1] < self.bottom

    def __str__(self):
        words = [self.kind, *(repr(text) for text in (self.text, self.description) if text), self.id and f"#{self.id}"]
        return " ".join(word for word in words if word)


def parse_screen(xml):
    return [Node(element) for element in ElementTree.fromstring(xml).iter("node")]


def quote(text):
    """For the shell of the phone."""
    return "'" + text.replace("'", "'\\''") + "'"


class Phone:
    # How long something on the screen may take. An emulator on a busy computer has slow moments.
    PATIENCE = 30

    def __init__(self, adb, app, folder, strings):
        self.adb = adb
        self.app = app
        self.strings = strings   # of the language that the app has at the moment
        self.seen = None   # what is on the screen, until the next command
        self.folder = Path(folder)
        self.folder.mkdir(parents=True, exist_ok=True)
        self.api = int(self.shell("getprop ro.build.version.sdk"))

    def shell(self, command, **options):
        self.seen = None
        return self.adb("shell", command, **options).strip()

    # --- the screen ---

    def screen(self):
        """Everything on the screen. A dump fails while the screen is changing, so it is repeated."""
        for _ in range(10):
            self.shell("rm -f /sdcard/screen.xml; uiautomator dump /sdcard/screen.xml", check=False)
            xml = self.adb("exec-out", "cat /sdcard/screen.xml 2>/dev/null", check=False)
            if xml.startswith("<?xml"):
                try:
                    self.seen = parse_screen(xml)
                    return self.seen
                except ElementTree.ParseError:
                    pass   # not completely written
            self.adb.sleep(1)
        raise Failure("The screen could not be read")

    def wait(self, what, condition, patience=None):
        """Returns what [condition] makes of the screen, as soon as that is not empty."""
        end = self.adb.now() + (patience or self.PATIENCE)
        nodes = self.seen or self.screen()   # reading the screen takes about two seconds
        while True:
            if result := condition(nodes):
                return result
            if self.adb.now() > end:
                raise Failure(f"Waited in vain for {what}. On the screen: {'; '.join(map(str, filter(is_telling, nodes)))}")
            self.adb.sleep(0.5)
            nodes = self.screen()

    def find(self, text, patience=None):
        """The element with exactly this text or description."""
        return self.wait(repr(text), lambda nodes: first_of(nodes, text), patience)

    def find_part(self, text):
        return self.wait(f"something with {text!r}", lambda nodes: first(node for node in nodes if text in node.text))

    def field(self, text=None):
        """The text field of the editor, once it has that text."""
        return self.wait(
            "the text field" if text is None else f"the text field with {text!r}",
            lambda nodes: first(node for node in nodes if node.id == "note_text" and (text is None or self.typed(node) == text)),
        )

    def typed(self, field):
        """Android reports the hint as the text of an empty field."""
        return "" if field.text == self.strings["note_text"] else field.text

    # --- what a user does ---

    def tap(self, target):
        """[target] is a text, a description or an element."""
        node = self.find(target) if isinstance(target, str) else target
        self.shell("input tap {} {}".format(*node.center))

    def type(self, text):
        """Only ASCII: that is all `input` can do. "%s" is its way to write a space."""
        for number, line in enumerate(text.split("\n")):
            if number:
                self.shell("input keyevent KEYCODE_ENTER")
            if line:
                self.shell(f"input text {quote(line.replace(' ', '%s'))}")

    def key(self, name):
        self.shell(f"input keyevent KEYCODE_{name}")

    def start_app(self):
        """As the launcher starts it."""
        self.start(f"-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {self.app}/{CODE}.MainActivity")

    def start(self, arguments):
        """Tries again for a while: right after Android has started, it does not find the activities of an app yet."""
        end = self.adb.now() + self.PATIENCE
        while True:
            # `am` writes its errors to stderr.
            output = self.shell(f"am start {arguments} 2>&1", check=False)
            if "Error" not in output and "Exception" not in output:
                return
            if self.adb.now() > end:
                raise Failure(f"am start {arguments}: {output}")
            self.adb.sleep(2)

    def share(self, text):
        """As the share sheet of another app does it."""
        self.start(f"-a android.intent.action.SEND -t text/plain -n {self.app}/{CODE}.ShareActivity --es android.intent.extra.TEXT {quote(text)}")

    def stop_app(self):
        """Ends the process at once, without a warning to the app."""
        old = set(self.shell(f"pidof {self.app}", check=False).split())
        self.shell(f"am force-stop {self.app}")
        end = self.adb.now() + 10
        # Android may start a new process at once, to fill a widget on the home screen.
        while old & set(self.shell(f"pidof {self.app}", check=False).split()):
            if self.adb.now() > end:
                raise Failure("The process still runs")
            self.adb.sleep(0.5)

    # --- the phone itself ---

    def prepare(self):
        """Refuses to work on a real phone, because the tests remove the app with all its notes. Then it makes the screens of
        the emulator the same everywhere."""
        # The names differ between the versions of Android.
        if self.shell("getprop ro.hardware") not in ("ranchu", "goldfish") and "1" not in (
                self.shell("getprop ro.boot.qemu"), self.shell("getprop ro.kernel.qemu")):
            raise SystemExit("This is not an emulator. The test would delete the notes on this phone.")
        # Messages like "System UI isn't responding" would cover the app. Crashes are found in the log.
        self.shell("settings put global hide_error_dialogs 1")
        # Google Play Protect would look at each installed file and may ask about it.
        self.shell("settings put global verifier_verify_adb_installs 0")
        self.shell("settings put system accelerometer_rotation 0")
        self.shell("settings put system user_rotation 0")
        self.shell("svc power stayon true")
        self.wake()
        self.shell("logcat -G 8M", check=False)
        self.adb("logcat", "-b", "all", "-c", check=False)

    def wake(self):
        self.shell("input keyevent KEYCODE_WAKEUP")
        self.shell("wm dismiss-keyguard")

    def install(self, apk):
        """Over an installed version, if there is one."""
        output = self.adb("install", "-r", str(apk), timeout=300)
        if "Success" not in output:
            raise Failure(f"adb install {apk}: {output}")

    def install_launcher(self, apk):
        self.install(apk)
        output = self.shell(f"cmd package set-home-activity --user 0 {LAUNCHER}/.HomeActivity")
        if "Success" not in output:
            raise Failure(f"The test launcher did not become the home app: {output}")
        self.shell(f"appwidget grantbind --package {LAUNCHER} --user 0")

    def ask_launcher(self, extra):
        self.start(f"-n {LAUNCHER}/.HomeActivity --es app {self.app} {extra}")

    def back_to_launcher(self):
        """To the widget. The home button would open a second launcher without it."""
        self.start(f"-n {LAUNCHER}/.HomeActivity")

    def rotate(self, landscape):
        """On GitHub, Android sometimes takes the setting and does not turn the screen, so there is a second way."""
        def is_turned(nodes):
            return nodes and (nodes[0].right > nodes[0].bottom) == landscape

        def by_setting(turned):
            self.shell("settings put system accelerometer_rotation 0")
            self.shell(f"settings put system user_rotation {int(turned)}")

        by_setting(landscape)
        try:
            return self.wait("the other orientation", is_turned, patience=10)
        except Failure:
            print("       Android did not turn the screen:", self.shell("dumpsys window displays | grep -i rotation", check=False))
        by_setting(not landscape)
        self.adb.sleep(3)   # otherwise Android sees no change
        by_setting(landscape)
        self.shell(f"wm {'user-rotation' if self.api >= 30 else 'set-user-rotation'} lock {int(landscape)}", check=False)
        self.wait("the other orientation", is_turned)

    def set_language(self, tag):
        """`ru-RU`. The app is stopped and has to be started again."""
        self.stop_app()
        if self.api >= 33:
            self.shell(f"cmd locale set-app-locales {self.app} --user 0 --locales {tag}")
            if f"[{tag}]" not in self.shell(f"cmd locale get-app-locales {self.app} --user 0"):
                raise Failure(f"The language did not become {tag}")
            return
        # Before Android 13, an app has the language of the phone. Android reads this property when it starts, and only
        # root may write it, which the emulator images without Google Play allow.
        self.become_root()
        self.shell(f"setprop persist.sys.locale {tag}")
        self.shell("setprop sys.boot_completed 0")
        self.shell("stop")
        self.shell("start")
        self.wait_for_android()
        if self.shell("getprop persist.sys.locale") != tag:
            raise Failure(f"The language did not become {tag}")

    def become_root(self):
        """The connection ends while adb starts again on the phone, and a command at that moment fails."""
        for _ in range(10):
            self.adb("root", check=False)
            self.adb("wait-for-device")
            if self.shell("id -u", check=False) == "0":
                return
            self.adb.sleep(1)
        raise Failure("adb did not become root")

    def wait_for_android(self):
        end = self.adb.now() + 180
        while self.shell("getprop sys.boot_completed", check=False) != "1" or \
                "package:" not in self.shell(f"pm path {self.app}", check=False):
            if self.adb.now() > end:
                raise Failure("Android did not start again")
            self.adb.sleep(2)
        self.wake()

    # --- what is left for the one who reads the log ---

    def crashes(self):
        """What Android recorded about crashes and hangs of the app since [prepare]."""
        found = []
        for line in self.adb("logcat", "-b", "events", "-d", "-v", "brief", check=False).splitlines():
            if re.search(r"\bam_(crash|anr)\b", line) and self.app in line:
                found.append(line)
        # The whole block of a crash: each of its lines has the tag AndroidRuntime.
        crash = self.adb("logcat", "-b", "crash", "-d", "-v", "raw", check=False)
        found += [block for block in crash.split("FATAL EXCEPTION") if f"Process: {self.app}," in block]
        return found

    def record(self, name):
        """A screenshot, the elements on the screen and the log."""
        def save(file, *command):
            try:
                (self.folder / f"{name}.{file}").write_bytes(self.adb(*command, check=False, binary=True))
            except (OSError, Failure) as problem:
                print(f"No {file}: {problem}")
        save("png", "exec-out", "screencap -p")
        save("xml", "exec-out", "cat /sdcard/screen.xml")
        save("log", "logcat", "-b", "all", "-d", "-v", "threadtime")


def first(nodes):
    return next(iter(nodes), None)


def first_of(nodes, *texts):
    """The element with exactly one of these texts or descriptions."""
    return first(node for node in nodes if node.text in texts or node.description in texts)


def first_of_id(nodes, name):
    return first(node for node in nodes if node.id == name)


def is_checked(nodes, text):
    """Of an option or a switch. The words are often only a part of the element that has the state."""
    label = first_of(nodes, text)
    around = [node for node in nodes if label and node.checkable and node.contains(label.center)]
    return bool(around) and min(around, key=lambda node: node.area).checked


def is_telling(node):
    return node.text or node.description or node.id == "note_text"


class Strings:
    """The texts of the app in one language, by their names in the resources. As in Android, a text without a translation is
    the English one."""

    def __init__(self, resources, language="en"):
        self.texts = {}
        for folder in ("values", f"values-{language}"):
            file = Path(resources, folder, "strings.xml")
            if folder == "values" or file.exists():
                for element in ElementTree.parse(file).iter("string"):
                    self.texts[element.get("name")] = plain("".join(element.itertext()))

    def __getitem__(self, name):
        if name not in self.texts:
            raise Failure(f"The app has no text {name!r} any more. Adapt the test to the new screen.")
        return self.texts[name]


def plain(text):
    """What Android makes of a text in strings.xml."""
    text = re.sub(r"\s+", " ", text.strip())
    return re.sub(r"\\(.)", lambda match: {"n": "\n", "t": "\t"}.get(match[1], match[1]), text)
