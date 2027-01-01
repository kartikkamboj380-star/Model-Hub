#!/bin/bash
# Local test harness: compiles the pure-Kotlin app modules + tests with kotlinc
# (JUnit stubs + org.json shim) and runs them via the reflection runner.
# Mirrors the Gradle unit-test suite; used when the sandbox has no Gradle/SDK.
set -e
REPO=${REPO:-/home/user/Model-Hub}
HERE=$(cd "$(dirname "$0")" && pwd)
JAVA_BIN=$(python3 -c 'import jdk4py; print(jdk4py.JAVA.parent)' 2>/dev/null || echo "")
if [ -z "$JAVA_BIN" ]; then echo "jdk4py missing: pip3 install --user --break-system-packages jdk4py"; exit 1; fi
export PATH="$JAVA_BIN:$PATH"
KOTLINC=${KOTLINC:-$HOME/tools/kc/node_modules/kotlin-compiler/bin/kotlinc}
OUT=$HERE/out
rm -rf "$OUT"; mkdir -p "$OUT"

# Pure-Kotlin app sources (no Android imports).
SOURCES="
$REPO/app/src/main/java/com/modelhub/app/core
$REPO/app/src/main/java/com/modelhub/app/data/hf/HfModels.kt
$REPO/app/src/main/java/com/modelhub/app/data/download/DownloadRecord.kt
$REPO/app/src/main/java/com/modelhub/app/data/download/DownloadVerification.kt
$REPO/app/src/main/java/com/modelhub/app/data/chat/ConversationStore.kt
$REPO/app/src/main/java/com/modelhub/app/data/speed/SpeedTest.kt
"
SRC=""
for s in $SOURCES; do SRC="$SRC $s"; done
TESTS=$(find $REPO/app/src/test/java -name '*.kt' ! -name '*MockServerTest.kt')
STUBS=$(find $HERE/stub -name '*.kt')

"$KOTLINC" -nowarn -d "$OUT" $SRC $TESTS $STUBS 2>&1 | grep -v "^warning" | head -40

CLASSES=$(cd $REPO && find app/src/test/java -name '*Test.kt' ! -name '*MockServerTest.kt' | sed 's|app/src/test/java/||; s|\.kt$||; s|/|.|g')
$JAVA_BIN/java -cp "$OUT:$REPO/app/src/test/resources:$HOME/tools/kc/node_modules/kotlin-compiler/lib/kotlin-stdlib.jar" runner.RunTestsKt $CLASSES
