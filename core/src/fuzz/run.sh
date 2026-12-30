#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
mkdir -p build/jazzer/corpus
cd build/jazzer

for artifact in jazzer jazzer-api; do
  if [[ ! -f "$artifact.jar" ]]; then
    curl -fsSL --retry 3 --remove-on-error "https://maven-central.storage-download.googleapis.com/maven2/com/code-intelligence/$artifact/0.30.0/$artifact-0.30.0.jar" -o "$artifact.jar"
  fi
done
sha256sum --check <<'HASHES'
8bdeac017bcd3d9473c9772fac62111c4df830188571def1d001a1b743a62b2f  jazzer.jar
d36a725cfedcb7f3590206866cc2836f84d12afccf7c98912f5c720e4d2208d7  jazzer-api.jar
HASHES

classpath="../classes/java/main:../private-gson/gson-stream.jar:jazzer-api.jar"
"$JAVA_HOME/bin/javac" -cp "$classpath" -d . ../../src/fuzz/CbbgConfigFuzzer.java
"$JAVA_HOME/bin/java" -Xmx256m -Djava.io.tmpdir="$PWD" -cp ".:$classpath:jazzer.jar" com.code_intelligence.jazzer.Jazzer \
  --target_class=com.qb20nh.cbbg.config.CbbgConfigFuzzer \
  '--instrumentation_includes=com.qb20nh.cbbg.config.CbbgConfig*:com.qb20nh.cbbg.internal.gson.**' \
  -runs=1000 -max_len=4096 corpus ../../src/fuzz/seeds
