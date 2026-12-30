"""Creates test files through Google Drive for Windows. Real notes are neither read nor changed."""
from gdrive import LOCAL_ROOT

FILES = {
    "e1": ["pc-1.md", "pc-2.txt", "pc-replace.md", "pc-trash.md"],
    "e2": ["pc-lf.md", "pc-crlf.txt", "pc-inplace.md", "pc-rename-over.md", "pc-recreate.md",
           "pc-delete.md", "pc-editor.md", "pc-stale-seen.md", "pc-stale-unseen.md"],
}


def main():
    if not LOCAL_ROOT.parent.is_dir():
        raise SystemExit(f"Google Drive folder not found: {LOCAL_ROOT.parent}")
    for sub, names in FILES.items():
        folder = LOCAL_ROOT / sub
        folder.mkdir(parents=True, exist_ok=True)
        for name in names:
            path = folder / name
            if path.exists():
                print(f"already exists: {sub}/{name}")
                continue
            eol = "\r\n" if name == "pc-crlf.txt" else "\n"
            # The text is non-ASCII on purpose.
            path.write_bytes(eol.join([f"# {name}", "Тестовый файл, исходный текст.", ""]).encode())
            print(f"created: {sub}/{name}")


if __name__ == "__main__":
    main()
