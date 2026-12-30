"""A small in-memory Google Drive for the tests: the API, the OAuth token endpoint and Drive for Windows.

It implements only what the experiments use. Profile e2 has full access. What profile e1 can reach depends on
`access`, because that is the question E1 asks:

  full      everything in the selected folder
  existing  only the files that were in the folder when it was selected
  none      nothing
  readonly  everything can be read, nothing can be changed
"""
import base64
import hashlib
import http.server
import itertools
import json
import re
import threading
import urllib.parse
from dataclasses import dataclass, field

FOLDER = "application/vnd.google-apps.folder"
SCOPE_FULL = "https://www.googleapis.com/auth/drive"
SCOPE_FILE = "https://www.googleapis.com/auth/drive.file"


class Refused(Exception):
    def __init__(self, status, reason):
        self.status, self.reason = status, reason


@dataclass
class File:
    id: str
    name: str
    parents: list
    mime: str
    created: int   # position in the order of events, compared with the moment of selection
    creator: str
    trashed: bool = False
    revisions: list = field(default_factory=list)


@dataclass
class Revision:
    id: str
    data: bytes
    keep: bool = False

    @property
    def md5(self):
        return hashlib.md5(self.data).hexdigest()


class FakeDrive:
    def __init__(self, local, access="full", page_size=2, keep_id_on_recreate=False, sync_deletions=True):
        self.local, self.access, self.page_size = local, access, page_size
        self.keep_id_on_recreate, self.sync_deletions = keep_id_on_recreate, sync_deletions
        self.download_lag = 25    # syncs before a change made in Drive reaches the computer, None for never
        self.on_conflict = "overwrite"   # or "copy", or "lose": what a save over an unseen change does
        self.files = {}
        self.synced = {}     # (folder, name) -> (file ID, text) as of the last sync
        self.scanned = {}    # (folder, name) -> text seen by the last sync, to skip half-written files
        self.waiting = {}    # (folder, name) -> syncs since a change was noticed in Drive
        self.clients = {}    # client ID -> (profile, secret)
        self.codes = {}      # authorization code -> the request it was issued for
        self.tokens = {}     # access or refresh token -> (profile, scope)
        self.changes = []    # (profile, method, file ID) of every change through the API
        self.fault = lambda profile, method, path, query: None   # may return (status, reason)
        self.replace_lag = None   # a number: an edit makes a new file and the old one is trashed so many syncs later
        self.outdated = []   # [syncs left, file ID]
        self.ignored = set()   # fields whose changes are accepted but have no effect
        self.count = itertools.count(1)
        self.lock = threading.RLock()

        self.root = self.add("notes-sync-test", "my-drive", mime=FOLDER)
        self.folders = {sub: self.add(sub, self.root, mime=FOLDER) for sub in ("e1", "e2")}
        self.notes = self.add("notes", "my-drive", mime=FOLDER)
        self.private = self.add("private.md", self.notes, b"must stay as it is\n")
        self.selected_at = next(self.count)

    # --- lifecycle ------------------------------------------------------------

    def start(self):
        handler = type("Handler", (Handler,), {"drive": self})
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
        self.url = f"http://127.0.0.1:{self.server.server_port}"
        self.stopping = threading.Event()
        self.threads = [threading.Thread(target=self.server.serve_forever, args=(0.02,)),
                        threading.Thread(target=self._sync_forever)]
        for t in self.threads:
            t.start()

    def stop(self):
        self.stopping.set()
        self.server.shutdown()
        for t in self.threads:
            t.join()
        self.server.server_close()

    # --- state ----------------------------------------------------------------

    def add(self, name, parent, data=None, mime="text/markdown", creator="user", fid=None):
        with self.lock:
            fid = fid or f"file-{next(self.count)}"
            revisions = [] if data is None else [self._revision(data)]
            self.files[fid] = File(fid, name, [parent], mime, next(self.count), creator, revisions=revisions)
            return fid

    def _revision(self, data):
        return Revision(f"rev-{next(self.count)}", data)

    def find(self, sub, name):
        with self.lock:
            return [f for f in self.files.values()
                    if f.name == name and f.parents == [self.folders[sub]] and not f.trashed]

    def select_folder(self):
        """The moment at which the user selects the folder in the Picker."""
        self.selected_at = next(self.count)

    # --- Google Drive for Windows ---------------------------------------------

    def _sync_forever(self):
        while not self.stopping.wait(0.02):
            self.sync()

    def sync(self):
        """One pass. Uploads local changes; of the changes made in Drive, downloads only new texts."""
        with self.lock:
            for item in self.outdated:
                item[0] -= 1
                if item[0] <= 0:
                    self.files[item[1]].trashed = True
            for sub, folder in self.folders.items():
                path = self.local / "notes-sync-test" / sub
                now = {}
                for p in path.iterdir() if path.is_dir() else ():
                    try:
                        if not p.name.startswith("~"):
                            now[p.name] = p.read_bytes()
                    except FileNotFoundError:   # renamed in the meantime
                        pass
                for name in [n for s, n in self.synced if s == sub and n not in now]:
                    if self.sync_deletions:
                        self.files[self.synced.pop((sub, name))[0]].trashed = True
                for name, data in now.items():
                    if self.scanned.get((sub, name)) == data:
                        self._sync_file((sub, name), folder, path / name, data)
                    self.scanned[sub, name] = data

    def _sync_file(self, key, folder, path, data):
        fid, old = self.synced.get(key, (None, None))
        if fid is None and self.keep_id_on_recreate:
            fid = next((f.id for f in self.files.values()
                        if f.name == path.name and f.parents == [folder] and f.trashed), None)
        if fid is None:
            self.synced[key] = self.add(path.name, folder, data), data
            return
        f = self.files.get(fid)
        if f is None:   # permanently deleted through the API
            return
        head = f.revisions[-1].data
        if data == old:
            if head != old and self.download_lag is not None and not f.trashed:
                self.waiting[key] = self.waiting.get(key, 0) + 1
                if self.waiting[key] >= self.download_lag:
                    del self.waiting[key]
                    path.write_bytes(head)
                    self.synced[key] = fid, head
            return
        self.waiting.pop(key, None)
        if old is not None and head != old and self.on_conflict == "copy":
            copy = path.with_name(f"{path.stem} (1){path.suffix}")
            copy.write_bytes(data)
            path.write_bytes(head)
            self.synced[key[0], copy.name] = self.add(copy.name, folder, data), data
            self.synced[key] = fid, head
            return
        if old is not None and head != old and self.on_conflict == "lose":
            f.revisions.pop()
        if old is not None and self.replace_lag is not None:
            self.outdated.append([self.replace_lag, fid])
            fid = self.add(path.name, folder, data)
        else:
            f.trashed = False
            f.revisions.append(self._revision(data))
        self.synced[key] = fid, data

    # --- sign-in --------------------------------------------------------------

    def consent(self, url, picked=()):
        """What the user does in the browser. Returns the address to which Google redirects."""
        q = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(url).query))
        assert q["client_id"] in self.clients and q["response_type"] == "code"
        assert q["code_challenge_method"] == "S256" and q["access_type"] == "offline"
        code = f"secret-code-{next(self.count)}"
        self.codes[code] = q
        answer = {"state": q["state"], "code": code, "scope": q["scope"]}
        if picked:
            answer["picked_file_ids"] = ",".join(picked)
        return q["redirect_uri"] + "/?" + urllib.parse.urlencode(answer)

    def issue(self, profile, scope):
        n = next(self.count)
        access, refresh = f"secret-access-{n}", f"secret-refresh-{n}"
        self.tokens[access] = self.tokens[refresh] = profile, scope
        return {"access_token": access, "refresh_token": refresh, "expires_in": 3600, "scope": scope}

    def token(self, form):
        profile, secret = self.clients.get(form["client_id"], (None, None))
        if secret is None or form.get("client_secret") != secret:
            raise Refused(401, "invalid_client")
        if form["grant_type"] == "refresh_token":
            if form["refresh_token"] not in self.tokens:
                raise Refused(400, "invalid_grant")
            new = self.issue(*self.tokens[form["refresh_token"]])
            del new["refresh_token"]   # Google does not send it again
            return new
        asked = self.codes.pop(form["code"], None)
        verifier = hashlib.sha256(form.get("code_verifier", "").encode()).digest()
        if (not asked or asked["redirect_uri"] != form["redirect_uri"]
                or asked["code_challenge"] != base64.urlsafe_b64encode(verifier).rstrip(b"=").decode()):
            raise Refused(400, "invalid_grant")
        return self.issue(profile, asked["scope"])

    # --- API ------------------------------------------------------------------

    def _visible(self, profile, f):
        if profile != "e1" or f.creator == "e1":
            return True
        folder = self.folders["e1"]
        if self.access == "none" or not (f.id == folder or f.parents == [folder]):
            return False
        return self.access != "existing" or f.created < self.selected_at

    def _file(self, profile, fid):
        f = self.files.get(fid)
        if f is None or not self._visible(profile, f):
            raise Refused(404, "notFound")
        return f

    def _change(self, profile, method, fid):
        """Records a change, refusing it if the profile may only read."""
        if profile == "e1" and self.access == "readonly":
            raise Refused(403, "appNotAuthorizedToFile")
        self.changes.append((profile, method, fid))

    def _trashed(self, f):
        """A file in a trashed folder is trashed too, but not explicitly."""
        return f.trashed or any(self._trashed(self.files[p]) for p in f.parents if p in self.files)

    def _meta(self, f):
        out = {"id": f.id, "name": f.name, "mimeType": f.mime, "parents": f.parents, "trashed": self._trashed(f),
               "explicitlyTrashed": f.trashed}
        if f.revisions:
            out |= {"md5Checksum": f.revisions[-1].md5, "headRevisionId": f.revisions[-1].id}
        return out

    def _page(self, key, items, query):
        start = int(query.get("pageToken", 0))
        end = start + self.page_size
        return {key: items[start:end], **({"nextPageToken": str(end)} if end < len(items) else {})}

    def _list(self, profile, query):
        q = query["q"]
        assert "trashed = false" in q
        if parent := re.match(r"'([^']+)' in parents", q):
            self._file(profile, parent[1])
            found = [f for f in self.files.values() if parent[1] in f.parents]
        else:
            name = re.match(r"name = '([^']+)' and mimeType = '([^']+)'", q)
            found = [f for f in self.files.values() if (f.name, f.mime) == (name[1], name[2])]
        return self._page("files", [self._meta(f) for f in found if not self._trashed(f) and self._visible(profile, f)], query)

    def _create(self, profile, query, headers, body):
        data = None
        if query.get("uploadType") == "multipart":
            boundary = headers["Content-Type"].split("boundary=")[1].encode()
            _, meta, media, _ = body.split(b"--" + boundary)
            body = meta.split(b"\r\n\r\n", 1)[1]
            data = media.split(b"\r\n\r\n", 1)[1].removesuffix(b"\r\n")
        meta = json.loads(body)
        self._file(profile, meta["parents"][0])
        if meta.get("id") in self.files:
            raise Refused(409, "fileIdInUse")
        self._change(profile, "POST", meta["parents"][0])
        fid = self.add(meta["name"], meta["parents"][0], data, meta["mimeType"], profile, meta.get("id"))
        return self._meta(self.files[fid])

    def _revisions(self, profile, method, f, rid, query, body):
        if rid is None:
            return self._page("revisions", [{"id": r.id, "md5Checksum": r.md5, "keepForever": r.keep}
                                            for r in f.revisions], query)
        rev = next(r for r in f.revisions if r.id == rid)
        if method == "PATCH":
            self._change(profile, method, f.id)
            rev.keep = json.loads(body)["keepForever"]
            return {"id": rev.id, "keepForever": rev.keep}
        if not rev.keep:
            raise Refused(403, "revisionNotDownloadable")
        return rev.data

    def api(self, method, path, query, headers, body):
        access = headers.get("Authorization", "").removeprefix("Bearer ")
        if access not in self.tokens:
            raise Refused(401, "authError")
        profile = self.tokens[access][0]
        if fault := self.fault(profile, method, path, query):
            raise Refused(*fault)
        if path == "/drive/v3/files/generateIds":
            return {"ids": [f"generated-{next(self.count)}"]}
        if path.endswith("/drive/v3/files"):
            return self._list(profile, query) if method == "GET" else self._create(profile, query, headers, body)
        upload, fid, revisions, rid = re.fullmatch(
            r"(/upload)?/drive/v3/files/([\w-]+)(/revisions(?:/([\w-]+))?)?", path).groups()
        f = self._file(profile, fid)
        if revisions:
            return self._revisions(profile, method, f, rid, query, body)
        if method == "GET":
            return f.revisions[-1].data if query.get("alt") == "media" else self._meta(f)
        self._change(profile, method, fid)
        if method == "DELETE":
            del self.files[fid]
            return b""
        if upload:
            f.revisions.append(self._revision(body))
        else:
            for key, value in json.loads(body).items():
                assert key in ("name", "trashed"), key
                if key not in self.ignored:
                    setattr(f, key, value)
            if "addParents" in query:
                f.parents = [p for p in f.parents if p != query.get("removeParents")] + [query["addParents"]]
        return self._meta(f)


class Handler(http.server.BaseHTTPRequestHandler):
    drive: FakeDrive

    def respond(self):
        url = urllib.parse.urlsplit(self.path)
        query = dict(urllib.parse.parse_qsl(url.query))
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        status = 200
        try:
            with self.drive.lock:
                if url.path == "/token":
                    out = self.drive.token(dict(urllib.parse.parse_qsl(body.decode())))
                else:
                    out = self.drive.api(self.command, url.path, query, self.headers, body)
        except Refused as e:
            status = e.status
            out = {"error": e.reason if url.path == "/token" else
                   {"code": e.status, "message": e.reason, "errors": [{"reason": e.reason}]}}
        data = out if isinstance(out, bytes) else json.dumps(out).encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    do_GET = do_POST = do_PATCH = do_DELETE = respond

    def log_message(self, *args):
        pass
