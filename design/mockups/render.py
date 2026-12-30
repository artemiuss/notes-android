#!/usr/bin/env python3
"""Render the design mockups to PNG files in docs/images/.

Run:  python3 design/mockups/render.py            all images
      python3 design/mockups/render.py sync       only the named ones

Needs Linux, Python 3, Chromium and the DejaVu Sans Mono font (editor text), no
other packages and no network. The browser is /snap/bin/chromium unless the
CHROMIUM variable names another Linux build of Chromium. It runs with
its own temporary profile, which is created next to this script (the snap
version cannot use /tmp or hidden folders) and removed at the end.
"""
import os
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
OUT = HERE.parents[1] / "docs" / "images"
CHROMIUM = os.environ.get("CHROMIUM", "/snap/bin/chromium")

# page name: (image name, width and height in CSS px, scale)
PAGES = {
    "overview": ("overview.png", 1200, 712, 1.75),
    "note-list": ("mockup-note-list.png", 448, 951, 2),
    "editor": ("mockup-editor.png", 448, 951, 2),
    "sync": ("mockup-sync.png", 448, 951, 2),
    "conflict": ("mockup-conflict.png", 448, 951, 2),
    "trash": ("mockup-trash.png", 448, 951, 2),
}


def main() -> None:
    names = sys.argv[1:] or list(PAGES)
    unknown = [name for name in names if name not in PAGES]
    if unknown:
        sys.exit(f"Unknown page: {', '.join(unknown)}. Known: {', '.join(PAGES)}")

    OUT.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="render-profile-", dir=HERE, ignore_cleanup_errors=True) as profile:
        for name in names:
            image, width, height, scale = PAGES[name]
            target = OUT / image
            target.unlink(missing_ok=True)
            subprocess.run(
                [
                    CHROMIUM,
                    "--headless=new",
                    f"--user-data-dir={profile}",
                    "--no-first-run",
                    "--disable-gpu",
                    "--hide-scrollbars",
                    "--default-background-color=00000000",
                    f"--force-device-scale-factor={scale}",
                    f"--window-size={width},{height}",
                    f"--screenshot={target}",
                    (HERE / f"{name}.html").as_uri(),
                ],
                check=True,
                timeout=120,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
            if not target.exists():
                sys.exit(f"{CHROMIUM} did not write {target}")
            print(f"{target.relative_to(HERE.parents[1])}  {width * scale:.0f}x{height * scale:.0f}  {target.stat().st_size / 1024:.0f} KB")


if __name__ == "__main__":
    main()
