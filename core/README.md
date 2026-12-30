# Shared Java 8 core

This module provides configuration, noise-request coordination, format fallback rules and
cache validation. Calculations come from `libraries/utilities` through its public API.
The core can be built and tested independently of Minecraft, loaders
and graphics libraries. Compilation and standalone tests use a private, relocated
Gson 2.8.9 streaming API. Fabric release jars bundle the parser and core classes;
sources ship in a separate jar. Compatibility tests use reference Gson 2.8.9;
`-PtestGsonVersion` selects another reference version.

The client adapter handles async scheduling, image decoding, graphics capability
checks and diagnostics. Each loader supplies filesystem paths and warning
callbacks. The core defines cache filenames and validates hashes. Call
`CbbgConfig.configure` before accessing settings.

From the repository root, use a JDK supported by the Gradle wrapper:

```
./gradlew -p core build
./gradlew -p core test -PtestJava=8
./gradlew -p core test -PtestJava=17
./gradlew -p core test -PtestJava=21
./gradlew -p core test -PtestJava=25
```

Each requested test JDK must be installed and discoverable by Gradle. Production
and test classes use `--release 8`; the Gradle runtime itself need not be Java 8.
The decoded-pixel fixture was captured from the pre-extraction implementation
at `a94136594fbedf70c4e3c461641274a808120d4d` on Java 21. Its SHA-256 covers
big-endian packed ABGR integers, independently of image encoders.

## Configuration fuzzing

After `./gradlew -p core classes`, run `JAVA_HOME=/path/to/jdk-17 bash core/src/fuzz/run.sh`
from the repository root. The Java 17 core CI job runs the same 1,000 Jazzer iterations.
The harness checks fallback defaults, normalized settings and save/reload equality
using temporary files and the private Gson codec. The runner verifies both Jazzer
JARs by SHA-256 and keeps generated inputs and crash reproductions in `core/build/jazzer/`.
