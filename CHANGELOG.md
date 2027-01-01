# Changelog

This project uses [Keep a Changelog](https://keepachangelog.com/) and [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [1.5.2] - 2027-01-02 <!-- [1.5.2-mc1.7.10-legacy-fabric] [1.5.2-mc1.7.10-forge] [1.5.2-mc1.12.2-legacy-fabric] [1.5.2-mc1.12.2-forge] [1.5.2-mc1.20.1-fabric] [1.5.2-mc1.20.1-forge] [1.5.2-mc1.21.1-fabric] [1.5.2-mc1.21.11-fabric] [1.5.2-mc1.21.1-neoforge] [1.5.2-mc1.21.11-neoforge] [1.5.2-mc26.1-fabric] [1.5.2-mc26.1.1-fabric] [1.5.2-mc26.1.2-fabric] [1.5.2-mc26.1.2-neoforge] [1.5.2-mc26.2-fabric] [1.5.2-mc26.2-neoforge] [1.5.2-mc26.3-fabric] [1.5.2-mc26.3-forge] [1.5.2-mc26.4-forge] [1.5.2-mc26.4.1-forge] [1.5.2-mc1.20.1-quilt] [1.5.2-mc1.16.5-fabric] [1.5.2-mc1.16.5-forge] [1.5.2-mc1.16.5-quilt] [1.5.2-mc1.18.2-fabric] [1.5.2-mc1.18.2-forge] [1.5.2-mc1.18.2-quilt] [1.5.2-mc1.19.2-fabric] [1.5.2-mc1.19.2-forge] [1.5.2-mc1.19.2-quilt] [1.5.2-mc1.21.1-forge] [1.5.2-mc1.21.11-forge] [1.5.2-mc26.1.2-forge] [1.5.2-mc26.2-forge] [1.5.2-mc1.21.1-quilt] [1.5.2-mc1.21.11-quilt] [1.5.2-mc26.1.2-quilt] [1.5.2-mc26.2-quilt] [1.5.2-mc26.3-neoforge] [1.5.2-mc26.4-neoforge] [1.5.2-mc26.4.1-neoforge] [1.5.2-mc26.3-quilt] [1.5.2-mc26.4-fabric] [1.5.2-mc26.4.1-fabric] -->

### Changed

#### Minecraft 26.4, 26.4.1

- Forge and NeoForge players can use the 26.4 download for their loader on both Minecraft 26.4 and 26.4.1.

### Fixed

- Clearing CBBG’s noise cache now leaves unrelated files and symbolic links alone.
- CBBG now corrects invalid noise settings without resetting your other preferences. For example, a noise size of 127 becomes 64.
- Demo labels now move below the noise generation notification. Portuguese seed labels and long Spanish and French command messages fit on narrow screens.
- Corrected translations in the settings screen and command help. `/cbbg stbn` now lists the allowed sizes and depths and explains that the seed must be an integer.

#### Minecraft 1.18.2 — Quilt

- Minecraft now starts with Quilted Fabric API installed. If you already use standalone Fabric API, you can keep it.

### Notes

#### Minecraft 1.16.5 — Fabric

- **Unofficial compatibility on Fabric and Quilt.** An edited copy of CBBG 1.5.1 launched on Minecraft 1.16.2, 1.16.3 and 1.16.4. To try one, install the matching Fabric API and edit the Minecraft version range in a copy of the JAR (`fabric.mod.json`). These versions are unsupported and may not work with 1.5.2.

#### Minecraft 1.19.2 — Forge

- **Unofficial compatibility on Forge.** An edited copy of CBBG 1.5.1 launched on Minecraft 1.19 with Forge 41.1.0 and on 1.19.1 with Forge 42.0.9. To try either pair, edit `META-INF/mods.toml` in a copy of the JAR to allow that Minecraft version, Forge version and loader major version (41 or 42). These versions are unsupported and may not work with 1.5.2.

#### Minecraft 1.20.1 — Fabric

- **Unofficial compatibility on Fabric and Quilt.** An edited copy of CBBG 1.5.1 launched on Minecraft 1.20 and 1.20.2. To try either, install the matching Fabric API and edit the Minecraft version range in a copy of the JAR (`fabric.mod.json`). These versions are unsupported and may not work with 1.5.2.

#### Minecraft 1.20.1 — Forge

- **Unofficial compatibility on Forge.** An edited copy of CBBG 1.5.1 launched on Minecraft 1.20 and 1.20.2. To try either, add it to the Minecraft version range in `META-INF/mods.toml` in a copy of the JAR. For 1.20, also allow Forge 46.0.14 and loader version 46. These versions are unsupported and may not work with 1.5.2.

#### Minecraft 1.21.1 — Fabric

- **Unofficial compatibility on Fabric and Quilt.** An edited copy of CBBG 1.5.1 passed in-game tests on Minecraft 1.21. To try it, copy the JAR and add 1.21 to the Minecraft versions in `fabric.mod.json` in both CBBG and the bundled CBBG Lib JAR. Install Fabric API for 1.21. Minecraft 1.21 is unsupported and may not work with 1.5.2.

## [1.5.1] - 2026-12-30 <!-- [1.5.1-mc1.7.10-legacy-fabric] [1.5.1-mc1.7.10-forge] [1.5.1-mc1.12.2-legacy-fabric] [1.5.1-mc1.12.2-forge] [1.5.1-mc1.20.1-fabric] [1.5.1-mc1.20.1-forge] [1.5.1-mc1.21.1-fabric] [1.5.1-mc1.21.11-fabric] [1.5.1-mc1.21.1-neoforge] [1.5.1-mc1.21.11-neoforge] [1.5.1-mc26.1-fabric] [1.5.1-mc26.1.1-fabric] [1.5.1-mc26.1.2-fabric] [1.5.1-mc26.1.2-neoforge] [1.5.1-mc26.2-fabric] [1.5.1-mc26.2-neoforge] [1.5.1-mc26.3-fabric] [1.5.1-mc26.3-forge] [1.5.1-mc26.4-forge] [1.5.1-mc26.4.1-forge] [1.5.1-mc1.20.1-quilt] [1.5.1-mc1.16.5-fabric] [1.5.1-mc1.16.5-forge] [1.5.1-mc1.16.5-quilt] [1.5.1-mc1.18.2-fabric] [1.5.1-mc1.18.2-forge] [1.5.1-mc1.18.2-quilt] [1.5.1-mc1.19.2-fabric] [1.5.1-mc1.19.2-forge] [1.5.1-mc1.19.2-quilt] [1.5.1-mc1.21.1-forge] [1.5.1-mc1.21.11-forge] [1.5.1-mc26.1.2-forge] [1.5.1-mc26.2-forge] [1.5.1-mc1.21.1-quilt] [1.5.1-mc1.21.11-quilt] [1.5.1-mc26.1.2-quilt] [1.5.1-mc26.2-quilt] [1.5.1-mc26.3-neoforge] [1.5.1-mc26.4-neoforge] [1.5.1-mc26.4.1-neoforge] [1.5.1-mc26.3-quilt] [1.5.1-mc26.4-fabric] [1.5.1-mc26.4.1-fabric] -->

### Added

#### Minecraft 1.21.1, 1.21.11, 26.1, 26.1.1, 26.1.2, 26.2, 26.3, 26.4, 26.4.1

- Other mods can now ask CBBG to skip dithering on frames they’ve already processed.

#### Minecraft 26.4, 26.4.1

- The new **Preload pipelines** setting prepares common rendering effects when Minecraft starts or reloads resources. It’s off by default because it can increase loading times and use more video memory.

#### Minecraft 1.7.10, 1.12.2 — Legacy Fabric

- CBBG is now available for Legacy Fabric. Install Legacy Fabric API alongside it.

#### Minecraft 1.16.5, 1.18.2, 1.19.2, 1.20.1 — Fabric

- Added Fabric builds for Minecraft 1.16.5, 1.18.2, 1.19.2 and 1.20.1.

#### Minecraft 1.16.5, 1.18.2, 1.19.2, 1.20.1, 1.21.1, 1.21.11, 26.1.2, 26.2, 26.3 — Quilt

- You can now use CBBG on Quilt. Install the Fabric download of CBBG and Fabric API.

#### Minecraft 1.7.10, 1.12.2, 1.16.5, 1.18.2, 1.19.2, 1.20.1, 1.21.1, 1.21.11, 26.1.2, 26.2, 26.3, 26.4, 26.4.1 — Forge

- CBBG now has dedicated Forge downloads. Choose the file for your exact Minecraft version.

#### Minecraft 1.21.1, 1.21.11, 26.1.2, 26.2, 26.3, 26.4, 26.4.1 — NeoForge

- The new NeoForge downloads include CBBG Lib. Open CBBG settings from the Mods screen or, with compatible versions of Sodium, from Video Settings.

### Changed

#### Minecraft 1.21.1, 1.21.11, 26.1, 26.1.1, 26.1.2, 26.2, 26.3, 26.4, 26.4.1

- CBBG reuses noise textures between frames and frees the temporary memory used to create them.

#### Minecraft 1.18.2, 1.19.2, 1.20.1, 1.21.1, 1.21.11, 26.1, 26.1.1, 26.1.2, 26.2, 26.3, 26.4, 26.4.1

- CBBG may regenerate its noise textures the first time you start Minecraft after updating.

### Fixed

#### Minecraft 1.7.10, 1.12.2, 1.16.5 — Forge

- If your graphics card can’t use CBBG’s usual color format, CBBG now switches to a compatible format automatically. You don’t need to change any settings.

#### Minecraft 26.3, 26.4, 26.4.1

- CBBG no longer adds extra grain when another mod has already converted the image to 8-bit color ([#132](https://github.com/qb20nh/cbbg/issues/132)).
- Minecraft now captures 8-bit screenshots without adding another layer of dithering.

#### Minecraft 26.4, 26.4.1

- Skies and clouds now keep their smooth color gradients when CBBG uses RGBA16F.

#### Minecraft 26.3 — Fabric

- CBBG now frees the temporary texture it uses with RenderScale 2 when you close Minecraft.

#### Minecraft 26.3 — NeoForge

- CBBG now frees the temporary texture it uses with RenderScale 2 when you close Minecraft.

### Removed

- The RGBA32F option is gone from settings. If your old configuration uses it, CBBG switches to RGBA16F where supported. You can keep your existing configuration file.

### Notes

#### Minecraft 26.4, 26.4.1 — Fabric

- Use the 26.4 Fabric JAR for both 26.4 and 26.4.1. It includes CBBG Lib.

#### Minecraft 26.1.2 — Quilt

- For Minecraft 26.1.2 on Quilt, use the 26.1 Fabric JAR.

#### Minecraft 1.7.10 — Forge

- On Minecraft 1.7.10 with Forge, CBBG needs [UniMixins](https://modrinth.com/mod/unimixins/versions) 0.3.0 or newer. For a manual install, put the `+unimixins-all` JAR in your `mods` folder, replacing any older UniMixins JAR. Keep the `+` so Forge loads UniMixins before CBBG.

#### Minecraft 1.12.2 — Forge

- On Minecraft 1.12.2 with Forge, CBBG needs [MixinBooter](https://www.curseforge.com/minecraft/mc-mods/mixin-booter/files/8800561) 11.17 or newer. If your launcher didn’t install it, put the MixinBooter JAR next to CBBG in your `mods` folder, replacing any older copy of MixinBooter.

#### Minecraft 1.20.1 — NeoForge

- If you play Minecraft 1.20.1 on NeoForge, download the Forge version of CBBG.

### Contributors

- [Hiveko](https://modrinth.com/user/Hiveko)
  - **Minecraft 26.3, 26.4, 26.4.1** — [Screenshot fix (#163)](https://github.com/qb20nh/cbbg/pull/163)
  - **Minecraft 26.4, 26.4.1** — [Smoother skies and clouds (#165)](https://github.com/qb20nh/cbbg/pull/165) and [pipeline preloading (#166)](https://github.com/qb20nh/cbbg/pull/166)

## [1.5.0] - 2026-10-07 <!-- [1.5.0-mc1.21.1-fabric] [1.5.0-mc1.21.11-fabric] [1.5.0-mc26.1-fabric] [1.5.0-mc26.1.1-fabric] [1.5.0-mc26.1.2-fabric] [1.5.0-mc26.2-fabric] [1.5.0-mc26.3-fabric] -->

### Added

- Public noise-generation, CPU image-dithering and Minecraft GPU-dithering APIs for other mods, independent of CBBG's settings ([#90](https://github.com/qb20nh/cbbg/issues/90)).
- A standalone Java 8 noise-generation and CPU-dithering library with a reusable GLSL include.
- CBBG Lib, an independently installable utility mod bundled with CBBG. Library versions and GitHub releases advance separately.
- Open CBBG settings from Sodium's options menu when Sodium provides its configuration API ([#34](https://github.com/qb20nh/cbbg/issues/34)).

### Changed

#### Minecraft 1.21.1, 1.21.11

- Generate noise images and load/save their caches in the background. Cancel replaced calculations and pause dithering until the requested noise is ready.
- Regenerate caches from previous releases on first use.
- Reduce the release jar size; include source mappings and dependency information in the sources jar.

#### Minecraft 1.21.1

- Support Fabric Loader `>=0.16.0 <1.0.0` and require Fabric API `>=0.101.2+1.21.1 <1.0.0`.

#### Minecraft 1.21.11

- Support Fabric Loader `>=0.17.3 <1.0.0` and require Fabric API `>=0.139.4+1.21.11 <1.0.0`.

### Fixed

- Align dithering with RenderScale's rendered pixels, including in screenshots ([#20](https://github.com/qb20nh/cbbg/issues/20)).
- Lock or unlock settings controls immediately when changing Mode.

#### Minecraft 1.21.1, 1.21.11

- Apply the requested noise size, depth and seed consistently, including resets during generation and forced regeneration of cached defaults.
- Restart the noise-frame sequence after reloading, and use the displayed noise frame in screenshots.
- Clear generation toasts after cancellation, failure, or completion with notifications disabled; keep them separate from Minecraft's periodic notifications.
- Release replaced noise images and GPU resources, and cancel generation when Minecraft closes.
- Parse mode and pixel-format commands consistently across system languages.

#### Minecraft 1.21.1, 1.21.11, 26.1, 26.1.1, 26.1.2, 26.2

- Preserve float precision with improved transparency and Fabulous graphics, including when Sodium is installed ([#19](https://github.com/qb20nh/cbbg/issues/19)).

#### Minecraft 1.21.1

- Convert float screenshots correctly when dithering is unavailable.
- Release framebuffer resources after a failed allocation.
- Keep settings cards and labels visible above the menu background, including in generation confirmations.

#### Minecraft 1.21.11

- Avoid crashes when other renderers allocate unnamed framebuffer targets during menu blur.

#### Minecraft 1.21.1, 26.2

- Update RenderScale's target precision when changing CBBG's mode or pixel format.

## [1.4.2 for Minecraft 26.2 Fabric] - 2026-10-05 <!-- [1.4.2-mc26.2-fabric] -->

### Added

- Vulkan renderer support, including float render targets and dithered screenshots.
- Suspend dithering while Sulkan shaderpacks are active.

### Changed

- Smaller jar by replacing AsmFabricLoader with our own early entry and using ProGuard. Source mappings and dependency information are included in the sources jar.
- Require Fabric Loader `>=0.18.4 <1.0.0` and Fabric API `>=0.148.3+26.2 <1.0.0`.
- Generate noise images and load/save their caches in the background. Cancel replaced calculations and pause dithering until the requested noise is ready.
- Regenerate 1.4.0 noise caches on first use.

### Fixed

- Apply the requested noise dimensions and seed throughout generation and cache loading, including resets during generation and forced regeneration of cached defaults.
- Restart the noise-frame sequence after reloading, and use the displayed noise frame in screenshots.
- Convert float screenshots correctly when dithering is disabled or unavailable.
- Clear generation toasts after cancellation or failure, and after completion if toast notifications were disabled during generation.
- Prevent generation toasts from replacing Minecraft's other periodic notifications.
- Fall back to Minecraft's rendering when the dither shader fails, and release noise images and GPU resources when replaced or closed.
- Handle unnamed framebuffer targets used by other renderers.
- Parse mode and pixel-format commands consistently across system languages.

## [1.4.2 for Minecraft 26.3 Fabric] - 2026-10-05 <!-- [1.4.2-mc26.3-fabric] -->

### Fixed

- Clear generation toasts after cancellation or failure, and after completion if toast notifications were disabled during generation.
- Prevent generation toasts from replacing Minecraft's other periodic notifications.

## [1.4.2 for Minecraft 26.1.x Fabric] - 2026-10-05 <!-- [1.4.2-mc26.1-fabric] [1.4.2-mc26.1.1-fabric] [1.4.2-mc26.1.2-fabric] -->

### Added

- Minecraft 26.1.x Fabric support.

### Fixed

- Clear generation toasts after cancellation or failure, and after completion if toast notifications were disabled during generation.
- Prevent generation toasts from replacing Minecraft's other periodic notifications.

## [1.4.1 for Minecraft 26.3 Fabric] - 2026-09-27 <!-- [1.4.1-mc26.3-fabric] -->

### Added

- Minecraft 26.3 Fabric support for OpenGL and Vulkan.
- Suspend dithering while Sulkan shaderpacks are active.

### Changed

- Smaller jar size by implementing our own early entry and removing the bundled AsmFabricLoader library.
- Even smaller jar size with ProGuard. Source mappings included in sources jar.

### Fixed

- Fixed various bugs and edge case behavior around noise generation and cache saving/loading.
- Use the currently displayed noise frame in screenshots instead of re-dithering it from scratch.

## [1.4.0] - 2026-09-22

### Changed

- Ported to Minecraft 26.2 by [Evoloxi](https://github.com/Evoloxi). Requires Java 25.
- Updated release packaging and Java metadata for the 26.2 build.

## [1.3.0] - 2025-12-25

### Added

- Config screen status message.
- Support for multiple languages.

### Fixed

- Color banding in GUI background blurring.
- Pressing Esc in the config menu closed all menus.
- Crash when running alongside the Chat Patches mod.

## [1.2.2] - 2025-12-20

### Fixed

- Crash when opening the config screen.

## [1.2.1] - 2025-12-19

### Added

- Compatibility with [RenderScale](https://modrinth.com/mod/renderscale).

### Changed

- Improved `/cbbg` command feedback.
- Release artifacts now include the Minecraft version in the filename (e.g. `cbbg-1.2.1+mc1.21.11.jar`).

### Fixed

- Missing toast when generation completed.

## [1.2.0] - 2025-12-18

### Added

- `rgba32f` main render target option (with automatic fallback to `rgba16f`/`rgba8` if unsupported).
- Dithering strength control.
- STBN texture regeneration.
- Chat/toast notifications for STBN generation.

## [1.1.2] - 2025-12-16

### Changed

- Matched the mod JAR name/description to the Modrinth listing.
- Updated the in-game config screen layout.

## [1.1.1] - 2025-12-16

### Added

- Started STBN texture generation earlier during init.

### Fixed

- Incorrect STBN texture cache use.

## [1.1.0] - 2025-12-16

### Added

- Added `/cbbg` configuration command.

### Changed

- STBN textures are generated at runtime (packaged textures removed).

## [1.0.0] - 2025-12-16

### Added

- Initial release.
