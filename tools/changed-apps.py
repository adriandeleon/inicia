#!/usr/bin/env python3
"""The ids of catalog apps a change adds, or changes in a way an install would show: their
installers (address, hash, signer, arguments, run-as), detection, version or requirements.
  tools/changed-apps.py [<base commit>]
prints them space-separated, for CI to really install them on Windows before they're merged.

With no base (or a push's all-zeros one: a run started by hand, a branch's first push) it
compares with where this branch left origin/main, or on main itself with the commit before. A
base it can't read is an error, not "every app changed": that would quietly install the whole
catalog, or with a typo'd base, hide what really changed."""
import json
import subprocess
import sys
from pathlib import Path

CATALOG = "src/main/resources/dev/inicia/catalog.json"
INSTALLS = ("version", "installers", "detect", "requires", "updatesWhileRunning")
ROOT = Path(__file__).resolve().parent.parent


def apps(text):
    return {a["id"]: {k: a.get(k) for k in INSTALLS} for a in json.loads(text)["apps"]}


def git(*args):
    r = subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True, encoding="utf-8")
    return r.stdout.strip() if r.returncode == 0 else None


def default_base():
    """Where this branch left main; on main (or a branch still at main's tip), the commit before
    HEAD. None only for a repository's very first commit, which really does add every app."""
    head = git("rev-parse", "HEAD")
    fork = git("merge-base", "HEAD", "origin/main")
    if fork and fork != head:
        return fork
    parent = git("rev-parse", "--verify", "-q", "HEAD^")
    if parent:
        return parent
    if git("rev-parse", "--is-shallow-repository") != "false":
        sys.exit("changed-apps.py: no base commit and a shallow clone: check out with fetch-depth: 0")
    if fork is None and git("rev-parse", "--verify", "-q", "origin/main") is not None:
        sys.exit("changed-apps.py: this branch shares no history with origin/main")
    return None


def main():
    base = sys.argv[1].strip() if len(sys.argv) > 1 else ""
    now = apps((ROOT / CATALOG).read_text(encoding="utf-8"))
    if not base.strip("0"):
        base = default_base()
        print(f"changed-apps.py: comparing with {base or 'nothing (the first commit)'}", file=sys.stderr)
    if base is None:
        before = {}
    else:
        r = subprocess.run(["git", "show", f"{base}:{CATALOG}"], cwd=ROOT, capture_output=True, text=True, encoding="utf-8")
        if r.returncode:
            # a base without the catalog file yet is fine: every app is new then
            missing = "does not exist" in r.stderr or "but not in" in r.stderr
            if missing and git("cat-file", "-e", f"{base}^{{commit}}") is not None:
                before = {}
            else:
                sys.exit(f"changed-apps.py: can't read {CATALOG} at {base}: {r.stderr.strip()}")
        else:
            before = apps(r.stdout)
    print(" ".join(i for i, a in now.items() if before.get(i) != a))


if __name__ == "__main__":
    main()
