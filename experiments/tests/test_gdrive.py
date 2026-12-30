"""The parts of gdrive.py on which the safety of the experiments depends."""
import json
import os
import socket
import stat
import subprocess
import sys
import unittest
import urllib.error
import urllib.parse
import urllib.request
from unittest import mock

from support import SCOPE_FILE, SCOPE_FULL, SCRIPTS, DriveTest, gdrive


class Guard(DriveTest):
    def setUp(self):
        super().setUp()
        self.drive = gdrive.Drive("e2")
        self.folder = self.drive.find_test_folder("e2")
        self.drive.allow(self.folder)
        self.inside = self.fake.find("e2", "pc-lf.md")[0].id

    def assert_refused(self, fn, *args, **kwargs):
        with self.assertRaises(RuntimeError):
            fn(*args, **kwargs)
        self.assertEqual(self.fake.changes, [])
        self.assert_outside_unchanged()

    def test_file_outside_cannot_be_changed(self):
        private, d = self.fake.private, self.drive
        self.assert_refused(d.upload, private, b"x")
        self.assert_refused(d.patch, private, {"name": "x"})
        self.assert_refused(d.patch, private, {"trashed": True})
        self.assert_refused(d.keep_revision, private, self.fake.files[private].revisions[0].id, True)
        self.assert_refused(d.move, private, self.fake.notes, self.folder)
        self.assert_refused(d.delete_own, private)

    def test_other_test_folder_and_the_folders_themselves_cannot_be_changed(self):
        self.assert_refused(self.drive.upload, self.fake.find("e1", "pc-1.md")[0].id, b"x")
        for folder in (self.folder, self.fake.root, self.fake.notes):
            self.assert_refused(self.drive.patch, folder, {"trashed": True})

    def test_nothing_is_created_or_moved_outside(self):
        self.assert_refused(self.drive.create, self.fake.notes, "x.md", b"x")
        self.assert_refused(self.drive.move, self.inside, self.folder, self.fake.notes)
        with self.assertRaises(TypeError):   # the way around the check in move()
            self.drive.patch(self.inside, {}, {"addParents": self.fake.notes})
        self.assertEqual(self.fake.changes, [])

    def test_file_that_is_also_in_another_folder_cannot_be_changed(self):
        self.fake.files[self.inside].parents.append(self.fake.notes)
        self.assert_refused(self.drive.patch, self.inside, {"trashed": True})

    def test_permanent_deletion_only_of_files_created_by_the_run(self):
        self.assert_refused(self.drive.delete_own, self.inside)
        own = self.drive.create(self.folder, "own.md", b"x")["id"]
        gdrive_again = gdrive.Drive("e2")
        gdrive_again.allow(self.folder)
        with self.assertRaises(RuntimeError):   # another run
            gdrive_again.delete_own(own)
        self.assertIn(own, self.fake.files)
        self.drive.delete_own(own)
        self.assertNotIn(own, self.fake.files)

    def test_folder_is_never_deleted_with_its_contents(self):
        sub = self.drive.create(self.folder, "sub", mime=gdrive.FOLDER)["id"]
        with self.assertRaises(RuntimeError):
            self.drive.delete_own(sub)
        self.assertIn(sub, self.fake.files)

    def test_ambiguous_test_folder(self):
        self.fake.add("notes-sync-test", "elsewhere", mime=gdrive.FOLDER)
        with self.assertRaisesRegex(SystemExit, "folders in Drive: 2"):
            self.drive.find_test_folder("e2")


class Reading(DriveTest):
    def setUp(self):
        super().setUp()
        self.drive = gdrive.Drive("e2")
        self.folder = self.fake.folders["e2"]

    def test_all_pages_are_read(self):
        for self.fake.page_size in (1, 3, 7, 100):
            self.assertEqual(len(self.drive.children(self.folder)), 9)
        self.fake.page_size = 1
        self.drive.allow(self.folder)
        fid = self.drive.create(self.folder, "x.md", b"1")["id"]
        self.drive.upload(fid, b"2")
        self.assertEqual(len(self.drive.revisions(fid)), 2)

    def test_error_on_a_later_page_is_not_a_shorter_list(self):
        self.fake.fault = lambda profile, method, path, query: (403, "forbidden") if "pageToken" in query else None
        with self.assertRaises(gdrive.ApiError):
            self.drive.children(self.folder)

    def test_incomplete_listing_is_refused(self):
        with mock.patch.object(self.drive, "call", return_value={"files": [], "incompleteSearch": True}):
            with self.assertRaises(RuntimeError):
                self.drive.children(self.folder)

    def test_reads_are_retried_after_temporary_errors_and_writes_are_not(self):
        faults = [(503, "backendError"), (429, "rateLimitExceeded"), (403, "userRateLimitExceeded")]
        self.fake.fault = lambda *_: faults.pop() if faults else None
        self.drive.allow(self.folder)
        with mock.patch.object(gdrive.time, "sleep") as sleep:
            self.assertEqual(len(self.drive.children(self.folder)), 9)
            self.assertEqual(sleep.call_count, 3)
            faults.append((503, "backendError"))
            self.assertEqual(gdrive.attempt(lambda: self.drive.create(self.folder, "x.md")), "503 backendError")
        self.assertEqual(self.fake.changes, [])

    def test_no_connection_is_an_outcome_and_not_a_crash(self):
        with mock.patch.object(gdrive, "API", "http://127.0.0.1:9"), mock.patch.object(gdrive.time, "sleep"):
            self.assertEqual(gdrive.attempt(lambda: self.drive.get("x")), "0 networkError")


class Login(DriveTest):
    """Signs in through a simulated browser. The scripts only print the address of the real Google page."""

    def start(self, script):
        process = subprocess.Popen([sys.executable, str(SCRIPTS / script), "login"], env=self.env, cwd=self.temp,
                                   text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        self.addCleanup(process.stdout.close)
        self.addCleanup(process.wait)
        self.addCleanup(process.kill)
        self.assertIn("Open this in a browser", process.stdout.readline())
        return process, process.stdout.readline().strip()

    def open(self, url):
        try:
            with urllib.request.urlopen(url, timeout=20) as response:
                return response.status
        except urllib.error.HTTPError as e:
            with e:
                return e.code

    def token(self, profile):
        return json.loads((self.config / f"{profile}-token.json").read_text())

    def test_login_with_state_and_pkce(self):
        client, token = self.config / "e1-client.json", self.config / "e1-token.json"
        for path in (client, token):
            path.chmod(0o644)
        self.sign_in("e1", SCOPE_FILE, [self.web_id])
        process, url = self.start("e1.py")
        asked = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(url).query))
        self.assertTrue(url.startswith("https://accounts.google.com/"))
        self.assertEqual((asked["scope"], asked["trigger_onepick"], asked["allow_folder_selection"]),
                         (SCOPE_FILE, "true", "true"))

        redirect = self.fake.consent(url, [self.fake.folders["e1"]])
        port = urllib.parse.urlsplit(redirect).port
        with socket.create_connection(("127.0.0.1", port)):   # a spare connection of the browser, opened first
            self.assertEqual(self.open(redirect.replace("state=", "state=wrong")), 404)
            self.assertEqual(self.open(f"http://127.0.0.1:{port}/favicon.ico"), 404)
            self.assertEqual(self.open(redirect), 200)
        output, _ = process.communicate(timeout=20)
        self.assertEqual(process.returncode, 0, output)

        saved = self.token("e1")
        self.assertIn(saved["access_token"], self.fake.tokens)
        self.assertEqual(saved["picked_file_ids"], [self.fake.folders["e1"]])
        self.assertEqual(saved["picked_before"], [self.web_id])
        self.assertNotIn("secret-", url + output)
        for path in (client, token):
            self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o600, path.name)

    def test_code_is_useless_without_the_verifier(self):
        process, url = self.start("e2.py")
        redirect = self.fake.consent(url)
        for request in self.fake.codes.values():
            request["code_challenge"] = "of-another-login"
        self.open(redirect)
        output, _ = process.communicate(timeout=20)
        self.assertNotEqual(process.returncode, 0)
        self.assertIn("invalid_grant", output)
        self.assertNotIn("secret-", output)

    def test_refused_consent_and_missing_scope(self):
        before = self.token("e2")
        for answer in ({"error": "access_denied"}, None):
            process, url = self.start("e2.py")
            asked = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(url).query))
            if answer:
                self.open(asked["redirect_uri"] + "/?" + urllib.parse.urlencode({"state": asked["state"], **answer}))
            else:
                self.open(self.fake.consent(url.replace(urllib.parse.quote_plus(SCOPE_FULL),
                                                        urllib.parse.quote_plus(SCOPE_FILE))))
            output, _ = process.communicate(timeout=20)
            self.assertEqual(process.returncode, 1, output)
            self.assertIn("Sign-in failed", output)
        self.assertEqual(self.token("e2"), before)

    def test_refresh_keeps_what_google_does_not_repeat(self):
        drive = gdrive.Drive("e1")
        before = self.token("e1")
        drive.refresh()
        after = self.token("e1")
        self.assertNotEqual(after["access_token"], before["access_token"])
        for key in ("refresh_token", "picked_file_ids", "scope"):
            self.assertEqual(after[key], before[key])


class Isolation(unittest.TestCase):
    def test_nothing_real_is_reachable(self):
        for value in (gdrive.API, gdrive.TOKEN_URL):
            self.assertEqual(urllib.parse.urlsplit(value).hostname, "127.0.0.1")
        self.assertFalse(gdrive.CONFIG.exists() or gdrive.LOCAL_ROOT.exists() or gdrive.RESULTS.exists())
        self.assertIsNone(gdrive.shutil.which("powershell.exe"))
        self.assertEqual(os.environ["PATH"], "/nonexistent")


if __name__ == "__main__":
    unittest.main()
