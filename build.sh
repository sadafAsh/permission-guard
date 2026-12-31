#!/usr/bin/env bash
# Builds permission-guard.jar and runs the tests. Needs JDK 25; works in Git Bash on Windows too.
set -euo pipefail
cd "$(dirname "$0")"

case "$(uname -s)" in
    MINGW* | MSYS* | CYGWIN*) separator=';' ;;
    *) separator=':' ;;
esac

rm -rf out permission-guard.jar
find src -name '*.java' > sources.tmp
find test -name '*.java' > tests.tmp
trap 'rm -f sources.tmp tests.tmp' EXIT

javac --release 25 -encoding UTF-8 -d out/main @sources.tmp
jar --create --file permission-guard.jar --manifest manifest.txt -C out/main .
javac --release 25 -encoding UTF-8 -cp permission-guard.jar -d out/test @tests.tmp

classpath="permission-guard.jar${separator}out/test"
java -cp "$classpath" permissionguard.StaticTest
java "-javaagent:permission-guard.jar=fixture.runtime;database=fixture.driver" -cp "$classpath" \
    permissionguard.RuntimeTest
touch out/app-test.txt
java "-javaagent:permission-guard.jar=fixture.application;database=fixture.driver" -cp "$classpath" \
    fixture.application.App out/app-test.txt
