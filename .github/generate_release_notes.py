#!/usr/bin/env python3
import os, re
VERSION = os.environ.get("VERSION_NAME", "unknown")
changes = ""
try:
    text = open("CHANGELOG.md", encoding="utf-8").read()
    m = re.search(rf"^## v{re.escape(VERSION)}\s*\n(.*?)(?=^## v|\Z)", text, re.M | re.S)
    if m:
        changes = m.group(1).strip()
except FileNotFoundError:
    pass
content = f"### Что изменилось в v{VERSION}\n\n{changes}\n" if changes else f"### Bookstore2 v{VERSION}\n"
with open("release_notes.md", "w", encoding="utf-8") as f:
    f.write(content)
print(f"Release notes written (v{VERSION})")
