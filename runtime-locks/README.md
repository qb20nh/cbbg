# Local runtime locks

## Fabric

These files record the launch classpath in order, inherited version profiles and
extracted native libraries for an installed runtime. Paths, including shared-library
symlinks, are relative to the runtime directory. Record mod jars, assets, Java
binaries and GPU/driver details separately; keep credentials out of these files.

Using the isolated environment with `minecraft-launcher-lib==8.0`, verify before
launching a packaged client:

```
python scripts/fabric_runtime_lock.py --runtime /path/to/runtime \
  --profile fabric-loader-0.19.5-26.3 \
  --lock runtime-locks/26.3-fabric-linux-x86_64.json --verify
```

The installer writes `cbbg-runtime-lock.json` and records its checksum in the
installation receipt. To record another runtime, omit `--verify` and supply a
new lock path. The command requires a new file. Review dependency changes before
replacing a committed lock.

The initial 26.3 Linux lock was captured after the compatibility runs and applies
to subsequent launches. Earlier runs lack this runtime record. Compatibility
still requires game tests, even when the runtime matches the lock.

`26.3-fabric-mods.json` records Fabric API and the optional mods selected by the
target catalog. Entries cite the publisher metadata used to verify downloads.
`verify_dependencies` checks catalog versions, selected jars and dependencies
such as Sodium for Iris and Cloth Config for RenderScale. The `gametestApi`
entry records the test API module for the catalog's Fabric API version. The
launcher verifies that jar before creating the game directory and after copying
it. Receipts must also record candidate and driver hashes. Older receipts keep
their original lock digest and describe the checks made at the time.

For the dedicated `irisRestartDriverJar`, use `fabric_parity_runtime.py` with
`--backend opengl --restart-phase prepare`, then repeat the same launch arguments
and game directory with `--restart-phase verify`. The first invocation requires a
new directory. The second preserves its settings and installed jars, verifies the
successful prepare receipt and its evidence, and rejects changed runtime/source
identities, artifacts, CBBG/Iris settings or fixture shader-pack files. Each JVM
writes separate phase-prefixed logs, evidence and receipts; a verification attempt
cannot overwrite an earlier attempt. `--restart-phase control` creates a separate
fresh disabled-effect control. These options require the dedicated restart driver.
Graphics-context recording preserves shader state and startup preferences.

## Quilt with Quilted Fabric API

Keep the standard Quilt Loader and Fabric API acceptance runs. For a separate
OpenGL world test, download the matching Quilted Fabric API (QFAPI) bundle,
which also contains Quilt Standard Libraries (QSL). Use only one API bundle
per launch. The test checks its SHA-256 and confirms that Quilt Loader, QFAPI
and Quilt Base API appear in the loaded mod list.

| Minecraft | QFAPI download | CBBG 1.5.1 with Quilt Loader 0.30.2 |
| --- | --- | --- |
| 1.18.2 | [1.0.0-beta.28](https://modrinth.com/mod/qsl/version/U0wSVcD2) | Startup fails because this bundle lacks `CoreShaderRegistrationCallback`. Use Fabric API 0.77.0. |
| 1.19.2 | [4.0.0-beta.30](https://modrinth.com/mod/qsl/version/aaucrsnr) | World test passed |
| 1.20.1 | [7.7.0](https://modrinth.com/mod/qsl/version/s8dfz9Xa) | World test passed |

Use the installed Quilt runtime, packaged Fabric JAR, matching classic test
driver and a private X display. Choose a new output directory for each run.

```sh
python scripts/quilt_api_smoke.py --target 1.20.1-quilt \
  --runtime "$runtime" --java "$JAVA_HOME_17/bin/java" \
  --candidate "$mod" --driver "$driver" --qfapi "$bundle" \
  --xdg-runtime-dir "$XDG_RUNTIME_DIR" --x-display "$display" --output "$output"
```

The test writes a separate catalog and dependency lock alongside
`game/probe.json` and `game/launch.log`. These results cover the ordinary
world scenario without optional mods. They do not count toward release acceptance.

## Minecraft 1.20.1 Forge and early NeoForge

Verify a dedicated Linux x86-64 installation with the same launcher-library
version used for Fabric. For Forge 47.4.23, run:

```
python scripts/forge_runtime_lock.py --runtime /path/to/runtime \
  --profile 1.20.1-forge-47.4.23 \
  --installer /path/to/forge-1.20.1-47.4.23-installer.jar \
  --lock runtime-locks/1.20.1-forge-linux-x86_64.json --verify
```

For early NeoForge 47.1.106, use profile `1.20.1-forge-47.1.106`, the
corresponding installer and `1.20.1-early-neoforge-linux-x86_64.json`.
Each lock records the installer hash, both ordered Java launch paths, the
inherited profiles and every installed library JAR. That includes Forge's
patched client and the JARs that contain native libraries. The generated
classpath entry for the absent profile JAR must stay absent. Keep additional
mods in the test instance's `mods` directory and record their identities
separately from the runtime lock.

These locks were captured from the existing smoke installations for future
launches. Earlier receipts retain their original scope. Record assets, Java,
graphics drivers, configuration and test artifacts separately for acceptance.

Run the packaged Forge smoke driver with `scripts/forge_parity_runtime.py`.
Supply an isolated X11 display and a new game directory whose parent already
exists. Use the candidate and driver checksums from the verified build inputs.

```
python scripts/forge_parity_runtime.py --loader forge \
  --runtime /path/to/runtime --installer /path/to/forge-installer.jar \
  --java /path/to/java17/bin/java --x-display :99 --game-dir /path/to/new-game \
  --candidate /path/to/cbbg-forge.jar --candidate-sha256 "$candidate_sha256" \
  --driver /path/to/cbbg-smoke-driver.jar --driver-sha256 "$driver_sha256"
```

Use `--compat` to select a profile from the 1.20.1 Forge catalog entry. Pass
each required mod as `--dependency name=/path/to/mod.jar`. For example, the
Oculus profile takes `oculus` and `embeddium`. Each selected compatibility mod
must load. The driver runs the shader, scale or atlas checks for every profile
that includes the corresponding mod. Choose `--loader early-neoforge`
with the corresponding installation and installer to test the same candidate
on that loader. Use `--restart-phase write` then `--restart-phase read` with
the Oculus profile and the same test inputs, display and game directory.
Each phase retains its own log and receipt. The reader checks the writer's
saved files and observations before launch.

Verify the saved run with the expected source commit and JAR checksums:

```
python scripts/forge_run_evidence.py --loader forge --game-dir /path/to/game \
  --source-commit "$source_commit" --candidate-sha256 "$candidate_sha256" \
  --driver-sha256 "$driver_sha256"
```

Pass the same `--compat` as the launcher. Verify an Oculus restart pair with
`--compat oculus --restart`. The verifier checks both archived states after
the reader has changed the live game directory. Use `--runner-sha256`,
`--catalog` and `--runtime-lock` for an archived run whose original inputs
differ from the current checkout. A verified smoke receipt covers its named
scenario and loader.

Keep runs under a common bundle to audit the whole Forge smoke matrix. Use
`<loader>/smoke/<profile>` for a fresh run and `<loader>/restart/oculus` for
both phases of an Oculus restart. The loader directory is `forge` or
`early-neoforge`.

```
python scripts/forge_smoke_matrix.py --bundle /path/to/bundle \
  --source-commit "$source_commit" --candidate-sha256 "$candidate_sha256" \
  --driver-sha256 "$driver_sha256"
```

The audit lists verified, pending and invalid runs. It exits with status 1
while any required smoke cell is pending or invalid. Continue with the
pending cells and preserve matching verified runs. Release acceptance also
requires the feature and graphics-context tests in the multiversion plan.

Use `--lifecycle` with the no-mod or standalone Embeddium profile on both
the launcher and the receipt verifier to check resize, fullscreen, resource
reload, world exit and rejoin. The lifecycle receipt includes the observed
OpenGL context, frame sizes, dither draws and saved settings from both ends
of the run.

Use `--pixels` with the same profiles to compare the window and screenshots
against the shared CPU reference in Enabled, Demo and Disabled modes. The
receipt retains the deterministic noise tile and every captured image.
