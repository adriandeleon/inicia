#!/usr/bin/env python3
"""The ids of catalog apps a change adds, or changes in a way an install would show: their
installers (address, hash, signer, arguments, run-as), detection, version or requirements.
  tools/changed-apps.py <base commit>
prints them space-separated, for CI to really install them on Windows before they're merged."""
import json
import subprocess
import sys
from pathlib import Path

CATALOG = "src/main/resources/dev/inicia/catalog.json"
INSTALLS = ("version", "installers", "detect", "requires", "updatesWhileRunning")


def apps(text):
    return {a["id"]: {k: a.get(k) for k in INSTALLS} for a in json.loads(text)["apps"]}


def main():
    base = sys.argv[1] if len(sys.argv) > 1 else ""
    root = Path(__file__).resolve().parent.parent
    now = apps((root / CATALOG).read_text(encoding="utf-8"))
    try:
        before = apps(subprocess.run(["git", "show", f"{base}:{CATALOG}"], cwd=root, check=True,
                                     capture_output=True, text=True).stdout) if base.strip("0") else {}
    except subprocess.CalledProcessError:
        before = {}
    print(" ".join(i for i, a in now.items() if before.get(i) != a))


if __name__ == "__main__":
    main()
