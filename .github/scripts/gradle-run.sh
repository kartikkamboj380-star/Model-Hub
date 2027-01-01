#!/usr/bin/env bash
# Runs Gradle, echoes full output, and re-emits the first errors as GitHub
# workflow annotations (::error::) so failures are visible in the check-run
# annotations API without downloading the raw job log.
# Usage: gradle-run.sh <task> [more gradle args...]
set +e
LOG="$(mktemp)"
./gradlew "$@" -Pkotlin.compiler.execution.strategy=in-process --stacktrace > "$LOG" 2>&1
code=$?
cat "$LOG"
python3 - "$LOG" <<'PY'
import glob, re, sys, xml.etree.ElementTree as ET

log = sys.argv[1]
lines = open(log, errors="ignore").read().splitlines()
emitted = 0

def emit_raw(s):
    global emitted
    if emitted < 40:
        print(f"::error::{s.strip()[:400]}")
        emitted += 1

def clean_file(f):
    f = f.strip()
    if f.startswith("file://"):
        f = f[len("file://"):]
    if "/app/src/" in f:
        f = "app/src/" + f.split("/app/src/", 1)[1]
    return f

# A) Raw Kotlin compiler lines, any format ("e: ...").
for line in lines:
    if emitted >= 40:
        break
    if line.strip().startswith("e:"):
        emit_raw(line)

# B) Structured errors with repo-relative file/line/col.
pat = re.compile(r"(\S.*?\.kt):(\d+):(\d+):?[ ]*(.*)")
for line in lines:
    if emitted >= 40:
        break
    m = pat.search(line)
    if m and "e:" in line[:10]:
        f, l, c, msg = m.groups()
        print(f"::error file={clean_file(f)},line={l},col={c}::{msg[:400]}")
        emitted += 1

# C) Raw compiler-ish lines by keyword.
if emitted == 0:
    needles = ("Unresolved reference", "Type mismatch", "Cannot infer",
               "Overload resolution ambiguity", "Syntax error", "error:",
               "No value passed", "Expecting")
    for line in lines:
        if emitted >= 40:
            break
        if any(n in line for n in needles):
            emit_raw(line)

# D) Exception causes.
if emitted == 0:
    for line in lines:
        if emitted >= 40:
            break
        if "Caused by:" in line:
            emit_raw(line)

# E) Lines just before the Gradle failure summary (compiler output lives there).
if emitted == 0:
    idx = next((i for i, l in enumerate(lines) if "What went wrong" in l or l.startswith("FAILURE:")), len(lines))
    for line in lines[max(0, idx - 30):idx]:
        if line.strip():
            emit_raw(line)

# F) JUnit test failures from XML reports.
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
