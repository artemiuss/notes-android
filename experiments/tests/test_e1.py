"""E1 must say "yes" only when drive.file really gives access to everything."""
import time
import unittest

from support import SCOPE_FILE, SCOPE_FULL, DriveTest

ENOUGH = "drive.file is enough"


class Verdict(DriveTest):
    def verdict(self):
        self.script("e1.py", "run", expect=0)
        result = self.result("e1")
        self.assertTrue(result["complete"])
        self.assert_outside_unchanged()
        return result["verdict"]

    def test_everything_visible(self):
        self.assertEqual(self.verdict(), {"existing files": True, "added later": True, "changes": True, ENOUGH: True})
        self.assertEqual({fid for profile, _, fid in self.fake.changes if profile == "e2"}, set())

    def test_only_files_from_the_time_of_selection(self):
        self.fake.access = "existing"
        self.assertEqual(self.verdict(),
                         {"existing files": True, "added later": False, "changes": False, ENOUGH: False})

    def test_nothing_visible(self):
        self.fake.access = "none"
        self.assertEqual(self.verdict(),
                         {"existing files": False, "added later": False, "changes": False, ENOUGH: False})

    def test_files_can_be_read_but_not_changed(self):
        self.fake.access = "readonly"
        self.assertEqual(self.verdict(),
                         {"existing files": True, "added later": True, "changes": False, ENOUGH: False})

    def test_accepted_change_without_effect_is_not_a_yes(self):
        self.fake.ignored = {"trashed"}
        self.assertIs(self.verdict()["changes"], False)

    def test_temporary_error_is_neither_yes_nor_no(self):
        self.fake.fault = lambda profile, method, path, query: (
            (503, "backendError") if profile == "e1" and method == "PATCH" and "/upload/" in path else None)
        verdict = self.verdict()
        self.assertEqual((verdict["changes"], verdict[ENOUGH]), ("inconclusive", "inconclusive"))

    def test_disabled_api_is_not_a_no(self):
        self.fake.fault = lambda profile, *_: (403, "accessNotConfigured") if profile == "e1" else None
        self.assertEqual(set(self.verdict().values()), {"inconclusive"})

    def test_file_that_kept_its_id_was_not_added_later(self):
        self.fake.keep_id_on_recreate = True
        verdict = self.verdict()
        self.assertEqual((verdict["added later"], verdict[ENOUGH]), ("inconclusive", "inconclusive"))


class RefusesToStart(DriveTest):
    def assert_refused(self, message):
        before = self.outside_state(), sorted(p.name for p in self.local.rglob("*"))
        output = self.script("e1.py", "run", expect=1)
        self.assertIn(message, output)
        result = self.result("e1")
        self.assertNotIn("verdict", result)
        self.assertFalse(result["complete"])
        self.assertIn(message, result["stopped"])
        self.assertEqual(self.fake.changes, [])
        self.assertEqual(before, (self.outside_state(), sorted(p.name for p in self.local.rglob("*"))))

    def test_missing_web_file(self):
        del self.fake.files[self.web_id]
        self.assert_refused("Files missing from folder e1: web-1.md")

    def test_wrong_folder_selected(self):
        self.sign_in("e1", SCOPE_FILE, [self.fake.folders["e2"]])
        self.assert_refused("not exactly the folder")

    def test_more_than_the_folder_selected(self):
        self.sign_in("e1", SCOPE_FILE, [self.fake.folders["e1"], self.web_id])
        self.assert_refused("not exactly the folder")

    def test_file_selected_directly_in_an_earlier_login(self):
        self.sign_in("e1", SCOPE_FILE, [self.fake.folders["e1"]], picked_before=[self.web_id])
        self.assert_refused("selected directly in an earlier login")

    def test_extra_scope(self):
        self.sign_in("e1", f"{SCOPE_FILE} {SCOPE_FULL}", [self.fake.folders["e1"]])
        self.assert_refused("extra scopes")

    def test_same_project_as_e2(self):
        self.write_client("e1", "222-ccc")
        self.assert_refused("same Google Cloud project")

    def test_reference_profile_without_full_access(self):
        self.sign_in("e2", SCOPE_FILE)
        self.assert_refused("no full access")

    def test_leftovers_of_an_earlier_run(self):
        self.fake.add("pc-late.md", self.fake.folders["e1"], b"old\n")
        self.assert_refused("not clean, extra files: pc-late.md")

    def test_equal_names(self):
        self.fake.add("pc-1.md", self.fake.folders["e1"], b"twin\n")
        self.assert_refused("several files with the same name")

    def test_computer_and_drive_differ(self):
        (self.local / "notes-sync-test/e1/pc-1.md").unlink()
        self.fake.sync_deletions = False
        self.assert_refused("pc-1.md on the computer and in Drive differ")


class Interrupted(DriveTest):
    def test_deletion_that_never_arrives(self):
        self.fake.sync_deletions = False
        self.env["NOTES_WAIT"] = "0.3"
        self.assertIn("did not delete pc-replace.md", self.script("e1.py", "run", expect=1))
        result = self.result("e1")
        self.assertIn("existing", result)
        self.assertNotIn("verdict", result)
        self.assertIn("did not delete", result["stopped"])

    def test_second_run_does_not_replace_the_first_result(self):
        self.script("e1.py", "run", expect=0)
        first, = self.results.iterdir()
        saved = first.read_text()
        time.sleep(1)   # the file name contains the time in seconds
        self.script("e1.py", "run", expect=1)
        self.assertEqual(first.read_text(), saved)


if __name__ == "__main__":
    unittest.main()
