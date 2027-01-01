#!/usr/bin/env bash
# Runs Gradle, echoes full output, and re-emits the first errors as GitHub
# workflow annotations (::error::) so failures are visible in the check-run
# annotations API without downloading the raw job log.
# Usage: gradle-run.sh <task> [more gradle args...]
set +e
LOG="$(mktemp)"
./gradlew "$@" --stacktrace > "$LOG" 2>&1
code=$?
cat "$LOG"
python3 - "$LOG" <<'PY'
import glob, re, sys, xml.etree.ElementTree as ET

log = sys.argv[1]
lines = open(log, errors="ignore").read().splitlines()
emitted = 0

for line in lines:
    m = re.match(r"e:\s+(.+?):(\d+):(\d+):\s*(.*)", line)
    if m and emitted < 40:
        f, l, c, msg = m.groups()
        print(f"::error file={f},line={l},col={c}::{msg[:400]}")
        emitted += 1

if emitted == 0:
    for i, line in enumerate(lines):
        if "What went wrong" in line or line.startswith("FAILURE:"):
            for extra in lines[i:i + 10]:
                msg = extra.strip()
                if msg:
                    print(f"::error::{msg[:400]}")
            break

for path in glob.glob("**/test-results/**/*.xml", recursive=True):
    try:
        tree = ET.parse(path)
    except Exception:
        continue
    for tc in tree.getroot().iter("testcase"):
        for fail in list(tc.iter("failure")) + list(tc.iter("error")):
            msg = ((fail.get("message") or "") + " " + (fail.text or "")).replace("\n", " ")[:400]
            print(f"::error file={path}::{tc.get('classname')}.{tc.get('name')}: {msg}")
PY
exit $code
