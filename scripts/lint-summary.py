#!/usr/bin/env python3
"""Prints the lint results as GitHub annotations: one with the errors, one with the warnings."""
import os
import sys
import xml.etree.ElementTree as ET

report = sys.argv[1] if len(sys.argv) > 1 else "app/build/reports/lint-results-debug.xml"
if not os.path.exists(report):
    print("::warning::No lint report was written")
    sys.exit(0)

found = {"error": [], "warning": []}
for issue in ET.parse(report).getroot().iter("issue"):
    place = issue.find("location")
    path = os.path.relpath(place.get("file")) if place is not None else "?"
    line = place.get("line", "") if place is not None else ""
    level = "error" if issue.get("severity") in ("Error", "Fatal") else "warning"
    found[level].append(f"{issue.get('id')} {path}:{line} {issue.get('message')}")

# GitHub cuts a message at about 4 KB, so the list goes out in parts and matters of style are only counted.
STYLE = ("HardcodedText", "SetTextI18n", "GradleDependency", "Autofill", "ContentDescription",
         "UnusedResources", "Overdraw", "RtlHardcoded", "SmallSp", "NewerVersionAvailable")
for level, lines in found.items():
    if not lines:
        continue
    kinds = {}
    for line in lines:
        kinds[line.split()[0]] = kinds.get(line.split()[0], 0) + 1
    counted = ", ".join(f"{name} {count}" for name, count in sorted(kinds.items(), key=lambda kind: -kind[1]))
    parts = [f"Lint: {len(lines)} {level}(s): {counted}"]
    for line in sorted(lines):
        if level == "warning" and line.startswith(STYLE):
            continue
        line = line[:300]
        if len(parts[-1]) + len(line) > 3500:
            parts.append("Lint, continued")
        parts[-1] += "\n" + line
    for part in parts[:9]:
        print(f"::{level}::" + part.replace("%", "%25").replace("\r", "").replace("\n", "%0A"))
