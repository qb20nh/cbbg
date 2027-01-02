# Contributing to cbbg

cbbg is a client-side Minecraft mod that reduces color banding with a
higher-precision render target and spatiotemporal blue-noise dithering.

## Development

Install Git and JDK 25. Use `gradlew.bat` on Windows or `./gradlew` on macOS/Linux:

```sh
./gradlew build
./gradlew check
./gradlew runClient -Ptarget=26.3-fabric
./gradlew build -Ptarget=26.2-fabric
```

Root commands default to the development targets listed in `targets.json`.
Use `-Ptarget=id` or `-Ptargets=id,id` for another selection. Runtime Java
requirements can differ from the JDK used to run Gradle.

For installed Forge tests on Java 8, use MixinBooter 11.17 on 1.12.2 and
UniMixins 0.3.2 on 1.7.10. Keep the upstream filename
`+unimixins-all-1.7.10-0.3.2.jar` so Forge loads it before CBBG. Renaming it
to the Gradle cache filename can cause a missing `IEarlyMixinLoader` at startup.

Keep changes focused and readable. Run checks for the affected code; run local
game tests when rendering or game behavior changes. CI compiles, runs unit
tests and checks packages. It never launches Minecraft clients.

To inspect banding, launch `runClient` or install the mod from the **Build Dev
JAR** workflow. Open CBBG settings and cycle **Banding visualizer** from **Off**
to **Split**, **Before**, or **After** while CBBG dithering is active. The
adjacent button selects RGB LSB, 200% contrast and color saturation, or contour
candidates.
In Mod Menu, enable **Show Libraries** and expand CBBG to see its bundled CBBG Lib.
Contour candidates highlight small, coherent steps as a diagnostic heuristic.

For incremental packaged acceptance, add `-PacceptanceReuse=<previous acceptance
directory>` to `runCandidateAcceptance`. Add `-PacceptanceReuse.<name>=<directory>`
for other saved campaigns. The task rechecks receipts and reuses passing cases
when the mod JAR, required test classes and resources, runtime, dependencies,
configuration and graphics environment match. Missing or changed inputs require
a new run. Custom Vulkan, JVM or library overrides require fresh runs because
their referenced files are not recorded. Reused results retain the commit that
was tested.

Add `-PacceptanceWorkers=2` to run independent acceptance scenarios in parallel.
Workers share a queue; cache-dependent cases wait for their verified inputs, and
result indexes are written serially. Choose a worker count that fits available
memory, disk and GPU capacity. The default is one worker.

### Rechecking a rebuilt CBBG draft

Compare the two signed candidate manifests before scheduling game launches.
Use fresh results for changed mod JARs. For an unchanged JAR, first try normal
acceptance reuse. If only the test tooling changed, a maintainer can review
the original evidence and replay it with the current validators.

For `verifyCandidate`, `checkRelease` and `publishRelease`, pass the original
`-PpreviousCandidate=<candidate.json>`, a local `-PacceptanceReview=<file>` and
its independently checked `-PacceptanceReviewSha256=<digest>`. Use the normal
`-Presults.<target>` paths for both archived and fresh results. Keep both
original provenance bundles. Use `-PsourceRoot` for the clean tagged checkout
when running a newer verifier.

The review is a trusted local decision. Never accept one from a downloaded
results bundle. Its JSON records the two manifest digests as `previous` and
`candidate`. Under `targets`, include only reviewed runtime IDs. Pin the
original launcher SHA-256 as `runner` for Forge and NeoForge, or the result
index SHA-256 as `index` for Fabric and Quilt. Review any changed launch code,
environment overrides and test assertions against the original logs.
If the archived test no longer proves the required behavior, rerun it.

For Fabric test changes, `test_changes` binds `drivers` and `test_dependencies`
to pairs of original and replacement manifest entries, in that order.
For a separately tested driver, record its exact JAR digest as `driver` and
clean commit as `source` in `supplemental_drivers` under the exact
`suite/profile/backend` key. Check its contents against both builds before
including it. The verifier retains the original execution identities.

## Targets and versions

Minecraft versions and loaders share one branch. `targets.json` records their
dependencies, source groups, build profiles and implementation status. Shared
configuration belongs in `core`; reusable dithering, noise and FFT code belongs
in `libraries/utilities`, and GPU implementations belong in `libraries/fabric`.
CBBG owns its client entrypoint and settings. Adapters handle version-specific
APIs. Discuss new ports before adding a profile.

CBBG and CBBG Lib have independent release versions. Set CBBG
`mod_version=X.Y.Z` or `X.Y.Z-rc.1` in root `gradle.properties` (currently
`1.5.0`). Set `library_version` in `libraries/utilities/gradle.properties`
(currently `1.1.0`); `-Plibrary_version=...` overrides it for a build. Both
products use `<version>+mc<minecraft_version>-<loader>` artifact versions.
Tag CBBG releases `vX.Y.Z` and library releases `lib/vX.Y.Z`. Append
`+mc<minecraft_version>-<loader>` for a single-target release.
For a prerelease, put `-rc.1` before `+mc`, for example
`v1.4.1-rc.1+mc26.3-fabric`. The target suffix is SemVer build metadata;
it does not make the release a prerelease. Gradle expands the version and
Minecraft requirement in mod metadata. Keep these values in properties and the catalog.

All current builds include the loader in their artifact versions. Older 26.2
candidates keep the format recorded in their catalogs. The publisher also accepts
historical `vX.Y.Z+mc<minecraft_version>` releases.

Build profiles derive versions with `CandidateManifest.packageVersion` using the
artifact owner. A shared Fabric/Quilt JAR keeps its owner's filename; publication
lists every selected loader and Minecraft version.

GitHub creates the dedicated Release attestation when an immutable release is
published. Drafts show only the uploaded `provenance.jsonl` build attestation.
CBBG GitHub releases contain the main mod and sources JARs, verified library
dependency provenance, `provenance.jsonl`, and `SHA256SUMS`. CBBG Lib GitHub
releases contain library mod and sources JARs plus
`cbbg-utilities-<library_version>.jar` and its sources JAR once per release,
with their release provenance and checksums. CBBG packages the matching library
JAR inside its mod. Modrinth and CurseForge receive the main mod, its sources and
release evidence. Standalone library and utility downloads are for developers
and belong in the separate CBBG Lib GitHub release.
The sources JAR includes the ProGuard mapping and CycloneDX SBOM under
`META-INF/cbbg/`; they need no separate release assets.

### Check packaged compatibility

Use Python 3.11 or newer with the packages in `.github/scripts/requirements.txt`
for the scan. Run it on the release JARs you intend to test. Use a directory with one
CBBG binary per artifact, or omit `-PcompatibilityJars` to use `build/targets`.

```sh
./gradlew scanCompatibilityRanges -PcompatibilityJars=/path/to/release-assets
```

The default is all implemented runtimes. To narrow it, pass e.g.
`-Ptargets=26.1-fabric,26.1.2-quilt`. The scan reads published version catalogs,
loader metadata, required mods and nested libraries. Use `--offline` to replay
cached inputs. In `build/compatibility-ranges/`, `ranges.json` records the JAR
hashes and matching versions. `combinations.csv` includes accepted and rejected
loader/dependency pairs. An admitted pair still needs an installed client test.

`coincidental.csv` lists additional Minecraft versions to try with the same JAR.
For a Fabric-family trial, use `scripts/fabric_parity_runtime.py` with
`--probe-catalog build/compatibility-ranges/probe-targets.json`, the proposed
target ID, and the ordinary installed client inputs for that game and loader.
Keep the JAR unchanged, with no dependency overrides or optional mods. Use a
clean checkout and record the runner commit.

```sh
python3 scripts/coincidental_compatibility.py --source-commit "$(git rev-parse HEAD)" \
  --jars /path/to/release-assets --cases /path/to/trials.json
```

Each entry in the JSON array names the proposed `target` and the paths to its
`receipt`, `driver`, `runtime_lock` and `dependency_lock`. A world launch alone cannot establish
compatibility. If the ordinary suite does not already verify dithered pixels,
run the target’s `opengl-pixels` or `world-pixels` suite in a separate game
directory. Supply its `pixel_receipt` and `pixel_driver` in the same entry.
Both runs must use the same JAR, backend, runtime and dependency locks.
A target without a dithering test cannot qualify.

Review the verified results before copying the generated version file to
`runtime-locks/coincidental/<version>.json`. This adds a footnote to the affected
release notes and allows extra store labels for the tested JAR. A new game label
needs coverage for every loader attached to the same file. These trials never
add supported targets to `targets.json`.

## Releases

Use root `CHANGELOG.md` for CBBG and `libraries/CHANGELOG.md` for CBBG Lib.
Each changelog entry describes one GitHub release, covering one target or a selected
set of targets. Give it a readable H2 title and list each target's stable identifier
in one HTML comment. For a single target:

```md
## [1.4.1 for Minecraft 26.3 Fabric] - 2026-09-27 <!-- [1.4.1-mc26.3-fabric] -->
```

For a shared release:

```md
## [1.5.0] - YYYY-MM-DD <!-- [1.5.0-mc26.2-fabric] [1.5.0-mc26.3-fabric] [1.5.0-mc26.3-neoforge] -->

### Added

- Shared feature available on every target in this release.

### Fixed

#### Minecraft 26.2, 26.3 — Fabric

- Fix shared by these Fabric targets.

#### Minecraft 26.3

- Fix shared by both 26.3 loaders.
```

Use `<version>-mc<minecraft_version>-<loader>` for each identifier, with that
product's version and no tag prefix. A target must appear in exactly one entry for that version; every target selected for a
shared release must appear in the same entry. Use a new version tag for each
GitHub release.

Keep shared changes directly under the standard `### Added`, `### Changed`,
`### Deprecated`, `### Removed`, `### Fixed` and `### Security` categories. Use
`####` headings to group each change by its applicable targets. List exact versions
with commas, such as `Minecraft 1.21.1, 1.21.11`. An optional loader suffix applies
to the whole list: `Minecraft 26.2, 26.3 — Fabric`. Single-version and loader-only
headings such as `Minecraft 26.3` or `Fabric` also work. Loader labels are Fabric,
Quilt, Forge, NeoForge and Legacy Fabric, regardless of case.
These headings apply through the next H4 or category heading. Reserve H4s for
these scopes. Single-target entries can keep changes directly under categories.

Use `### Notes` for installation or upgrade instructions. End with
`### Contributors` and `### Sponsors` when applicable. Omit empty sections.
Group merged PRs under each contributor’s preferred name. For version-specific
credits, indent the PR links by two spaces and use the same Minecraft or loader
scope in bold. A shared download lists credits once, after the version notes.

```md
### Contributors

- Example contributor
  - **Minecraft 26.3, 26.4** — [Screenshot fix (#123)](https://github.com/example/mod/pull/123)

### Sponsors

- Example sponsor
```

Describe every change users can experience compared with each target's previous
published release. Write each change once per category and group changes with the
same target set under one H4. Groups may overlap; each description must apply to
every target in its group. Combine related items and write briefly without dropping
information. Give readers enough context to understand the change without following
development. Each platform upload must give every supported Minecraft version
complete notes, including shared changes and all matching groups.

Extract the selected entry with Gradle:

```sh
./gradlew releaseNotes -Prelease=v1.4.1 -Ptarget=26.3-fabric -Poutput=build/release-notes.md
./gradlew releaseNotes -Prelease=lib/v1.1.0 -Ptarget=26.3-fabric -Poutput=build/library-release-notes.md
# For a shared release, use -Ptargets=id,id instead of -Ptarget=id.
```

The task selects the hidden identifiers and includes shared changes plus scopes
matching any selected target. It rejects missing, duplicate or empty entries and
unknown scope headings. Historical `## [X.Y.Z] - YYYY-MM-DD` headings remain
supported. Candidate CI uses the same selection for the draft body. Pass the
generated file as `-Pnotes=build/release-notes.md` to `checkRelease` and
`publishRelease`. GitHub keeps the grouped notes. Modrinth and CurseForge receive
the same complete notes per Minecraft version. For a multi-version JAR, each
`## Minecraft X` section repeats the shared changes. Exports omit scope headings
that apply to the whole section; shared Fabric/Quilt JARs retain loader headings
for loader-specific changes.

1. Finish the selected targets and update their version and changelog. Obtain
   approval before release preparation commits, pushes and tags.
2. After approval, create and push the release tag. Manually dispatch
   [Build GitHub release draft](.github/workflows/release.yml) from that tag with one target ID or a
   comma-separated target list. Every selected target must be implemented and
   have its required test contracts and dependency/runtime locks.
3. For CBBG, first create the matching library release draft. The workflow
   verifies its exact library JARs, sources and build provenance before attesting
   the CBBG candidate. It builds and checks the candidate, records its inputs,
   creates attestations and uploads one GitHub draft containing the selected artifacts.
   It refuses to replace an existing release.
4. Download the candidate and test its packaged JARs locally. Complete every
   required loader, graphics backend and compatibility configuration using
   fresh game directories and the recorded dependency versions. Keep raw test
   records local. Provide a separate `-Presults.<target-id>=path` result index
   for each target, including loaders that share one JAR.
5. Complete library acceptance independently using its own contracts in
   `runtime-locks/lib/`; CBBG results do not certify a standalone library release.
   Publish the matching library release before finalizing CBBG: `checkRelease`
   requires its immutable published files and provenance. Run `checkRelease`
   against each product's draft, candidate and local results. After
   explicit approval, run `publishRelease` with the final release notes.
   GitHub immutable releases must be enabled.
6. For CBBG releases only, manually dispatch
   [Publish to storefronts](.github/workflows/publish.yml) with the exact published tag and selected destinations. Start with `dry_run=true` to check
   authentication, downloaded files, service labels and retry state. Disable it after approval
   to upload those files to Modrinth and/or CurseForge. Publication checks every
   artifact before uploads begin, then uploads each distinct artifact separately.

Leave `targets` blank to publish the full release. To publish specific JARs,
enter their target IDs separated by commas, for example `26.2-neoforge,26.3-forge`.
For a shared JAR, use the target that builds it. Its other compatible versions
stay listed on the same download. Use the same selection for the dry run and live run.

CBBG Lib is released through GitHub; its tags cannot trigger Modrinth or
CurseForge uploads. The publisher uses tools from its workflow revision and
source from the release tag. It verifies an immutable release and uploads its existing JARs. Modrinth
retries compare remote metadata and file hashes. For each Minecraft artifact,
CurseForge uploads the mod, saves its ID, then uploads its sources and evidence
as attachments. CurseForge publishes each new file automatically after approval.
Resuming an upload preserves its original release settings. Release any files
marked Pending Release in the CurseForge dashboard. Standalone
library and utilities files stay on GitHub.

### Recheck public CurseForge files

After upload, the publisher checks the public file sizes and ETags using HTTP
`HEAD`. A match means the size and MD5-shaped ETag agree with the verified
local file. This check cannot establish authenticity or replace SHA-256 verification.

If moderation or CDN propagation delays availability, download the target’s
`publication-*` workflow artifact. Run the following with the extracted receipt
directory and the verified release files, including the evidence ZIP.

```sh
python3 .github/scripts/curseforge_etag.py path/to/receipts path/to/release-assets
```

Exit code 0 means all headers matched. Code 2 means at least one file could
not be checked. Investigate any mismatch or invalid receipt before retrying.
This command never uploads files.

### Storefront credentials

Configure the **build and publish** GitHub environment. Store tokens as secrets
and their expiry dates as environment **variables**. Update both when rotating a token.

| Secret | Required access | Expiry variable |
| --- | --- | --- |
| `MODRINTH_TOKEN` | Read your user profile (`USER_READ`) and create versions (`VERSION_CREATE`) for CBBG | `MODRINTH_TOKEN_EXPIRES_ON` |
| `CF_API_TOKEN` | CurseForge Upload API token for the CBBG project | `CF_API_TOKEN_EXPIRES_ON` |

Use the first day the credential should no longer be used in UTC (`YYYY-MM-DD`).
[Check storefront credentials](.github/workflows/storefront-credentials.yml)
runs every Monday and can be dispatched on main after rotation. GitHub Actions
shows warnings within 30, 14 and 7 days of expiry. A missing date produces a
warning and disables reminders for that token. Invalid or reached dates fail
the check.

Dry runs and live runs authenticate all selected services before uploads begin.
Modrinth must return the signed-in user and CurseForge must return its game
version catalog. If either check fails with both services selected, neither
upload starts. Successful reads cannot confirm permission to publish to CBBG.

### CurseForge retries

The CurseForge dry run checks the JARs, evidence ZIP and any saved receipt
against the upload plan. It reads the live version catalog without sending
files. It cannot confirm upload permission, file acceptance or moderation.
A retry with a saved receipt keeps the original release settings.
To resume, dispatch Publish with `curseforge_resume_run` set to the previous
run ID. Saved receipts retain accepted file IDs and validate the submitted files
and metadata. An uncertain response requires dashboard reconciliation before
resuming; do not start a fresh upload of that family.
To retry only missing attachments, choose `curseforge`, enter the affected
owner in `targets` and supply the run ID containing its receipt. The uploader
reuses the accepted parent ID. Keep the original run ID for other targets.

Resume requires a usable receipt for every selected artifact owner. Missing records
require reconciliation. If a target never reached uploading, check the
previous run and dashboard, then list its owner ID in
`curseforge_unattempted_targets` (comma-separated). This confirmation permits
targets with no upload receipts. A saved plan without an action receipt also
requires GitHub's records to show the CurseForge upload step was skipped in every
attempt for that target. Uploads that started or have unknown status remain blocked.

See [the build command reference](build-config/README.md) for task inputs.
Hotfix checks take explicit prior release manifests and expand testing to
affected released targets. Historical branches remain usable for existing
releases; new ports belong in the shared target catalog.
