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

def clean_file(f):
    f = f.strip()
    if f.startswith("file://"):
        f = f[len("file://"):]
    return f

# 1) Kotlin compiler errors, e.g. "e: /path/File.kt:12:34: message"
#    or "e: file:///path/File.kt:12:34: message" (worker mode).
#    Emitted both with file= (when the path is repo-relative) and as raw
#    lines, because absolute file= paths are rejected by GitHub.
pat = re.compile(r"(\S.*?\.kt):(\d+):(\d+):\s*(.*)")
for line in lines:
    if emitted >= 40:
        break
    m = pat.search(line)
    if m and ("e:" in line[:8] or "error" in line.lower()):
        f, l, c, msg = m.groups()
        cf = clean_file(f)
        if cf.startswith("/"):
            cf = cf.split("/app/src/", 1)[-1]
            cf = "app/src/" + cf if not cf.startswith("app/src/") else cf
        print(f"::error file={cf},line={l},col={c}::{msg[:400]}")
        emitted += 1
        print(f"::error::{line.strip()[:400]}")
        emitted += 1

# 2) Any line that looks like a Kotlin source location.
if emitted == 0:
    for line in lines:
        if emitted >= 40:
            break
        m = pat.search(line)
        if m:
            f, l, c, msg = m.groups()
            print(f"::error file={clean_file(f)},line={l},col={c}::{msg[:400]}")
            emitted += 1

# 3) Raw compiler-ish lines.
if emitted == 0:
    needles = ("Unresolved reference", "Type mismatch", "Cannot infer",
               "Overload resolution ambiguity", "error:", "No value passed")
    for line in lines:
        if emitted >= 40:
            break
        if any(n in line for n in needles):
            print(f"::error::{line.strip()[:400]}")
            emitted += 1

# 4) Gradle failure summary + exception causes.
if emitted == 0:
    for line in lines:
        if emitted >= 40:
            break
        if "Caused by:" in line:
            print(f"::error::{line.strip()[:400]}")
            emitted += 1
if emitted == 0:
    for i, line in enumerate(lines):
        if "What went wrong" in line or line.startswith("FAILURE:"):
            for extra in lines[i:i + 30]:
                msg = extra.strip()
                if msg:
                    print(f"::error::{msg[:400]}")
            break

# 5) JUnit test failures from XML reports.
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
