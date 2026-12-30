"""E2: how does the real Drive behave? Changes only the folder notes-sync-test/e2.

  python3 e2.py login    sign in with drive access
  python3 e2.py run      all automatic checks
  python3 e2.py editor   wait until you edit pc-editor.md in your editor
"""
import os
import sys

from gdrive import FOLDER, LOCAL_ROOT, SCOPE_FULL, ApiError, Drive, Report, attempt, md5, wait_for

LOCAL = LOCAL_ROOT / "e2"


def login():
    token = Drive("e2").login(SCOPE_FULL)
    print("Scopes:", token.get("scope"))


def by_name(drive, folder, name):
    return [f for f in drive.children(folder) if f["name"] == name]


def state(drive, fid):
    try:
        f = drive.get(fid)
        return {"trashed": f.get("trashed"), "explicitlyTrashed": f.get("explicitlyTrashed"),
                "parents": len(f.get("parents", []))}
    except ApiError as e:
        return f"{e.status} {e.reason}"


def saved_from_pc(drive, folder, name, save, data):
    """Saves a file on the computer using save() and checks what happened to its ID."""
    before = by_name(drive, folder, name)
    if len(before) != 1:
        return f"files named {name}: {len(before)}, check skipped"
    old = before[0]["id"]
    save(LOCAL / name, data)
    new = wait_for(lambda: next((f for f in by_name(drive, folder, name) if f.get("md5Checksum") == md5(data)), None),
                   f"{name} in Drive")
    if new is None:
        return "the change did not reach Drive"
    return {"same_id": new["id"] == old, "old_id_state": state(drive, old)}


def in_place(path, data):
    with open(path, "r+b") as f:
        f.write(data)
        f.truncate()


def rename_over(path, data):
    tmp = path.with_name("~" + path.name + ".tmp")
    tmp.write_bytes(data)
    os.replace(tmp, path)


def recreate(path, data):
    path.unlink()
    path.write_bytes(data)


def run():
    d, rep = Drive("e2"), Report("e2")
    folder = d.find_test_folder("e2")
    d.allow(folder)

    print("\n1. Fields of files not uploaded by an app")
    rep.add("fields", {f["name"]: {"mimeType": f["mimeType"], "md5": "md5Checksum" in f,
                                   "headRevisionId": "headRevisionId" in f}
                       for f in d.children(folder) if f["mimeType"] != FOLDER})
    crlf = by_name(d, folder, "pc-crlf.txt")
    if crlf and (LOCAL / "pc-crlf.txt").exists():
        rep.add("bytes_unchanged_crlf", d.download(crlf[0]["id"]) == (LOCAL / "pc-crlf.txt").read_bytes())

    print("\n2. Does the ID survive an edit on the computer?")
    rep.add("pc_in_place", saved_from_pc(d, folder, "pc-inplace.md", in_place, b"# edited in place\n"))
    rep.add("pc_rename_over", saved_from_pc(d, folder, "pc-rename-over.md", rename_over, b"# renamed over\n"))
    rep.add("pc_recreate", saved_from_pc(d, folder, "pc-recreate.md", recreate, b"# recreated\n"))

    print("\n3. What does a lookup by ID show when the file is not in the folder?")
    gone = by_name(d, folder, "pc-delete.md")
    if len(gone) == 1:
        (LOCAL / "pc-delete.md").unlink(missing_ok=True)
        wait_for(lambda: None if by_name(d, folder, "pc-delete.md") else True, "deletion of pc-delete.md in Drive")
        rep.add("deleted_on_pc", state(d, gone[0]["id"]))
    f = d.create(folder, "api-trash.md", b"trash\n")
    d.patch(f["id"], {"trashed": True})
    rep.add("trashed_by_api", state(d, f["id"]))
    rep.add("trashed_is_listed", bool(by_name(d, folder, "api-trash.md")))
    sub = d.create(folder, "moved", mime=FOLDER)
    d.allow(sub["id"])
    f = d.create(folder, "api-move.md", b"move\n")
    moved = d.move(f["id"], folder, sub["id"])
    rep.add("moved", {"parents_is_new_folder": moved.get("parents") == [sub["id"]], "state": state(d, f["id"])})
    f = d.create(folder, "api-delete.md", b"delete\n")
    d.delete_own(f["id"])
    rep.add("deleted_forever", state(d, f["id"]))

    print("\n4. Revision history and a foreign edit inside the window")
    texts = [b"base\n", b"foreign edit\n", b"our edit\n"]
    f = d.create(folder, "api-revisions.md", texts[0])
    heads = [f["headRevisionId"]] + [d.upload(f["id"], t)["headRevisionId"] for t in texts[1:]]
    revs = d.revisions(f["id"])
    rep.add("revisions", {"heads_differ": len(set(heads)) == 3, "listed_in_order": [r["id"] for r in revs] == heads,
                          "have_md5": all(r.get("md5Checksum") for r in revs)})
    foreign = heads[1]
    result = {"without_keep": attempt(lambda: d.download_revision(f["id"], foreign)),
              "set_keep": attempt(lambda: d.keep_revision(f["id"], foreign, True))}
    try:
        result["text_recovered"] = d.download_revision(f["id"], foreign) == texts[1]
    except ApiError as e:
        result["text_recovered"] = f"{e.status} {e.reason}"
    result["unset_keep"] = attempt(lambda: d.keep_revision(f["id"], foreign, False))
    rep.add("foreign_revision", result)

    print("\n5. Creating twice with the same ID")
    fid = d.new_id()
    first = attempt(lambda: d.create(folder, "api-same-id.md", b"first\n", fid))
    second = attempt(lambda: d.create(folder, "api-same-id.md", b"second\n", fid))
    rep.add("same_id", {"first": first, "second": second, "files": len(by_name(d, folder, "api-same-id.md")),
                        "text_is_first": d.download(fid) == b"first\n"})
    print("\nDone.")


def editor():
    d, rep = Drive("e2"), Report("e2-editor")
    folder = d.find_test_folder("e2")
    before = by_name(d, folder, "pc-editor.md")
    if len(before) != 1:
        raise SystemExit("The test folder must contain exactly one pc-editor.md")
    old = before[0]
    print("Edit and save notes-sync-test\\e2\\pc-editor.md in your editor. Waiting 15 minutes.", flush=True)
    new = wait_for(lambda: next((f for f in by_name(d, folder, "pc-editor.md")
                                 if f.get("md5Checksum") != old["md5Checksum"]), None), "the edit", 900)
    if new:
        rep.add("editor", {"same_id": new["id"] == old["id"], "old_id_state": state(d, old["id"])})


if __name__ == "__main__":
    commands = {"login": login, "run": run, "editor": editor}
    if len(sys.argv) != 2 or sys.argv[1] not in commands:
        raise SystemExit(__doc__)
    commands[sys.argv[1]]()
