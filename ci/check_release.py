#!/usr/bin/env python3
"""Checks that a published release has the right APK: signed with the key from the README, with the version of the tag.

    gh release download v0.3.2 --dir downloaded
    gh release view v0.3.2 --json body --jq .body > notes.md
    ci/check_release.py v0.3.2 downloaded --notes notes.md
"""

import argparse
import hashlib
import re
import sys
from pathlib import Path

from apk import Apk
from check_apk import APP_IDS

DIGEST = re.compile(r"\b[0-9a-f]{64}\b")


def problems(tag, folder, readme, notes):
    """[notes] is the description of the release on GitHub."""
    files = sorted(path.name for path in folder.iterdir())
    version = tag.removeprefix("v")
    expected = f"notes-{version}.apk"
    if files != [expected]:
        return [f"The release must have exactly the file {expected}, but it has {files}"]
    published = DIGEST.findall(readme)
    if len(published) != 1:
        return [f"The README must have exactly one SHA-256 digest, the one of the certificate, but it has {published}"]
    apk = Apk(folder / expected)
    found = []
    for what, right, actual in (
        ("Certificate", published, apk.certificate_digests()),
        ("App ID", APP_IDS["public"], apk.app_id),
        ("Version", version, apk.version_name),
    ):
        if right != actual:
            found.append(f"{what}: expected {right}, but it is {actual}")
    checksum = hashlib.sha256(apk.path.read_bytes()).hexdigest()
    if checksum not in DIGEST.findall(notes):
        found.append(f"The description of the release does not have the checksum of the file, {checksum}")
    return found


def main():
    parser = argparse.ArgumentParser(description="Checks the APK of a published release.")
    parser.add_argument("tag")
    parser.add_argument("folder", type=Path, help="with the downloaded files of the release and nothing else")
    parser.add_argument("--notes", type=Path, required=True, help="the description of the release")
    parser.add_argument("--readme", type=Path, default=Path(__file__).parent.parent / "README.md")
    arguments = parser.parse_args()
    found = problems(arguments.tag, arguments.folder, arguments.readme.read_text(), arguments.notes.read_text())
    for problem in found:
        print(f"- {problem}")
    if found:
        sys.exit(1)
    print(f"{arguments.tag} is as expected.")


if __name__ == "__main__":
    main()
