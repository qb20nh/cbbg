# CBBG Lib changelog

This project uses [Keep a Changelog](https://keepachangelog.com/) and [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [1.0.0] - 2026-12-28 <!-- [1.0.0-mc1.21.1-fabric] [1.0.0-mc1.21.11-fabric] [1.0.0-mc26.1-fabric] [1.0.0-mc26.1.1-fabric] [1.0.0-mc26.1.2-fabric] [1.0.0-mc26.2-fabric] [1.0.0-mc26.3-fabric] [1.0.0-mc26.4-fabric] [1.0.0-mc26.4.1-fabric] -->

### Added

- Call `FrameDithering.markAlreadyQuantized()` before presentation to skip CBBG 1.5.1's automatic dither for this frame ([#132](https://github.com/qb20nh/cbbg/issues/132)).
- Support Minecraft 26.4 and 26.4.1 with one Fabric JAR.

### Changed

- Include `NoiseVolume.algorithmVersion()` in cache keys. Regenerate older noise volumes for algorithm 3.

### Fixed

- Match shader precision for CPU noise coordinates and RGB rounding.
- Reject invalid GPU parameters and attempts to sample the pass's own output.
- Restore caller noise sampling state after the 1.21.1 OpenGL pass.

## [1.0.0-beta.1] - 2026-10-10 <!-- [1.0.0-beta.1-mc1.21.1-fabric] [1.0.0-beta.1-mc1.21.11-fabric] [1.0.0-beta.1-mc26.1-fabric] [1.0.0-beta.1-mc26.1.1-fabric] [1.0.0-beta.1-mc26.1.2-fabric] [1.0.0-beta.1-mc26.2-fabric] [1.0.0-beta.1-mc26.3-fabric] -->

### Added

- Seeded, cancellable noise generation and CPU image dithering for Java 8 and newer.
- Reusable GLSL and independently owned Minecraft GPU dithering passes.
- Installable Fabric library variants for Minecraft 1.21.1, 1.21.11, 26.1.x, 26.2 and 26.3, with native Vulkan support on 26.2 and 26.3.
- Plain Java utilities and source downloads. Sources include the release mapping and dependency information.
