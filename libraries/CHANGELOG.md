# CBBG Lib changelog

This project uses [Keep a Changelog](https://keepachangelog.com/) and [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [1.1.0] - 2026-12-29 <!-- [1.1.0-mc1.21.1-fabric] [1.1.0-mc1.21.11-fabric] [1.1.0-mc1.21.1-neoforge] [1.1.0-mc1.21.11-neoforge] [1.1.0-mc26.1-fabric] [1.1.0-mc26.1.1-fabric] [1.1.0-mc26.1.2-fabric] [1.1.0-mc26.1.2-neoforge] [1.1.0-mc26.2-fabric] [1.1.0-mc26.2-neoforge] [1.1.0-mc26.3-fabric] [1.1.0-mc1.21.1-quilt] [1.1.0-mc1.21.11-quilt] [1.1.0-mc26.1.2-quilt] [1.1.0-mc26.2-quilt] [1.1.0-mc26.3-neoforge] [1.1.0-mc26.4-neoforge] [1.1.0-mc26.4.1-neoforge] [1.1.0-mc26.3-quilt] [1.1.0-mc26.4-fabric] [1.1.0-mc26.4.1-fabric] -->

### Added

- Call `FrameDithering.markAlreadyQuantized()` on the render thread after your final quantization pass and before presentation. CBBG 1.5.1 skips automatic dithering for that frame. Explicit dither passes still run ([#132](https://github.com/qb20nh/cbbg/issues/132)).
- Use `cbbg_applyDitherAt` in GLSL to supply the pixel center yourself. The existing `cbbg_applyDither` still uses `gl_FragCoord.xy`.

#### Minecraft 26.4, 26.4.1 — Fabric

- Use the same 26.4 Fabric JAR on both versions with OpenGL or Vulkan.

#### Quilt

- Use the Fabric JAR on Minecraft 1.21.1, 1.21.11, 26.1.2, 26.2 and 26.3. Choose the 26.1 JAR for 26.1.2.

#### NeoForge

- Download a dedicated JAR for Minecraft 1.21.1, 1.21.11, 26.1.2, 26.2, 26.3, 26.4 or 26.4.1. Use `com.qb20nh.cbbg.render.DitherPass` for GPU dithering with or without the main CBBG mod. Each JAR also includes noise generation, CPU dithering and GLSL resources.

### Changed

- Noise algorithm 3 filters RGB channels together on a sphere. **Regenerate cached noise** when upgrading from the beta. Include `NoiseVolume.algorithmVersion()`, dimensions and seed in your cache key.

#### Fabric

- Mod Menu groups CBBG Lib under CBBG when both are installed.
- `CbbgShaders` and `DitherPipelines` are internal helpers. Use `DitherPass` for GPU integration.

### Fixed

- CPU dithering now uses shader precision for noise coordinates and RGB rounding. Alpha rounding stays unchanged.

#### Fabric

- `DitherPass` rejects invalid strength and scale values and prevents sampling its own output as input or noise, including through another view of the same texture.

#### Minecraft 1.21.1 — Fabric

- Restore the caller's OpenGL noise texture settings and sampler binding after rendering.

## [1.0.0-beta.1] - 2026-10-10 <!-- [1.0.0-beta.1-mc1.21.1-fabric] [1.0.0-beta.1-mc1.21.11-fabric] [1.0.0-beta.1-mc26.1-fabric] [1.0.0-beta.1-mc26.1.1-fabric] [1.0.0-beta.1-mc26.1.2-fabric] [1.0.0-beta.1-mc26.2-fabric] [1.0.0-beta.1-mc26.3-fabric] -->

### Added

- Seeded, cancellable noise generation and CPU image dithering for Java 8 and newer.
- Reusable GLSL and independently owned Minecraft GPU dithering passes.
- Installable Fabric library variants for Minecraft 1.21.1, 1.21.11, 26.1.x, 26.2 and 26.3, with native Vulkan support on 26.2 and 26.3.
- Plain Java utilities and source downloads. Sources include the release mapping and dependency information.
