"""Minimal Drive API v3 client for experiments E1 and E2. Standard library only.

Safety: only files inside the allowed test folders (Drive.allow) can be changed.
"""
import base64
import hashlib
import http.client
import http.server
import json
import os
import secrets
import shutil
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

CONFIG = Path(os.environ.get("NOTES_CONFIG", Path.home() / ".config/notes-android"))
API = os.environ.get("NOTES_API", "https://www.googleapis.com")
AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
TOKEN_URL = os.environ.get("NOTES_TOKEN_URL", "https://oauth2.googleapis.com/token")

SCOPE_FULL = "https://www.googleapis.com/auth/drive"
SCOPE_FILE = "https://www.googleapis.com/auth/drive.file"

ROOT_NAME = "notes-sync-test"
LOCAL_ROOT = Path(os.environ.get("NOTES_LOCAL", "/mnt/d/Google Drive")) / ROOT_NAME
RESULTS = Path(os.environ.get("NOTES_RESULTS", Path(__file__).parent / "results"))

FOLDER = "application/vnd.google-apps.folder"
FIELDS = "id,name,mimeType,md5Checksum,headRevisionId,version,size,trashed,explicitlyTrashed,parents"


class ApiError(Exception):
    """An error response. Status 0 means that there was no response at all."""

    def __init__(self, status, reason, message=""):
        super().__init__(f"HTTP {status} {reason}: {message}")
        self.status, self.reason = status, reason
        self.temporary = (status in (0, 429) or status >= 500
                          or reason in ("rateLimitExceeded", "userRateLimitExceeded"))  # these come as 403


def md5(data):
    return hashlib.md5(data).hexdigest()


def _api_error(status, raw):
    try:
        err = json.loads(raw)["error"]
    except (ValueError, KeyError, TypeError):
        return ApiError(status, "unknown")
    if isinstance(err, str):  # OAuth server response
        return ApiError(status, err, json.loads(raw).get("error_description", ""))
    reason = (err.get("errors") or [{}])[0].get("reason", err.get("status", "unknown"))
    return ApiError(status, reason, err.get("message", ""))


def _http(method, url, headers=None, body=None):
    """GET is retried on temporary errors. Writes are not, because a retry would distort the result."""
    attempts = 5 if method == "GET" else 1
    for n in range(attempts):
        req = urllib.request.Request(url, data=body, method=method, headers=headers or {})
        try:
            try:
                with urllib.request.urlopen(req, timeout=60) as resp:
                    return resp.read()
            except urllib.error.HTTPError as e:
                with e:
                    error = _api_error(e.code, e.read())
        except (OSError, http.client.HTTPException) as e:
            error = ApiError(0, "networkError", str(e))
        if not error.temporary or n + 1 == attempts:
            raise error
        time.sleep(2 ** n)


class Drive:
    def __init__(self, profile, checker=None):
        self.profile = profile
        self.checker = checker or self   # whose access is used to check where a file is
        self.client_file = CONFIG / f"{profile}-client.json"
        self.token_file = CONFIG / f"{profile}-token.json"
        self.allowed = set()   # folders in which changes are allowed
        self.created = set()   # files created by this run
        self._token = json.loads(self.token_file.read_text()) if self.token_file.exists() else None

    # --- sign-in --------------------------------------------------------------

    def _client(self):
        if not self.client_file.exists():
            raise SystemExit(f"OAuth client file not found: {self.client_file}")
        self.client_file.chmod(0o600)   # browsers save downloads readable by everyone
        data = json.loads(self.client_file.read_text())
        if "installed" not in data:
            raise SystemExit("A Desktop app OAuth client is required")
        return data["installed"]

    def project(self):
        """Number of the Google Cloud project: the first part of the client ID."""
        return self._client()["client_id"].split("-")[0]

    def _save_token(self, token):
        CONFIG.mkdir(parents=True, exist_ok=True, mode=0o700)
        fd = os.open(self.token_file, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        os.fchmod(fd, 0o600)   # the mode above applies only to a new file
        with os.fdopen(fd, "w") as f:
            json.dump(token, f)
        self._token = token

    def login(self, scope, extra=None, timeout=900):
        client = self._client()
        state, verifier = secrets.token_urlsafe(24), secrets.token_urlsafe(64)
        challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
        answer = {}

        class Handler(http.server.BaseHTTPRequestHandler):
            timeout = 2   # browsers open spare connections and send nothing over them

            def do_GET(self):
                q = {k: ",".join(v) for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).items()}
                ok = q.get("state") == state and ("code" in q or "error" in q)
                if ok:
                    answer.update(q)
                text = "Done, you can close this tab." if ok else "This request is not part of the sign-in."
                self.send_response(200 if ok else 404)
                self.send_header("Content-Type", "text/plain; charset=utf-8")
                self.end_headers()
                self.wfile.write(text.encode())

            def log_message(self, *args):
                pass

        server = http.server.HTTPServer(("127.0.0.1", 0), Handler)
        server.timeout = 5
        redirect = f"http://127.0.0.1:{server.server_port}"
        url = AUTH_URL + "?" + urllib.parse.urlencode({
            "client_id": client["client_id"], "redirect_uri": redirect, "response_type": "code",
            "scope": scope, "access_type": "offline", "prompt": "consent", "state": state,
            "code_challenge": challenge, "code_challenge_method": "S256", **(extra or {})})
        print(f"Open this in a browser if the page did not open by itself:\n{url}\n", flush=True)
        if shutil.which("powershell.exe"):
            subprocess.run(["powershell.exe", "-NoProfile", "-Command", f"Start-Process '{url}'"],
                           check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        deadline = time.monotonic() + timeout
        while not answer and time.monotonic() < deadline:
            server.handle_request()
        server.server_close()
        if "code" not in answer:
            raise SystemExit(f"Sign-in failed: {answer.get('error', 'timed out')}")
        token = self._token_request({"grant_type": "authorization_code", "code": answer["code"],
                                     "redirect_uri": redirect, "code_verifier": verifier})
        if not token.get("access_token") or not token.get("refresh_token"):
            raise SystemExit("Sign-in failed: Google did not return both tokens")
        if scope not in token.get("scope", "").split():
            raise SystemExit(f"Sign-in failed: access was not granted: {scope}")
        token["picked_file_ids"] = [i for i in answer.get("picked_file_ids", "").split(",") if i]
        # Access to files selected earlier may survive a new sign-in, so E1 has to know about them.
        old = self._token or {}
        token["picked_before"] = sorted({*old.get("picked_before", []), *old.get("picked_file_ids", [])})
        self._save_token(token)
        return token

    def _token_request(self, fields):
        client = self._client()
        body = urllib.parse.urlencode({**fields, "client_id": client["client_id"],
                                       "client_secret": client.get("client_secret", "")}).encode()
        token = json.loads(_http("POST", TOKEN_URL, {"Content-Type": "application/x-www-form-urlencoded"}, body))
        token["expires_at"] = time.time() + token.get("expires_in", 3600) - 60
        return token

    def refresh(self):
        old = self._token
        new = self._token_request({"grant_type": "refresh_token", "refresh_token": old["refresh_token"]})
        self._save_token({**old, **new})

    def token(self):
        if not self._token:
            raise SystemExit(f"Sign in first for profile {self.profile}")
        if time.time() >= self._token["expires_at"]:
            self.refresh()
        return self._token

    # --- reading --------------------------------------------------------------

    def call(self, method, path, params=None, body=None, ctype="application/json; charset=UTF-8", raw=False):
        url = API + path + ("?" + urllib.parse.urlencode(params) if params else "")
        headers = {"Authorization": "Bearer " + self.token()["access_token"]}
        if body is not None:
            headers["Content-Type"] = ctype
            if not isinstance(body, bytes):
                body = json.dumps(body).encode()
        data = _http(method, url, headers, body)
        return data if raw else (json.loads(data) if data else {})

    def get(self, fid):
        return self.call("GET", f"/drive/v3/files/{fid}", {"fields": FIELDS})

    def download(self, fid):
        return self.call("GET", f"/drive/v3/files/{fid}", {"alt": "media"}, raw=True)

    def query(self, q):
        files, page = [], None
        while True:
            params = {"q": q, "fields": f"nextPageToken,incompleteSearch,files({FIELDS})", "pageSize": 1000}
            if page:
                params["pageToken"] = page
            r = self.call("GET", "/drive/v3/files", params)
            if r.get("incompleteSearch"):
                raise RuntimeError("Drive returned an incomplete listing")
            files += r.get("files", [])
            page = r.get("nextPageToken")
            if not page:
                return files

    def children(self, folder):
        return self.query(f"'{folder}' in parents and trashed = false")

    def find_test_folder(self, sub):
        """ID of the folder notes-sync-test/<sub>. Needs full access."""
        if SCOPE_FULL not in self.token().get("scope", "").split():
            raise SystemExit(f"Profile {self.profile} has no full access, its listing would be incomplete")
        roots = self.query(f"name = '{ROOT_NAME}' and mimeType = '{FOLDER}' and trashed = false and 'me' in owners")
        roots = [f for f in roots if f["name"] == ROOT_NAME]
        if len(roots) != 1:
            raise SystemExit(f"{ROOT_NAME} folders in Drive: {len(roots)}, exactly one is needed")
        subs = [f for f in self.children(roots[0]["id"]) if f["name"] == sub and f["mimeType"] == FOLDER]
        if len(subs) != 1:
            raise SystemExit(f"{ROOT_NAME}/{sub} folders in Drive: {len(subs)}, exactly one is needed")
        return subs[0]["id"]

    # --- changes: only inside the allowed folders -----------------------------

    def allow(self, folder):
        self.allowed.add(folder)

    def _guard(self, fid):
        parents = set(self.checker.get(fid).get("parents", []))
        if not parents or not parents <= self.allowed:
            raise RuntimeError("The file is outside the test folder, change refused")

    def patch(self, fid, meta):
        self._guard(fid)
        return self.call("PATCH", f"/drive/v3/files/{fid}", {"fields": FIELDS}, meta)

    def move(self, fid, src, dst):
        if dst not in self.allowed:
            raise RuntimeError("Files can only be moved between test folders")
        self._guard(fid)
        return self.call("PATCH", f"/drive/v3/files/{fid}",
                         {"fields": FIELDS, "addParents": dst, "removeParents": src}, {})

    def upload(self, fid, data):
        self._guard(fid)
        return self.call("PATCH", f"/upload/drive/v3/files/{fid}",
                         {"uploadType": "media", "fields": FIELDS}, data, "text/markdown")

    def create(self, folder, name, data=b"", fid=None, mime="text/markdown"):
        if folder not in self.allowed:
            raise RuntimeError("Files can only be created in a test folder")
        meta = {"name": name, "parents": [folder], "mimeType": mime, **({"id": fid} if fid else {})}
        if mime == FOLDER:
            r = self.call("POST", "/drive/v3/files", {"fields": FIELDS}, meta)
        else:
            b = "b" + secrets.token_hex(16)
            body = (f"--{b}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n{json.dumps(meta)}\r\n"
                    f"--{b}\r\nContent-Type: {mime}\r\n\r\n").encode() + data + f"\r\n--{b}--".encode()
            r = self.call("POST", "/upload/drive/v3/files", {"uploadType": "multipart", "fields": FIELDS},
                          body, f"multipart/related; boundary={b}")
        if mime != FOLDER:   # deleting a folder would also delete files that this run did not create
            self.created.add(r["id"])
        return r

    def delete_own(self, fid):
        """Permanent deletion. Only for a file created by this run."""
        if fid not in self.created:
            raise RuntimeError("Only files created by this run can be permanently deleted")
        self._guard(fid)
        self.call("DELETE", f"/drive/v3/files/{fid}", raw=True)

    def new_id(self):
        return self.call("GET", "/drive/v3/files/generateIds", {"count": 1})["ids"][0]

    def revisions(self, fid):
        out, page = [], None
        while True:
            params = {"fields": "nextPageToken,revisions(id,modifiedTime,md5Checksum,keepForever,size)"}
            if page:
                params["pageToken"] = page
            r = self.call("GET", f"/drive/v3/files/{fid}/revisions", params)
            out += r.get("revisions", [])
            page = r.get("nextPageToken")
            if not page:
                return out

    def keep_revision(self, fid, rid, keep):
        self._guard(fid)
        return self.call("PATCH", f"/drive/v3/files/{fid}/revisions/{rid}",
                         {"fields": "id,keepForever"}, {"keepForever": keep})

    def download_revision(self, fid, rid):
        return self.call("GET", f"/drive/v3/files/{fid}/revisions/{rid}", {"alt": "media"}, raw=True)


# --- shared by E1 and E2 -------------------------------------------------------

WAIT = float(os.environ.get("NOTES_WAIT", 300))
POLL = float(os.environ.get("NOTES_POLL", 5))


def wait_for(check, what, timeout=None):
    """Waits until check() returns something other than None. Returns None on timeout."""
    deadline = time.monotonic() + (WAIT if timeout is None else timeout)
    while True:
        r = check()
        if r is not None:
            return r
        if time.monotonic() >= deadline:
            print(f"  timed out waiting for: {what}", flush=True)
            return None
        time.sleep(min(POLL, max(0.05, deadline - time.monotonic())))


def attempt(fn):
    """Outcome of an attempt: 'ok', or the status code and reason."""
    try:
        fn()
        return "ok"
    except ApiError as e:
        return f"{e.status} {e.reason}"


class Report:
    """Results of one run in a file of its own, so that a later run cannot replace them.

    The file says "complete": true only if the run got to the end.
    """

    def __init__(self, name):
        self.path = RESULTS / f"{name}-{time.strftime('%Y%m%d-%H%M%S')}.json"
        self.data = {"api": API, "complete": False}

    def __enter__(self):
        self.save()
        return self

    def __exit__(self, kind, error, trace):
        if error is not None:
            self.data["stopped"] = f"{kind.__name__}: {error}"
            self.save()
        print(f"Results: {self.path}", flush=True)

    def add(self, key, value):
        self.data[key] = value
        print(f"- {key}: {json.dumps(value, ensure_ascii=False)}", flush=True)
        self.save()

    def save(self):
        RESULTS.mkdir(parents=True, exist_ok=True)
        self.path.write_text(json.dumps(self.data, ensure_ascii=False, indent=2) + "\n")
