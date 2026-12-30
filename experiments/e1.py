"""E1: does a folder selected in the Google Picker with drive.file give access to its contents?

  python3 e1.py login   sign in and select the folder notes-sync-test/e1
  python3 e1.py run     run the checks

The complete file list to compare with comes from profile e2, which has drive access.
"""
import sys

from gdrive import LOCAL_ROOT, SCOPE_FILE, ApiError, Drive, Report, attempt, md5, wait_for

LOCAL = LOCAL_ROOT / "e1"


def login():
    token = Drive("e1").login(SCOPE_FILE, {"trigger_onepick": "true", "allow_folder_selection": "true"})
    print("Scopes:", token.get("scope"))
    print("Items selected:", len(token["picked_file_ids"]))


def visibility(picked, truth, folder, timeout):
    """For each file in the folder: is it in the listing, available by ID and readable?"""
    want = {f["id"]: f for f in truth.children(folder)}

    def listed():
        ids = {f["id"] for f in picked.children(folder)}
        return ids if want.keys() <= ids else None

    try:
        ids = wait_for(listed, "complete listing with drive.file", timeout) or {f["id"] for f in picked.children(folder)}
    except ApiError as e:
        print(f"  folder listing: {e}")
        ids = set()
    return {f["name"]: {"list": i in ids, "get": attempt(lambda: picked.get(i)),
                        "read": attempt(lambda: picked.download(i))}
            for i, f in want.items()}


def full(rows):
    return bool(rows) and all(r["list"] and r["get"] == "ok" and r["read"] == "ok" for r in rows.values())


def run():
    picked, truth, rep = Drive("e1"), Drive("e2"), Report("e1")
    folder = truth.find_test_folder("e1")
    token = picked.token()
    scopes = token.get("scope", "").split()
    rep.add("scopes", scopes)
    if scopes != [SCOPE_FILE]:
        raise SystemExit("The token has extra scopes, the result would not be reliable")
    if token["picked_file_ids"] != [folder]:
        raise SystemExit("The selection is not exactly the folder notes-sync-test/e1. Run login again")
    missing = {"pc-1.md", "pc-2.txt", "pc-replace.md", "pc-trash.md", "web-1.md"} - {
        f["name"] for f in truth.children(folder)}
    if missing:
        raise SystemExit(f"Files missing from folder e1: {', '.join(sorted(missing))}. Experiment not started")
    picked.allow(folder)

    print("\n1. Files that were already in the folder")
    before = visibility(picked, truth, folder, 30)
    rep.add("existing", before)

    print("\n2. Files added after the folder was selected")
    old = {f["name"]: f["id"] for f in truth.children(folder)}
    late = b"# pc-late\nAdded after the folder was picked.\n"
    fresh = b"# pc-replace\nSame name, recreated.\n"
    (LOCAL / "pc-late.md").write_bytes(late)
    (LOCAL / "pc-replace.md").unlink(missing_ok=True)

    def gone():
        return True if "pc-replace.md" not in {f["name"] for f in truth.children(folder)} else None

    wait_for(gone, "deletion of pc-replace.md in Drive")
    (LOCAL / "pc-replace.md").write_bytes(fresh)

    def arrived():
        now = {f["name"]: f for f in truth.children(folder)}
        ok = (now.get("pc-late.md", {}).get("md5Checksum") == md5(late)
              and now.get("pc-replace.md", {}).get("md5Checksum") == md5(fresh))
        return now if ok else None

    now = wait_for(arrived, "new files in Drive")
    if now is None:
        raise SystemExit("Google Drive for Windows did not upload the files, experiment incomplete")
    rep.add("replaced_file_got_new_id", now["pc-replace.md"]["id"] != old.get("pc-replace.md"))
    picked.refresh()
    after = visibility(picked, truth, folder, 60)
    later = {n: after[n] for n in ("pc-late.md", "pc-replace.md")}
    rep.add("added_later", later)

    print("\n3. Changes")
    ids = {n: f["id"] for n, f in now.items()}
    writes = {}
    for name in ("pc-1.md", "pc-late.md", "web-1.md"):
        if name in ids:
            writes[f"edit {name}"] = attempt(lambda: picked.upload(ids[name], b"# edited by e1\n"))
    if "pc-2.txt" in ids:
        writes["rename pc-2.txt"] = attempt(lambda: picked.patch(ids["pc-2.txt"], {"name": "pc-2-renamed.txt"}))
    if "pc-trash.md" in ids:
        writes["trash pc-trash.md"] = attempt(lambda: picked.patch(ids["pc-trash.md"], {"trashed": True}))
    writes["create"] = attempt(lambda: picked.create(folder, "e1-created.md", b"# created by e1\n"))
    rep.add("writes", writes)

    answers = {"existing files": full(before), "added later": full(later),
               "changes": len(writes) == 6 and all(v == "ok" for v in writes.values())}
    print()
    rep.add("verdict", {**answers, "drive.file is enough": all(answers.values())})


if __name__ == "__main__":
    commands = {"login": login, "run": run}
    if len(sys.argv) != 2 or sys.argv[1] not in commands:
        raise SystemExit(__doc__)
    commands[sys.argv[1]]()
