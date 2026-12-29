# cbbg 🥬

[![Available on modrinth](https://img.shields.io/badge/dynamic/json?color=158000&label=downloads&prefix=+%20&query=downloads&url=https://api.modrinth.com/v2/project/UBlXUQbC&logo=modrinth)](https://modrinth.com/mod/cbbg)
[![Available on curseforge](https://cf.way2muchnoise.eu/full_1408371_downloads.svg)](https://www.curseforge.com/minecraft/mc-mods/cbbg)
[![GitHub Actions Workflow Status](https://img.shields.io/github/actions/workflow/status/qb20nh/cbbg/gradle.yml?logo=github)](https://github.com/qb20nh/cbbg/actions/workflows/gradle.yml)
[![Funding Github](https://qb20nh.github.io/githubstatic/dist/funding-github-hotpink.svg)](https://github.com/sponsors/qb20nh)

color banding be gone - Remove pesky color banding from Minecraft

**cbbg**<sup>/'kabij/</sup> is a client-side Minecraft mod that reduces visible color banding by:

- Using a **higher-precision render target** (RGBA16F)
- Applying **STBN blue-noise dithering** to the final image

This reduces banding in:

- Smooth lighting
- Skybox
- Vignette
- GUI background blurring

## What it does

- **Higher render precision**: upgrades the *main* render target color attachment to **RGBA16F**.
- **Blue-noise dithering**: applies a lightweight full-screen pass using **STBN** noise to break up 8-bit quantization banding.

## Installation

Install your preferred mod loader. Choose a CBBG download that lists that loader
and your Minecraft version. Put one copy of the JAR in your client's `mods/`
folder. CBBG includes the library code it needs.

| Loader | Installation notes |
| --- | --- |
| Fabric | Fabric API for your Minecraft version |
| Quilt | Install Fabric API. Use the Fabric JAR for versions that list Quilt. |
| Legacy Fabric | Legacy Fabric API for 1.7.10 or 1.12.2 |
| Forge 1.7.10 | [UniMixins 0.3.2](https://github.com/LegacyModdingMC/UniMixins/releases/tag/0.3.2) or newer. Choose the `+unimixins-all` JAR. |
| Forge 1.12.2 | [MixinBooter 11.17](https://www.curseforge.com/minecraft/mc-mods/mixin-booter/files/8800561) or newer |
| Other Forge versions and NeoForge | Choose the matching Forge or NeoForge JAR. These builds work without Fabric API. |

Use the launcher's bundled Java runtime when available. For a manual setup,
use Java 8 for 1.7.10, 1.12.2 and 1.16.5, Java 17 for 1.18.2, 1.19.2 and 1.20.1,
Java 21 for 1.21.1 and 1.21.11, and Java 25 for 26.x.

## Configuration

### In-game (recommended)

Open CBBG from **Mod Menu** on Fabric, Legacy Fabric or Quilt, or from the
**Mods** screen on Forge or NeoForge. Compatible Sodium versions also offer
a CBBG page in **Video Settings**. Choose a mode.

- **Enabled**
- **Disabled**
- **Demo (split)**: left = disabled (no dither), right = enabled (dither)

### Commands

You can also control the mod using chat commands (useful if Mod Menu is not installed):

- `/cbbg mode`: View the current mode.
- `/cbbg mode set <mode>`: Set the mode. Valid modes are `ENABLED`, `DISABLED`, `DEMO`.

### Config file

Config file: `.minecraft/config/cbbg.json`

Example:

```json
{
  "mode": "ENABLED"
}
```

Valid values: `ENABLED`, `DISABLED`, `DEMO`.

## Compatibility notes

- **Minecraft 26.2 with NeoForge and Vulkan** can fail at startup with GLFW error 65540 (`GLFW_NO_API`), even without CBBG. Close the game, set `earlyWindowControl = false` in the instance’s `config/fml.toml`, then relaunch. OpenGL works with the default setting. See [NeoForge #3230](https://github.com/neoforged/NeoForge/issues/3230).
- **Iris shaderpacks**: when an Iris shaderpack is active, cbbg is **forced OFF** to avoid pipeline conflicts.
- **Legacy Forge (1.7.10, 1.12.2 and 1.16.5)** checks each framebuffer with its actual attachments and logs the selected format. If RGBA16F fails, cbbg tries RGB10_A2 on the main target only when later draws can safely ignore its two-bit alpha. Otherwise it goes straight to RGBA8. Auxiliary targets always skip RGB10_A2. Resizing or changing render modes can trigger a new check.
- **Dithering on legacy Forge** uses interleaved gradient noise without a noise texture on fixed-point targets and OpenGL 2.0. It works with GLSL 1.10. An RGBA8 source has already lost sub-byte color detail, so dithering cannot recover it. Other renderers, including Fabric, keep their existing format requirements.

## CBBG Lib

Use [CBBG Lib](libraries/README.md) for noise generation, CPU image dithering and
GPU integration in your own mod. The guide lists the standalone JARs for each
loader and the plain Java utilities for applications outside Minecraft.

## Development

Use Java 25 to run Gradle. The root commands select targets from `targets.json`;
the default is the current development target, 26.3 Fabric.

```sh
./gradlew build
./gradlew check -Ptarget=26.3-fabric
./gradlew build -Ptarget=26.2-fabric
./gradlew genSources -Ptarget=26.3-fabric
./gradlew runClient -Ptarget=26.3-fabric
```

Use `-Ptargets=id,id` to build several targets. Shared artifacts compile once;
each loader still needs its own local game tests. `checkCatalog` validates the
catalog, and `checkPackages` checks production and source JARs. Build profiles
live under `build-config/`; generated files go under `build/`.

Release tasks bundle existing build outputs, verify provenance and local test
results, then prepare uploads from an immutable GitHub release. See
[the build command reference](build-config/README.md) for inputs. Python runs
the local game tests and analyzes graphics results. CI runs non-graphical checks.

## Credits

- [AsmFabricLoader](https://github.com/FlorianMichael/AsmFabricLoader) by FlorianMichael (Apache License 2.0)
- Minecraft 26.2 port by [@Evoloxi](https://github.com/Evoloxi)

<!--
bbb bbbg bbcbg bbcg bbf bbfg bbg bbgb bbgf bbgg bbgh bbgt bbgv bbgy bbh bbhg bbng bbt bbtg bbv bbvg bby bbyg bcb bcbb bcbbg bcbf bcbfg bcbg bcbgb bcbgf bcbgg bcbgh bcbgt bcbgv bcbgy bcbh bcbhg bcbng bcbt bcbtg bcbv bcbvg bcby bcbyg bccbg bcdbg bcfbg bcg bcgb bcgbg bcgg bchbg bchg bcnbg bcng bcvbg bcvg bcxbg bdbg bdcbg bfbg bfcbg bgb bgbg bgcbg bgg bhbg bhcbg bhg bnbg bncbg bng bvbbg bvbg bvcbg bvg bxbg bxcbg cbb cbbb cbbbb cbbbf cbbbg cbbbh cbbbn cbbbt cbbbv cbbby cbbc cbbcf cbbcg cbbcv cbbd cbbdf cbbdg cbbf cbbfb cbbfc cbbfd cbbff cbbfg cbbfh cbbfr cbbft cbbfv cbbfy cbbgb cbbgc cbbgd cbbgf cbbgg cbbgh cbbgj cbbgn cbbgr cbbgt cbbgu cbbgv cbbgy cbbh cbbhb cbbhf cbbhg cbbhh cbbhj cbbhn cbbht cbbhu cbbhv cbbhy cbbj cbbjg cbbjh cbbmg cbbn cbbnb cbbnf cbbng cbbnh cbbnt cbbnv cbbny cbbr cbbrf cbbrg cbbrt cbbt cbbtb cbbtf cbbtg cbbth cbbtr cbbtt cbbtv cbbty cbbu cbbug cbbuh cbbuy cbbv cbbvb cbbvc cbbvf cbbvg cbbvh cbbvt cbbvv cbbvy cbby cbbyb cbbyf cbbyg cbbyh cbbyt cbbyu cbbyv cbbyy cbcbg cbcg cbcvg cbdbg cbf cbfb cbfbg cbfg cbfgb cbfgg cbfvg cbg cbgb cbgbb cbgbf cbgbg cbgbh cbgbn cbgbt cbgbv cbgby cbgf cbgfb cbgfg cbgg cbggb cbggf cbggg cbggh cbggt cbggv cbggy cbgh cbghb cbghg cbgn cbgnb cbgng cbgt cbgtb cbgtg cbgv cbgvb cbgvg cbgy cbgyb cbgyg cbh cbhb cbhbb cbhbf cbhbg cbhbh cbhbt cbhbv cbhby cbhf cbhfg cbhg cbhgb cbhgf cbhgg cbhgh cbhgt cbhgv cbhgy cbhh cbhhg cbhjg cbhng cbht cbhtg cbhug cbhv cbhvg cbhy cbhyg cbjbg cbjg cbjhg cbjng cbmbg cbmg cbmng cbn cbnb cbnbb cbnbf cbnbg cbnbh cbnbt cbnbv cbnby cbnf cbnfg cbng cbngb cbngf cbngg cbngh cbngt cbngv cbngy cbnh cbnhg cbnjg cbnmg cbnng cbnt cbntg cbnv cbnvg cbny cbnyg cbt cbtb cbtbg cbtg cbtgb cbtgg cbubg cbug cbuhg cbv cbvb cbvbb cbvbf cbvbg cbvbh cbvbt cbvbv cbvby cbvcg cbvf cbvfg cbvg cbvgb cbvgf cbvgg cbvgh cbvgt cbvgv cbvgy cbvh cbvhg cbvng cbvt cbvtg cbvv cbvvg cbvy cbvyg cbxbg cby cbyb cbybg cbyg cbygb cbygg cbyhg ccbb ccbbb ccbbf ccbbg ccbbh ccbbt ccbbv ccbby ccbg ccbgb ccbgg ccbhg ccbng ccbvg ccgbg cchbg ccnbg ccvbg cdbb cdbbb cdbbf cdbbg cdbbh cdbbt cdbbv cdbby cdbg cdbgb cdbgg cdbhg cdbng cdbvg cdgbg cdhbg cdnbg cdvbg cebbg cfbb cfbbb cfbbf cfbbg cfbbh cfbbt cfbbv cfbby cfbg cfbgb cfbgg cfbhg cfbng cfbvg cfgbg cfhbg cfnbg cfvbg cgb cgbb cgbbb cgbbf cgbbg cgbbh cgbbt cgbbv cgbby cgbf cgbfg cgbg cgbgb cgbgf cgbgg cgbgh cgbgt cgbgv cgbgy cgbh cgbhg cgbng cgbt cgbtg cgbv cgbvg cgby cgbyg cgfbg cgg cggb cggbg cggg cghbg cghg cgnbg cgng cgtbg cgvbg cgvg cgybg chb chbb chbbb chbbf chbbg chbbh chbbt chbbv chbby chbf chbfg chbg chbgb chbgf chbgg chbgh chbgt chbgv chbgy chbh chbhg chbng chbt chbtg chbv chbvg chby chbyg chg chgb chgbg chgg chhbg chhg chjbg chnbg chng chubg chvbg chvg chybg cjbbg cjbg cjhbg cjnbg cmbbg cmbg cmnbg cnb cnbb cnbbb cnbbf cnbbg cnbbh cnbbt cnbbv cnbby cnbf cnbfg cnbg cnbgb cnbgf cnbgg cnbgh cnbgt cnbgv cnbgy cnbh cnbhg cnbng cnbt cnbtg cnbv cnbvg cnby cnbyg cng cngb cngbg cngg cnhbg cnhg cnjbg cnmbg cnnbg cnng cnvbg cnvg crbbg csbbg ctbbg ctbg ctgbg cubbg cubg cuhbg cvb cvbb cvbbb cvbbf cvbbg cvbbh cvbbt cvbbv cvbby cvbf cvbfg cvbg cvbgb cvbgf cvbgg cvbgh cvbgt cvbgv cvbgy cvbh cvbhg cvbng cvbt cvbtg cvbv cvbvg cvby cvbyg cvcbg cvfbg cvg cvgb cvgbg cvgg cvhbg cvhg cvnbg cvng cvvbg cvvg cxbb cxbbb cxbbf cxbbg cxbbh cxbbt cxbbv cxbby cxbg cxbgb cxbgg cxbhg cxbng cxbvg cxgbg cxhbg cxnbg cxvbg cybbg cybg cygbg cyhbg czbbg dbb dbbb dbbbg dbbf dbbfg dbbg dbbgb dbbgf dbbgg dbbgh dbbgt dbbgv dbbgy dbbh dbbhg dbbng dbbt dbbtg dbbv dbbvg dbby dbbyg dbcbg dbg dbgb dbgbg dbgg dbhbg dbhg dbnbg dbng dbvbg dbvg dcbb dcbbb dcbbf dcbbg dcbbh dcbbt dcbbv dcbby dcbg dcbgb dcbgg dcbhg dcbng dcbvg dcgbg dchbg dcnbg dcvbg ddbbg debbg dfbbg dgbbg dgbg dhbbg dhbg dnbbg dnbg drbbg dsbbg dvbbg dvbg dxbbg ebbg ecbbg edbbg fbb fbbb fbbbg fbbf fbbfg fbbg fbbgb fbbgf fbbgg fbbgh fbbgt fbbgv fbbgy fbbh fbbhg fbbng fbbt fbbtg fbbv fbbvg fbby fbbyg fbcbg fbg fbgb fbgbg fbgg fbhbg fbhg fbnbg fbng fbvbg fbvg fcbb fcbbb fcbbf fcbbg fcbbh fcbbt fcbbv fcbby fcbg fcbgb fcbgg fcbhg fcbng fcbvg fcgbg fchbg fcnbg fcvbg fdbbg ffbbg fgbbg fgbg fhbbg fhbg fnbbg fnbg frbbg ftbbg fvbbg fvbg fxbbg gbbg gbcbg gbg gcbbg gcbg gfbbg gvbbg hbbg hbcbg hbg hcbbg hcbg nbbg nbcbg nbg ncbbg ncbg rbbg rcbbg rdbbg rfbbg sbbg scbbg sdbbg sxbbg tbbg tcbbg tfbbg vbb vbbb vbbbg vbbf vbbfg vbbg vbbgb vbbgf vbbgg vbbgh vbbgt vbbgv vbbgy vbbh vbbhg vbbng vbbt vbbtg vbbv vbbvg vbby vbbyg vbcbg vbg vbgb vbgbg vbgg vbhbg vbhg vbnbg vbng vbvbg vbvg vcbb vcbbb vcbbf vcbbg vcbbh vcbbt vcbbv vcbby vcbg vcbgb vcbgg vcbhg vcbng vcbvg vcgbg vchbg vcnbg vcvbg vdbbg vfbbg vgbbg vgbg vhbbg vhbg vnbbg vnbg vvbbg vvbg vxbbg xbb xbbb xbbbg xbbf xbbfg xbbg xbbgb xbbgf xbbgg xbbgh xbbgt xbbgv xbbgy xbbh xbbhg xbbng xbbt xbbtg xbbv xbbvg xbby xbbyg xbcbg xbg xbgb xbgbg xbgg xbhbg xbhg xbnbg xbng xbvbg xbvg xcbb xcbbb xcbbf xcbbg xcbbh xcbbt xcbbv xcbby xcbg xcbgb xcbgg xcbhg xcbng xcbvg xcgbg xchbg xcnbg xcvbg xdbbg xfbbg xgbbg xgbg xhbbg xhbg xnbbg xnbg xsbbg xvbbg xvbg xxbbg xzbbg zbbg zcbbg zxbbg
-->
