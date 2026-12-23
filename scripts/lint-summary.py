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

for level, lines in found.items():
    if lines:
        text = "\n".join([f"Lint: {len(lines)} {level}(s)"] + sorted(lines))
        text = text[:60000].replace("%", "%25").replace("\r", "").replace("\n", "%0A")
        print(f"::{level}::{text}")
