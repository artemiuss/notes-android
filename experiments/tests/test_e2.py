"""A full run of E2 and its behaviour when something goes wrong."""
import subprocess
import sys
import unittest

from support import SCRIPTS, DriveTest

GONE = {"trashed": True, "explicitlyTrashed": True, "parents": 1}
PRESENT = {"trashed": False, "explicitlyTrashed": False, "parents": 1}


class E2(DriveTest):
    def test_full_run(self):
        self.script("e2.py", "run", expect=0)
        result = self.result("e2")
        self.assertTrue(result["complete"])
        self.assertEqual(len(result["fields"]), 10)   # including web-1.md, read from folder e1
        self.assertIn("web-1.md", result["fields"])
        self.assertTrue(all(f["md5"] and f["headRevisionId"] for f in result["fields"].values()))
        self.assertTrue(result["bytes_unchanged_crlf"])
        self.assertEqual(result["pc_in_place"], {"same_id": True, "old_id_state": PRESENT})
        self.assertEqual(result["pc_rename_over"], {"same_id": True, "old_id_state": PRESENT})
        self.assertIn("same_id", result["pc_recreate"])   # either answer: depends on when the fake looked
        self.assertEqual(result["deleted_on_pc"], GONE)
        self.assertEqual(result["trashed_by_api"], GONE)
        self.assertFalse(result["trashed_is_listed"])
        self.assertEqual(result["moved"], {"parents_is_new_folder": True, "state": PRESENT})
        self.assertEqual(result["deleted_forever"], "404 notFound")
        self.assertEqual(result["parent_trashed"], {"file": {**GONE, "explicitlyTrashed": False}, "folder": GONE})
        self.assertEqual(result["revisions"], {"heads_differ": True, "listed_in_order": True, "have_md5": True})
        self.assertEqual(result["foreign_revision"], {"without_keep": "403 revisionNotDownloadable", "set_keep": "ok",
                                                      "text_recovered": True, "unset_keep": "ok"})
        self.assertEqual(result["same_id"], {"first": "ok", "second": "409 fileIdInUse", "files": 1,
                                             "text_is_first": True})
        self.assert_outside_unchanged()
        self.assertEqual({profile for profile, *_ in self.fake.changes}, {"e2"})

    def test_failed_check_does_not_stop_the_others(self):
        self.fake.fault = lambda profile, method, path, query: (
            (403, "forbidden") if path.endswith("/revisions") else None)
        self.assertIn("Checks that failed: revisions", self.script("e2.py", "run", expect=1))
        result = self.result("e2")
        self.assertFalse(result["complete"])
        self.assertIn("403 forbidden", result["failed_revisions"])
        self.assertEqual(result["same_id"]["first"], "ok")

    def test_deletion_that_never_arrives_is_not_reported_as_a_state(self):
        self.fake.sync_deletions = False
        self.env["NOTES_WAIT"] = "0.3"
        self.script("e2.py", "run", expect=0)
        self.assertEqual(self.result("e2")["deleted_on_pc"], "the deletion did not reach Drive")

    def test_file_not_synced_yet_is_skipped(self):
        path = self.local / "notes-sync-test/e2/pc-inplace.md"
        self.fake.download_lag = None
        self.fake.find("e2", path.name)[0].revisions[-1].data = b"older text\n"
        self.env["NOTES_WAIT"] = "0.3"
        self.script("e2.py", "run", expect=0)
        self.assertIn("differ, check skipped", self.result("e2")["pc_in_place"])

    def test_replaced_file_is_noticed_in_every_run(self):
        self.fake.replace_lag = 10
        replaced = {"same_id": False, "old_id_left_folder": True, "old_id_state": GONE}
        for _ in range(2):
            self.script("e2.py", "run", expect=0)
            path, = self.results.iterdir()
            self.assertEqual(self.result("e2")["pc_rename_over"], replaced)
            path.unlink()

    def stale(self, on_conflict):
        self.fake.on_conflict = on_conflict
        self.script("e2.py", "run", expect=0)
        self.assert_outside_unchanged()
        result = self.result("e2")
        seen, unseen = result["stale_after_download"], result["stale_before_download"]
        # The computer saw the first change, so saving over it is an ordinary edit whatever the policy is.
        self.assertEqual(seen["computer_had_before_saving"], "Drive text")
        self.assertEqual(seen["old_id_revisions"], ["old text", "Drive text", "computer text"])
        self.assertEqual(unseen["computer_had_before_saving"], "old text")
        for r in (seen, unseen):
            self.assertTrue(r["computer_text_reached_drive"] and r["settled"] and r["same_id"])
        for r in (seen, *([unseen] if on_conflict != "copy" else [])):
            self.assertEqual((r["head"], r["copies_in_drive"], r["copies_on_computer"]), (["computer text"], {}, {}))
        return unseen

    def test_stale_save_becomes_a_new_revision(self):
        self.assertTrue(self.stale("overwrite")["drive_text_in_revisions"])

    def test_stale_save_becomes_a_conflict_copy(self):
        unseen = self.stale("copy")
        self.assertEqual(unseen["head"], ["Drive text"])
        copy = {"pc-stale-unseen (1).md": "computer text"}
        self.assertEqual((unseen["copies_in_drive"], unseen["copies_on_computer"]), (copy, copy))
        self.assertTrue(unseen["drive_text_in_revisions"])

    def test_stale_save_loses_the_change_made_in_drive(self):
        unseen = self.stale("lose")
        self.assertFalse(unseen["drive_text_in_revisions"])
        self.assertEqual(unseen["old_id_revisions"], ["old text", "computer text"])

    def test_change_that_never_reaches_the_computer(self):
        self.fake.download_lag = None
        self.env["NOTES_WAIT"] = "0.5"
        self.script("e2.py", "run", expect=0)
        self.assertIn("did not reach the computer", self.result("e2")["stale_after_download"])
        self.assertEqual((self.local / "notes-sync-test/e2/pc-stale-seen.md").read_bytes(),
                         self.fake.find("e2", "pc-stale-seen.md")[0].revisions[0].data)

    def test_editor(self):
        self.fake.replace_lag = 10
        process = subprocess.Popen([sys.executable, str(SCRIPTS / "e2.py"), "editor"], env=self.env, cwd=self.temp,
                                   text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        self.addCleanup(process.stdout.close)
        self.addCleanup(process.wait)
        self.addCleanup(process.kill)
        self.assertIn("Edit and save", process.stdout.readline())
        (self.local / "notes-sync-test/e2/pc-editor.md").write_bytes(b"edited\n")
        output, _ = process.communicate(timeout=20)
        self.assertEqual(process.returncode, 0, output)
        self.assertFalse(self.result("e2-editor")["editor"]["same_id"])


if __name__ == "__main__":
    unittest.main()
