"""Runs the tests for an emulator on a pretended phone: they must pass there, and they must notice defects."""

import contextlib
import io
import tempfile
import unittest

from fake_phone import APP, RESOURCES, Failure, FakePhone, Strings

import smoke_test
import update_test
from phone import Node, Phone, parse_screen, plain, quote
from steps import Notes


class PhoneTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = folder.name

    def run_quietly(self, test, *arguments):
        """Returns the output and whether everything was all right."""
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            try:
                test(*arguments)
                passed = True
            except SystemExit:
                passed = False
        return output.getvalue(), passed


class SmokeTest(PhoneTest):
    def smoke(self, **options):
        fake = FakePhone(**options)
        fake.versions = {"new.apk": "0.4.0"}
        phone = Notes(fake, APP, self.folder, Strings(RESOURCES))
        return self.run_quietly(smoke_test.run, phone, "new.apk", "0.4.0", "launcher.apk")

    def failed(self, output):
        return [line.split("(")[0].removeprefix("FAILED").strip() for line in output.splitlines() if line.startswith("FAILED")]

    def test_a_good_app_passes_on_every_android(self):
        for api in (26, 30, 36):
            with self.subTest(api=api):
                output, passed = self.smoke(api=api)
                self.assertTrue(passed, output)
                self.assertEqual(13, output.count("ok "), output)

    def test_the_shortcut_of_0_3_2_is_found(self):
        output, passed = self.smoke(broken={"shortcut"})
        self.assertFalse(passed)
        self.assertEqual(["shortcut"], self.failed(output))
        self.assertIn("Shortcut could not be started", output)

    def test_a_lost_text_is_found(self):
        output, passed = self.smoke(broken={"not saved"})
        self.assertFalse(passed)
        self.assertIn("process killed", self.failed(output))

    def test_an_answer_that_is_ignored_is_found(self):
        output, _ = self.smoke(broken={"always saves"})
        self.assertEqual(["do not save"], self.failed(output))

    def test_a_process_that_does_not_end_is_found(self):
        output, passed = self.smoke(broken={"still runs"})
        self.assertFalse(passed)
        self.assertIn("The process still runs", output)

    def test_a_box_of_the_widget_that_does_nothing_is_found(self):
        output, _ = self.smoke(broken={"ticks are lost"})
        self.assertEqual(["widget with a note"], self.failed(output))

    def test_a_layout_that_is_not_mirrored_is_found(self):
        output, _ = self.smoke(broken={"not mirrored"})
        self.assertEqual(["Arabic"], self.failed(output))

    def test_a_crash_is_reported_with_its_stack(self):
        output, passed = self.smoke(broken={"crash"})
        self.assertFalse(passed)
        self.assertIn("java.lang.IllegalStateException: Oops", output)


class RealPhoneTest(PhoneTest):
    def test_nothing_is_removed_from_a_real_phone(self):
        for test, files in ((smoke_test.run, ("new.apk", "0.4.0", "launcher.apk")), (update_test.run, (("old.apk", "0.3.2"), None, ("new.apk", "0.4.0"), None))):
            fake = FakePhone(broken={"real phone"})
            fake.installed[APP], fake.notes = "0.3.3", ["Milk"]
            with self.assertRaisesRegex(SystemExit, "not an emulator"):
                test(Notes(fake, APP, self.folder, Strings(RESOURCES)), *files)
            self.assertEqual(({APP: "0.3.3"}, ["Milk"]), (fake.installed, fake.notes))


class UpdateTest(PhoneTest):
    def update(self, **options):
        fake = FakePhone(**options)
        fake.versions = {"old.apk": "0.3.2", "new.apk": "0.4.0"}
        strings = Strings(RESOURCES)
        phone = Notes(fake, APP, self.folder, None)
        return self.run_quietly(update_test.run, phone, ("old.apk", "0.3.2"), strings, ("new.apk", "0.4.0"), strings)

    def test_notes_and_settings_stay(self):
        output, passed = self.update()
        self.assertTrue(passed, output)

    def test_lost_notes_are_found(self):
        output, passed = self.update(broken={"loses notes"})
        self.assertFalse(passed)
        self.assertIn("Waited in vain for something with 'Written before the update'", output)


class PartsTest(PhoneTest):
    def test_the_screen(self):
        nodes = parse_screen(
            '<hierarchy><node class="android.widget.EditText" resource-id="a.b:id/note_text" text="Milk&#10;Bread" '
            'bounds="[0,-5][1080,99]" /></hierarchy>'
        )
        self.assertEqual(["Milk\nBread"], [node.text for node in nodes])
        self.assertEqual(("EditText", "note_text", -5), (nodes[0].kind, nodes[0].id, nodes[0].top))
        self.assertIsInstance(nodes[0], Node)

    def test_texts_are_read_as_android_reads_them(self):
        self.assertEqual("Don't\ngo", plain("\n   Don\\'t\\ngo "))
        self.assertNotEqual(Strings(RESOURCES)["notes"], Strings(RESOURCES, "ru")["notes"])
        with self.assertRaisesRegex(Failure, "no text 'gone' any more"):
            Strings(RESOURCES)["gone"]

    def test_quotes_for_the_shell_of_the_phone(self):
        self.assertEqual("'a'\\''b $c'", quote("a'b $c"))

    def test_a_failure_says_what_is_on_the_screen(self):
        fake = FakePhone()
        phone = Phone(fake, APP, self.folder, Strings(RESOURCES))
        with self.assertRaisesRegex(Failure, "Waited in vain for 'Settings'. On the screen: TextView 'Test launcher'"):
            phone.find("Settings")


if __name__ == "__main__":
    unittest.main()
