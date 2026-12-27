#!/usr/bin/env python3
"""Checks what compiling won't catch: app/src components missing from the manifest (they crash only
when started) and app/ source directories nothing builds. Also checks links in the behaviour
checklist. Exits 1, listing problems."""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
APP = ROOT / "app"
problems = []

built = set()
for script in (ROOT / "gradle").glob("*/build.gradle.kts"):
    built |= {d.split("/")[0] for d in re.findall(r'app\.resolve\("([^"]+)"\)', script.read_text())}
for d in sorted(APP.iterdir()):
    if d.is_dir() and d.name not in built and any(d.rglob("*.kt")):
        problems.append(f"app/{d.name} has Kotlin sources nothing builds")

declared = set(re.findall(r'<(?:activity|service|receiver|provider)\s[^>]*?android:name="[^"]*?\.?(\w+)"',
                          (APP / "AndroidManifest.xml").read_text(), re.S))
for source in sorted((APP / "src").rglob("*.kt")):
    for component in re.findall(r"^class (\w+)\s*:\s*\w*(?:Activity|Service|Receiver|Provider)\(",
                                source.read_text(), re.M):
        if component not in declared:
            problems.append(f"{component} (app/src) isn't in the manifest")

checklist = ROOT.parent / "docs/android-behaviour.md"
text = checklist.read_text()
links = dict(re.findall(r"^\[(\w+Test)\]: (\S+)$", text, re.M))
tests = {
    path.stem: path
    for suite in ("unit-test", "android-test", "scenarios")
    for path in (APP / suite).rglob("*Test.kt")
    if "@Test" in path.read_text()
}
for item in re.findall(r"^- \[x\] (.*(?:\n  .*)*)", text, re.M):
    names = re.findall(r"\[(\w+Test)\]", item)
    if not names:
        problems.append(f"No test linked for {item.splitlines()[0]}")
    for name in names:
        if tests.get(name) != (checklist.parent / links.get(name, "")).resolve():
            problems.append(f"Broken test link in {checklist.name}: {name}")

for problem in problems:
    print(problem, file=sys.stderr)
sys.exit(1 if problems else 0)
