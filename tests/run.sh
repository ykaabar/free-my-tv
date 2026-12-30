#!/usr/bin/env bash
# After ./build.sh. The parsing tests, then the calls newer than the oldest Android the app installs on (minSdk 25).
# Android's own classes are empty shells off a TV, so org.json comes from its library (tests only, never in the app).
set -euo pipefail
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:?set ANDROID_HOME}"
BIN="${JAVA_HOME:+$JAVA_HOME/bin/}"
SEP=:; case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) SEP=';';; esac
AJ="$(ls -d "$SDK"/platforms/android-*/android.jar | sort -V | tail -1)"
"${PYTHON:-python3}" tests/test_tools.py

mkdir -p out/tests
[ -f out/json.jar ] || curl -sSfL -o out/json.jar https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar
"${BIN}javac" -nowarn -encoding UTF-8 -cp "out/classes$SEP$AJ" -d out/tests tests/io/freemytv/*.java
"${BIN}java" -cp "out/tests${SEP}out/classes${SEP}out/json.jar$SEP$AJ" io.freemytv.ParsingTest

# Each call missing from Android 7.1 must be guarded by SDK_INT or a try/catch, then listed in tests/newer-apis.txt.
OLD="$SDK/platforms/android-25/android.jar"
[ -f "$OLD" ] || { echo "platforms;android-25 isn't installed: newer calls not checked"; exit 0; }
{ "${BIN}javac" -nowarn -Xlint:-options -source 8 -target 8 -Xmaxerrs 9999 -XDrawDiagnostics -XDshould-stop.ifError=FLOW \
  -bootclasspath "$OLD" -encoding UTF-8 -d out/tests $(find app/src out/gen -name '*.java') 2>&1 || true; } \
  | tr -d '\r' | { grep compiler.err || true; } | sed -E 's/^([A-Za-z]+\.java):[0-9]+:[0-9]+: compiler\.err\./\1 /' | sort -u > out/newer-apis.txt
diff --strip-trailing-cr tests/newer-apis.txt out/newer-apis.txt || {
  echo "The calls newer than Android 7.1 changed (> new, < gone). Guard the new ones, then: cp out/newer-apis.txt tests/"; exit 1; }
echo "newer calls: ok"
