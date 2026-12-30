"""E2: how does the real Drive behave? Changes only the folder notes-sync-test/e2.

  python3 e2.py login    sign in with drive access
  python3 e2.py run      all automatic checks
  python3 e2.py editor   wait until you edit pc-editor.md in your editor
"""
import os
import secrets
import sys
import time
from pathlib import Path

from gdrive import FOLDER, LOCAL_ROOT, SCOPE_FULL, WAIT, ApiError, Drive, Report, attempt, md5, wait_for

LOCAL = LOCAL_ROOT / "e2"

# Files count as settled when nothing about them has changed for so many seconds.
SETTLE = float(os.environ.get("NOTES_SETTLE", 60))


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


def local_md5(name):
    """MD5 of a file on the computer, or None if it is missing or being replaced right now."""
    try:
        return md5((LOCAL / name).read_bytes())
    except OSError:
        return None


def one_synced(drive, folder, name):
    """The only file with this name once it is the same on the computer and in Drive, otherwise the problem."""
    if not (LOCAL / name).is_file():
        return None, f"{name} is not on the computer, check skipped. Run prepare.py before the next run"
    problem = []

    def look():
        found = by_name(drive, folder, name)
        if len(found) == 1 and found[0].get("md5Checksum") and found[0]["md5Checksum"] == local_md5(name):
            return found[0]
        problem[:] = [f"files named {name} in Drive: {len(found)}, check skipped" if len(found) != 1 else
                      f"{name} on the computer and in Drive differ, check skipped"]
        return None

    f = wait_for(look, f"{name} to be the same on the computer and in Drive")
    return (f, None) if f else (None, problem[0])


def left_folder(drive, folder, fid):
    """Waits until the file is no longer listed. False on timeout."""
    return bool(wait_for(lambda: None if fid in {f["id"] for f in drive.children(folder)} else True,
                         "a file to leave the folder in Drive"))


def id_change(drive, folder, old, new):
    """Did the ID survive? A replaced file may leave the folder later than the new one arrives."""
    if new == old:
        return {"same_id": True, "old_id_state": state(drive, old)}
    left = left_folder(drive, folder, old)
    return {"same_id": False, "old_id_left_folder": left, "old_id_state": state(drive, old)}


def saved_from_pc(drive, folder, name, save, data):
    """Saves a file on the computer using save() and checks what happened to its ID."""
    before, problem = one_synced(drive, folder, name)
    if problem:
        return problem
    data += secrets.token_hex(8).encode() + b"\n"   # a repeated run must not mistake the old text for the new one
    save(LOCAL / name, data)
    new = wait_for(lambda: next((f for f in by_name(drive, folder, name) if f.get("md5Checksum") == md5(data)), None),
                   f"{name} in Drive")
    if new is None:
        return "the change did not reach Drive"
    return id_change(drive, folder, before["id"], new["id"])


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


def fields(d, folder, rep):
    print("\n1. Fields of files not uploaded by an app")
    rep.add("fields", {f["name"]: {"mimeType": f["mimeType"], "md5": "md5Checksum" in f,
                                   "headRevisionId": "headRevisionId" in f}
                       for f in d.children(folder) + by_name(d, d.find_test_folder("e1"), "web-1.md")
                       if f["mimeType"] != FOLDER})
    crlf = by_name(d, folder, "pc-crlf.txt")
    if crlf and (LOCAL / "pc-crlf.txt").exists():
        rep.add("bytes_unchanged_crlf", d.download(crlf[0]["id"]) == (LOCAL / "pc-crlf.txt").read_bytes())


def edits_on_pc(d, folder, rep):
    print("\n2. Does the ID survive an edit on the computer?")
    rep.add("pc_in_place", saved_from_pc(d, folder, "pc-inplace.md", in_place, b"# edited in place\n"))
    rep.add("pc_rename_over", saved_from_pc(d, folder, "pc-rename-over.md", rename_over, b"# renamed over\n"))
    rep.add("pc_recreate", saved_from_pc(d, folder, "pc-recreate.md", recreate, b"# recreated\n"))


def deleted_on_pc(d, folder, rep):
    print("\n3. What does a lookup by ID show when the file is not in the folder?")
    gone, problem = one_synced(d, folder, "pc-delete.md")
    if gone:
        (LOCAL / "pc-delete.md").unlink()
        if not left_folder(d, folder, gone["id"]):
            problem = "the deletion did not reach Drive"
    rep.add("deleted_on_pc", problem or state(d, gone["id"]))


def missing_by_api(d, folder, rep):
    f = d.create(folder, "api-trash.md", b"trash\n")
    d.patch(f["id"], {"trashed": True})
    rep.add("trashed_by_api", state(d, f["id"]))
    rep.add("trashed_is_listed", not left_folder(d, folder, f["id"]))
    sub = d.create(folder, "moved", mime=FOLDER)
    d.allow(sub["id"])
    f = d.create(folder, "api-move.md", b"move\n")
    moved = d.move(f["id"], folder, sub["id"])
    rep.add("moved", {"parents_is_new_folder": moved.get("parents") == [sub["id"]], "state": state(d, f["id"])})
    f = d.create(folder, "api-delete.md", b"delete\n")
    d.delete_own(f["id"])
    rep.add("deleted_forever", state(d, f["id"]))


def trashed_parent(d, folder, rep):
    sub = d.create(folder, "trashed-parent", mime=FOLDER)
    d.allow(sub["id"])
    f = d.create(sub["id"], "api-in-trashed-folder.md", b"in a trashed folder\n")
    d.patch(sub["id"], {"trashed": True})
    wait_for(lambda: True if d.get(f["id"]).get("trashed") else None, "the trashed folder to affect its file")
    rep.add("parent_trashed", {"file": state(d, f["id"]), "folder": state(d, sub["id"])})


def revisions(d, folder, rep):
    print("\n4. Revision history and a foreign edit inside the window")
    texts = [b"base\n", b"foreign edit\n", b"our edit\n"]
    f = d.create(folder, "api-revisions.md", texts[0])
    heads = [f["headRevisionId"]] + [d.upload(f["id"], t)["headRevisionId"] for t in texts[1:]]
    revs = d.revisions(f["id"])
    rep.add("revisions", {"heads_differ": len(set(heads)) == 3, "listed_in_order": [r["id"] for r in revs] == heads,
                          "have_md5": bool(revs) and all(r.get("md5Checksum") for r in revs)})
    foreign = heads[1]
    result = {"without_keep": attempt(lambda: d.download_revision(f["id"], foreign)),
              "set_keep": attempt(lambda: d.keep_revision(f["id"], foreign, True))}
    try:
        result["text_recovered"] = d.download_revision(f["id"], foreign) == texts[1]
    except ApiError as e:
        result["text_recovered"] = f"{e.status} {e.reason}"
    result["unset_keep"] = attempt(lambda: d.keep_revision(f["id"], foreign, False))
    rep.add("foreign_revision", result)


def same_id(d, folder, rep):
    print("\n5. Creating twice with the same ID")
    fid, name = d.new_id(), f"api-same-id-{secrets.token_hex(4)}.md"
    first = attempt(lambda: d.create(folder, name, b"first\n", fid))
    second = attempt(lambda: d.create(folder, name, b"second\n", fid))
    found = wait_for(lambda: by_name(d, folder, name) or None, f"{name} in the listing") or []
    rep.add("same_id", {"first": first, "second": second, "files": len(found),
                        "text_is_first": d.download(fid) == b"first\n"})


def stale_save(d, folder, name, wait_for_download):
    """The file changes in Drive, then the computer saves a text that is based on the old version."""
    f, problem = one_synced(d, folder, name)
    if problem:
        return problem
    run_id = secrets.token_hex(8)
    in_drive, on_pc = f"# changed in Drive {run_id}\n".encode(), f"# saved on the computer {run_id}\n".encode()
    labels = {f["md5Checksum"]: "old text", md5(in_drive): "Drive text", md5(on_pc): "computer text", None: "none"}

    def label(checksum):
        return labels.get(checksum, "another text")

    def related(file_name, checksum):
        """A conflict copy may have any name, so it is recognized by the name or by the text."""
        return Path(name).stem in file_name or checksum in (md5(in_drive), md5(on_pc))

    def history(fid):
        try:
            return [label(r.get("md5Checksum")) for r in d.revisions(fid)]
        except ApiError as e:
            if e.status not in (403, 404):
                raise
            return f"{e.status} {e.reason}"

    def look():
        """What there is now, in Drive and on the computer."""
        files = [x for x in d.children(folder) if related(x["name"], x.get("md5Checksum"))]
        local = {p.name: local_md5(p.name) for p in LOCAL.iterdir() if p.is_file()}
        return {"drive": [{"name": x["name"], "same_id": x["id"] == f["id"], "head": label(x.get("md5Checksum")),
                           "revisions": history(x["id"])} for x in files],
                "computer": {n: label(m) for n, m in sorted(local.items()) if related(n, m)},
                "old_id_state": state(d, f["id"]), "old_id_revisions": history(f["id"])}

    d.upload(f["id"], in_drive)
    if wait_for_download and not wait_for(lambda: True if local_md5(name) == md5(in_drive) else None,
                                          f"the Drive text of {name} on the computer"):
        return "the change made in Drive did not reach the computer, check stopped"
    before = label(local_md5(name))
    in_place(LOCAL / name, on_pc)

    def uploaded():
        return True if "computer text" in str(look()["drive"]) else None

    reached = bool(wait_for(uploaded, f"the computer text of {name} in Drive"))
    seen = {}

    def steady():
        now = look()
        if now != seen.get("value"):
            seen.update(value=now, since=time.monotonic())
        return True if time.monotonic() - seen["since"] >= SETTLE else None

    settled = bool(wait_for(steady, f"{name} to settle", max(3 * SETTLE, WAIT)))
    now = seen["value"]
    original = [x for x in now["drive"] if x["name"] == name]
    known = [now["old_id_revisions"], *(x["revisions"] for x in now["drive"])]
    kept = any("Drive text" in r for r in known)
    if not kept and any(isinstance(r, str) for r in known):
        kept = "unknown"   # some revision list could not be read
    return {"computer_had_before_saving": before, "computer_text_reached_drive": reached, "settled": settled,
            "same_id": any(x["same_id"] for x in original),
            "head": [x["head"] for x in original],
            "copies_in_drive": {x["name"]: x["head"] for x in now["drive"] if x not in original},
            "copies_on_computer": {n: t for n, t in now["computer"].items() if n != name},
            "drive_text_in_revisions": kept, **now}


def stale_edits(d, folder, rep):
    print("\n6. The computer saves over a version that changed in Drive in the meantime")
    rep.add("stale_after_download", stale_save(d, folder, "pc-stale-seen.md", True))
    rep.add("stale_before_download", stale_save(d, folder, "pc-stale-unseen.md", False))


def run():
    with Report("e2") as rep:
        d = Drive("e2")
        folder = d.find_test_folder("e2")
        d.allow(folder)
        failed = []
        for check in (fields, edits_on_pc, deleted_on_pc, missing_by_api, trashed_parent, revisions, same_id,
                      stale_edits):
            try:
                check(d, folder, rep)
            except (ApiError, OSError, KeyError) as e:   # the other checks do not depend on this one
                failed.append(check.__name__)
                rep.add(f"failed_{check.__name__}", f"{type(e).__name__}: {e}")
        if failed:
            raise SystemExit(f"Checks that failed: {', '.join(failed)}")
        rep.add("complete", True)


def editor():
    with Report("e2-editor") as rep:
        d = Drive("e2")
        folder = d.find_test_folder("e2")
        old, problem = one_synced(d, folder, "pc-editor.md")
        if problem:
            raise SystemExit(problem)
        print("Edit and save notes-sync-test\\e2\\pc-editor.md in your editor. Waiting 15 minutes.", flush=True)
        new = wait_for(lambda: next((f for f in by_name(d, folder, "pc-editor.md")
                                     if f.get("md5Checksum") != old["md5Checksum"]), None), "the edit", 900)
        if new is None:
            raise SystemExit("No edit reached Drive")
        rep.add("editor", id_change(d, folder, old["id"], new["id"]))
        rep.add("complete", True)


if __name__ == "__main__":
    commands = {"login": login, "run": run, "editor": editor}
    if len(sys.argv) != 2 or sys.argv[1] not in commands:
        raise SystemExit(__doc__)
    commands[sys.argv[1]]()
