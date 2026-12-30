"""E1: does a folder selected in the Google Picker with drive.file give access to its contents?

  python3 e1.py login   sign in and select the folder notes-sync-test/e1
  python3 e1.py run     run the checks

The complete file list to compare with comes from profile e2, which has drive access.
"""
import os
import sys

from gdrive import LOCAL_ROOT, SCOPE_FILE, ApiError, Drive, Report, attempt, md5, wait_for

LOCAL = LOCAL_ROOT / "e1"
FROM_PC = {"pc-1.md", "pc-2.txt", "pc-replace.md", "pc-trash.md"}
EXPECTED = FROM_PC | {"web-1.md"}
ADDED_LATER = ("pc-late.md", "pc-replace.md")

# How long to wait for files to become visible: those already in the folder and those added later.
VISIBLE_EXISTING = float(os.environ.get("NOTES_VISIBLE_EXISTING", 30))
VISIBLE_LATER = float(os.environ.get("NOTES_VISIBLE_LATER", 60))

# Results that prove a lack of access. Others, such as 401, 429, 5xx, a network error or a disabled API,
# prove nothing.
NO_ACCESS = {False, "404 notFound", "403 appNotAuthorizedToFile", "403 insufficientFilePermissions",
             "403 insufficientParentPermissions", "403 insufficientPermissions", "403 forbidden",
             "wrong content", "accepted but not applied"}


def login():
    token = Drive("e1").login(SCOPE_FILE, {"trigger_onepick": "true", "allow_folder_selection": "true"})
    print("Scopes:", token.get("scope"))
    print("Items selected:", len(token["picked_file_ids"]))


def judge(outcomes):
    """True only if everything worked, False if something was refused, otherwise 'inconclusive'."""
    outcomes = list(outcomes)
    if any(o in NO_ACCESS for o in outcomes):
        return False
    return True if outcomes and all(o in (True, "ok") for o in outcomes) else "inconclusive"


def judge_rows(rows):
    return judge(v for row in rows.values() for v in row.values())


def snapshot(truth, folder):
    """Files in the folder by name, or None if two share a name: one could hide the other."""
    files = truth.children(folder)
    named = {f["name"]: f for f in files}
    return named if len(named) == len(files) else None


def visibility(picked, files, folder, timeout):
    """For each file: is it in the listing, available by ID and readable?"""
    want, last = {f["id"] for f in files.values()}, {}

    def listed():
        try:
            last["ids"] = {f["id"] for f in picked.children(folder)}
        except ApiError as e:
            last["ids"] = f"{e.status} {e.reason}"
            return None
        return True if want <= last["ids"] else None

    def read(f):
        same = []
        outcome = attempt(lambda: same.append(md5(picked.download(f["id"])) == f.get("md5Checksum")))
        return outcome if outcome != "ok" or same[0] else "wrong content"

    wait_for(listed, "complete listing with drive.file", timeout)
    ids = last["ids"]
    return {name: {"list": ids if isinstance(ids, str) else f["id"] in ids,
                   "get": attempt(lambda: picked.get(f["id"])), "read": read(f)}
            for name, f in files.items()}


def change(truth, fn, expected):
    """Outcome of a change, confirmed with full access."""
    result = {}
    outcome = attempt(lambda: result.update(fn()))
    if outcome != "ok":
        return outcome
    try:
        now = truth.get(result["id"])
    except ApiError as e:
        return f"not confirmed: {e.status} {e.reason}"
    return "ok" if all(now.get(k) == v for k, v in expected.items()) else "accepted but not applied"


def check_scopes(picked, rep):
    scopes = picked.token().get("scope", "").split()
    rep.add("scopes", scopes)
    if scopes != [SCOPE_FILE]:
        raise SystemExit("The token has extra scopes, the result would not be reliable")


def check_start(picked, truth, folder):
    """The files at the start. Stops if the state of the folder could distort the result."""
    if picked.token()["picked_file_ids"] != [folder]:
        raise SystemExit("The selection is not exactly the folder notes-sync-test/e1. Run login again")
    files = snapshot(truth, folder)
    if files is None:
        raise SystemExit("Folder e1 has several files with the same name. Experiment not started")
    if missing := EXPECTED - files.keys():
        raise SystemExit(f"Files missing from folder e1: {', '.join(sorted(missing))}. Experiment not started")
    extra = files.keys() - EXPECTED | ({"pc-late.md"} if (LOCAL / "pc-late.md").exists() else set())
    if extra:
        raise SystemExit(f"Folder e1 is not clean, extra files: {', '.join(sorted(extra))}. Delete the folder, "
                         "prepare it again and select it in a new login")
    if {f["id"] for f in files.values()} & set(picked.token().get("picked_before", [])):
        raise SystemExit("Some of the files were selected directly in an earlier login. Delete the folder, "
                         "prepare it again and select it in a new login")
    for name in sorted(FROM_PC):
        path = LOCAL / name
        if not path.is_file() or md5(path.read_bytes()) != files[name].get("md5Checksum"):
            raise SystemExit(f"{name} on the computer and in Drive differ. Experiment not started")
    return files


def run():
    with Report("e1") as rep:
        truth = Drive("e2")
        picked = Drive("e1", checker=truth)
        if picked.project() == truth.project():
            raise SystemExit("E1 and E2 use the same Google Cloud project, the result would not be reliable")
        check_scopes(picked, rep)
        folder = truth.find_test_folder("e1")
        files = check_start(picked, truth, folder)
        picked.allow(folder)
        check_access(picked, truth, folder, files, rep)


def check_access(picked, truth, folder, files, rep):
    print("\n1. Files that were already in the folder")
    before = visibility(picked, files, folder, VISIBLE_EXISTING)
    rep.add("existing", before)

    print("\n2. Files added after the folder was selected")
    late = b"# pc-late\nAdded after the folder was picked.\n"
    fresh = b"# pc-replace\nSame name, recreated.\n"
    (LOCAL / "pc-late.md").write_bytes(late)
    (LOCAL / "pc-replace.md").unlink()

    def gone():
        return True if all(f["name"] != "pc-replace.md" for f in truth.children(folder)) else None

    if wait_for(gone, "deletion of pc-replace.md in Drive") is None:
        raise SystemExit("Google Drive for Windows did not delete pc-replace.md, experiment incomplete")
    (LOCAL / "pc-replace.md").write_bytes(fresh)

    def arrived():
        now = snapshot(truth, folder)
        ok = (now and now.keys() >= EXPECTED | {"pc-late.md"}
              and now["pc-late.md"].get("md5Checksum") == md5(late)
              and now["pc-replace.md"].get("md5Checksum") == md5(fresh))
        return now if ok else None

    now = wait_for(arrived, "new files in Drive")
    if now is None:
        raise SystemExit("Google Drive for Windows did not upload the files, experiment incomplete")
    old_ids = {f["id"] for f in files.values()}
    new_ids = {name: now[name]["id"] not in old_ids for name in ADDED_LATER}
    rep.add("added_later_have_new_ids", new_ids)
    picked.refresh()
    check_scopes(picked, rep)
    later = visibility(picked, {name: now[name] for name in ADDED_LATER}, folder, VISIBLE_LATER)
    rep.add("added_later", later)

    print("\n3. Changes")
    text = b"# edited by e1\n"
    ids = {name: f["id"] for name, f in now.items()}
    changes = {f"edit {name}": (lambda fid=ids[name]: picked.upload(fid, text), {"md5Checksum": md5(text)})
               for name in ("pc-1.md", "pc-late.md", "web-1.md")}
    changes["rename pc-2.txt"] = (lambda: picked.patch(ids["pc-2.txt"], {"name": "pc-2-renamed.txt"}),
                                  {"name": "pc-2-renamed.txt"})
    changes["trash pc-trash.md"] = (lambda: picked.patch(ids["pc-trash.md"], {"trashed": True}), {"trashed": True})
    changes["create"] = (lambda: picked.create(folder, "e1-created.md", text),
                         {"parents": [folder], "md5Checksum": md5(text)})
    writes = {}
    for label, (fn, expected) in changes.items():
        writes[label] = change(truth, fn, expected)
        rep.add("writes", writes)

    added = judge_rows(later)
    if added is True and not all(new_ids.values()):
        added = "inconclusive"   # a file that kept its ID was not added later
    answers = {"existing files": judge_rows(before), "added later": added, "changes": judge(writes.values())}
    print()
    rep.add("verdict", {**answers, "drive.file is enough": judge(answers.values())})
    rep.add("complete", True)


if __name__ == "__main__":
    commands = {"login": login, "run": run}
    if len(sys.argv) != 2 or sys.argv[1] not in commands:
        raise SystemExit(__doc__)
    commands[sys.argv[1]]()
