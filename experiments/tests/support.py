"""Shared test setup. Nothing here can reach Google, a browser or the real Drive folder."""
import copy
import json
import os
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

SCRIPTS = Path(__file__).resolve().parents[1]
NOWHERE = "http://127.0.0.1:9"

# gdrive reads its settings on import, so they must be safe before that.
os.environ |= {"NOTES_API": NOWHERE, "NOTES_TOKEN_URL": NOWHERE, "NOTES_LOCAL": "/nonexistent",
               "NOTES_CONFIG": "/nonexistent", "NOTES_RESULTS": "/nonexistent", "NOTES_POLL": "0.02",
               "PATH": "/nonexistent", "no_proxy": "*"}
sys.path[:0] = [str(SCRIPTS), str(Path(__file__).parent)]

import gdrive  # noqa: E402
from fake_drive import SCOPE_FILE, SCOPE_FULL, FakeDrive  # noqa: E402


class DriveTest(unittest.TestCase):
    """A fake Drive with the test files already synced and both profiles signed in."""

    web_file = True

    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="notes-experiments-")
        self.addCleanup(temp.cleanup)
        self.temp = Path(temp.name)
        self.local, self.config, self.results = (self.temp / n for n in ("drive", "config", "results"))
        for path in (self.local, self.config, self.temp / "bin"):
            path.mkdir()
        self.fake = FakeDrive(self.local)
        self.fake.start()
        self.addCleanup(self.fake.stop)
        self.env = {"HOME": str(self.temp), "PATH": str(self.temp / "bin"), "no_proxy": "*",
                    "PYTHONDONTWRITEBYTECODE": "1", "PYTHONUTF8": "1", "NOTES_API": self.fake.url,
                    "NOTES_TOKEN_URL": self.fake.url + "/token", "NOTES_LOCAL": str(self.local),
                    "NOTES_CONFIG": str(self.config), "NOTES_RESULTS": str(self.results), "NOTES_WAIT": "5",
                    "NOTES_POLL": "0.02", "NOTES_SETTLE": "0.2", "NOTES_VISIBLE_EXISTING": "0.3", "NOTES_VISIBLE_LATER": "0.3"}
        patch = mock.patch.multiple(gdrive, API=self.fake.url, TOKEN_URL=self.fake.url + "/token",
                                    CONFIG=self.config, RESULTS=self.results)
        patch.start()
        self.addCleanup(patch.stop)

        for profile, client in (("e1", "111-aaa"), ("e2", "222-bbb")):
            self.write_client(profile, client)
        self.script("prepare.py", expect=0)
        self.fake.sync()
        self.fake.sync()   # the first pass only looks, in case a file is still being written
        if self.web_file:
            self.web_id = self.fake.add("web-1.md", self.fake.folders["e1"], b"# web-1\n")
        self.fake.select_folder()
        self.sign_in("e1", SCOPE_FILE, [self.fake.folders["e1"]])
        self.sign_in("e2", SCOPE_FULL)
        self.outside = self.outside_state()

    def write_client(self, profile, client):
        self.fake.clients[client] = profile, f"secret-client-{profile}"
        (self.config / f"{profile}-client.json").write_text(json.dumps(
            {"installed": {"client_id": client, "client_secret": f"secret-client-{profile}"}}))

    def sign_in(self, profile, scope, picked=(), **extra):
        token = {**self.fake.issue(profile, scope), "expires_at": time.time() + 3000,
                 "picked_file_ids": list(picked), **extra}
        (self.config / f"{profile}-token.json").write_text(json.dumps(token))

    def outside_state(self):
        """Everything that is not a file in one of the test folders."""
        inside = set(self.fake.folders.values())
        return copy.deepcopy({f.id: f for f in self.fake.files.values()
                              if f.creator == "user" and not inside & set(f.parents)})

    def assert_outside_unchanged(self):
        self.assertEqual(self.outside, self.outside_state())

    def script(self, name, *args, expect=None):
        """Runs a script the way the user does. Returns its output."""
        done = subprocess.run([sys.executable, str(SCRIPTS / name), *args], env=self.env, cwd=self.temp, text=True,
                              stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=40)
        if expect is not None:
            self.assertEqual(done.returncode, expect, done.stdout)
        self.assertNotIn("secret-", done.stdout)
        return done.stdout

    def result(self, name):
        """The only result file of an experiment."""
        path, = self.results.glob(f"{name}*.json")
        return json.loads(path.read_text())
