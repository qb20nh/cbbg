# Compare release JARs across machines

Run **Rebuild candidate JARs** on the candidate revision in GitHub Actions.
This manual workflow produces reference files for Fabric 26.3, NeoForge 26.3
and Forge 1.12.2. It cannot publish a release. A green workflow alone does
not establish reproducibility.

Download each `rebuilt-<target>` artifact into its own directory. On another
Linux x86-64 machine, check out the exact commit in `rebuild.json` and set
`JAVA_HOME_8_X64` and `JAVA_HOME_25_X64` to the recorded Temurin JDK installations.
Use Python 3.11 or later. Pick a new output directory on a disk with enough space
for a full Gradle build. From the repository root, run this for each target.

```sh
target=26.3-fabric
python3 scripts/rebuild_jars.py "$target" "build/local-$target" \
  --reference "build/rebuilt-$target/rebuild.json"
```

Each build starts in a fresh checkout with the build cache disabled. The new
Gradle home contains only toolchain settings that select the two supplied JDKs
and disable automatic JDK discovery and downloads. The script uses the committed Gradle wrappers, dependency locks and
version properties. The report records the revision, commands, JDK versions
and SHA-256 of each final binary. Modern targets rebuild the standalone library
separately and check the exact bytes embedded in the mod. No signatures or
per-run provenance are compared.

Keep both reports and the original JARs. Compare the hashes with the actual
release candidate before signing off. If they differ, run `diffoscope` on the
two unmodified files and record the differing entries. A matching rebuild
does not replace installed-game acceptance or verification of published assets.
