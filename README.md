# cbbg 🥬

[![Fabric](https://raw.githubusercontent.com/qb20nh/cbbg/main/docs/badges/fabric.svg)](#installation)
[![Quilt](https://raw.githubusercontent.com/qb20nh/cbbg/main/docs/badges/quilt.svg)](#installation)
[![Forge](https://raw.githubusercontent.com/qb20nh/cbbg/main/docs/badges/forge.svg)](#installation)
[![NeoForge](https://raw.githubusercontent.com/qb20nh/cbbg/main/docs/badges/neoforge.svg)](#installation)
[![Modrinth downloads](https://img.shields.io/badge/dynamic/json?color=158000&label=&query=downloads&url=https://api.modrinth.com/v2/project/UBlXUQbC&logo=modrinth)](https://modrinth.com/mod/cbbg)
[![CurseForge downloads](https://img.shields.io/curseforge/dt/1408371?logo=curseforge&logoColor=white&label=&color=F16436)](https://www.curseforge.com/minecraft/mc-mods/cbbg)<br>
[![GitHub Actions Workflow Status](https://img.shields.io/github/actions/workflow/status/qb20nh/cbbg/gradle.yml?logo=github)](https://github.com/qb20nh/cbbg/actions/workflows/gradle.yml)
[![OpenSSF Best Practices](https://www.bestpractices.dev/projects/19050/badge)](https://www.bestpractices.dev/en/projects/19050/passing)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/qb20nh/cbbg/badge)](https://scorecard.dev/viewer/?uri=github.com/qb20nh/cbbg)
[![Funding Github](https://qb20nh.github.io/githubstatic/dist/funding-github-hotpink.svg)](https://github.com/sponsors/qb20nh)

color banding be gone - Remove pesky color banding from Minecraft

**cbbg**<sup>/'kabij/</sup> is a client-side Minecraft mod that reduces visible banding in smooth lighting, skies, vignettes and blurred menus.

## What it does

CBBG renders the main image at higher precision using **RGBA16F** and applies **STBN blue-noise dithering** before the image is converted to 8-bit color. Older Forge clients can use [fallback formats](#compatibility-notes) on GPUs that cannot render to RGBA16F.

## Installation

Choose **one** CBBG JAR for your Minecraft version and loader. Put it in the client's `.minecraft/mods` folder. CBBG includes the library code it needs.

| Loader | Minecraft | What to install |
| --- | --- | --- |
| Legacy Fabric | 1.7.10, 1.12.2 | Legacy Fabric API and the Legacy Fabric JAR |
| Fabric | 1.16.5, 1.18.2, 1.19.2, 1.20.1, 1.21.1, 1.21.11, 26.1, 26.1.1, 26.1.2, 26.2, 26.3, 26.4, 26.4.1 | Fabric API and the Fabric JAR |
| Quilt | 1.16.5, 1.18.2, 1.19.2, 1.20.1, 1.21.1, 1.21.11, 26.1.2, 26.2, 26.3 | Fabric API and the Fabric JAR |
| Forge | 1.7.10, 1.12.2, 1.16.5, 1.18.2, 1.19.2, 1.20.1, 1.21.1, 1.21.11, 26.1.2, 26.2, 26.3, 26.4, 26.4.1 | The Forge JAR for your Minecraft version |
| NeoForge | 1.21.1, 1.21.11, 26.1.2, 26.2, 26.3, 26.4, 26.4.1 | The NeoForge JAR for your Minecraft version |

- On Fabric and Quilt, the 26.1 JAR covers the listed 26.1.x versions. The 26.4 Fabric JAR also covers 26.4.1.
- Starting with CBBG 1.5.2, Forge and NeoForge players on Minecraft 26.4.1 can use the 26.4 download for their loader. For CBBG 1.5.1, use the separate 26.4.1 download.
- Forge 1.7.10 requires [UniMixins 0.3.0](https://modrinth.com/mod/unimixins/versions) or newer. Keep the original `+unimixins-all` filename so it loads before CBBG. Forge 1.12.2 requires [MixinBooter 11.17](https://www.curseforge.com/minecraft/mc-mods/mixin-booter/files/8800561) or newer.
- Launchers that read Modrinth or CurseForge dependencies can install these mods automatically. If you download a JAR directly, install its required mods yourself.
- For early NeoForge on Minecraft 1.20.1, use the Forge 1.20.1 JAR.
- Use your launcher's Minecraft runtime. If you select Java manually, use Java 8 through 1.16.5, Java 17 for 1.18.2 through 1.20.1, Java 21 for 1.21.1 and 1.21.11, and Java 25 for 26.x.

<details>
<summary>Forge and NeoForge versions tested during 1.5.1 development</summary>

Use an up-to-date launcher with [Mojang's security fixes](https://www.minecraft.net/en-us/article/important-message--security-vulnerability-java-edition). These checks cover game compatibility only. Prefer a patched loader for your Minecraft version.

| Minecraft | Forge | NeoForge |
| --- | --- | --- |
| 1.7.10 | 10.13.4.1614 | — |
| 1.12.2 | 14.23.5.2847, 14.23.5.2851–14.23.5.2852, 14.23.5.2854–14.23.5.2864 | — |
| 1.16.5 | 36.2.42 | — |
| 1.18.2 | 40.3.12 | — |
| 1.19.2 | 43.5.2 | — |
| 1.20.1 | 47.4.23 | 47.1.106 (Forge JAR) |
| 1.21.1 | 52.1.20 | 21.1.268 |
| 1.21.11 | 61.2.1 | 21.11.48 |
| 26.1.2 | 64.1.3 | 26.1.2.120 |
| 26.2 | 65.1.3 | 26.2.0.93 |
| 26.3 | 66.1.9 | 26.3.0.118 |
| 26.4 | 67.0.4 | 26.4.0.31-beta |
| 26.4.1 | 68.0.0 | 26.4.1.4-beta |

- **1.7.10** passed with UniMixins 0.3.0, 0.3.1 and 0.3.2, each with and without Angelica.
- **1.12.2** passed with MixinBooter 11.17 and 12.8 on every listed Forge build. Forge 14.23.5.2847 also passed with 11.18 and 12.0 through 12.7. Nothirium passed with 11.17 and 12.8 on Forge 14.23.5.2847, 14.23.5.2859 and 14.23.5.2864.

</details>

## Configuration

### In-game (recommended)

Open CBBG from **Mod Menu** on supported Fabric and Quilt versions, or from **Mods** on Forge and NeoForge. On Legacy Fabric 1.7.10, use the CBBG button in the pause menu. Compatible Sodium versions also offer a CBBG entry in **Video Settings**.

Choose a mode in CBBG settings.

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
GPU dithering in your own mod or Java application. CBBG includes the code it needs.
The Minecraft library and plain Java utilities are also available separately.
The library README includes dependency setup and CPU/GPU integration examples.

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
- RGBA8 screenshot handling, sky and cloud gradients, and optional pipeline preloading by [Hiveko](https://modrinth.com/user/Hiveko)

<!--
bbb bbbg bbcbg bbcg bbf bbfg bbg bbgb bbgf bbgg bbgh bbgt bbgv bbgy bbh bbhg bbng bbt bbtg bbv bbvg bby bbyg bcb bcbb bcbbg bcbf bcbfg bcbg bcbgb bcbgf bcbgg bcbgh bcbgt bcbgv bcbgy bcbh bcbhg bcbng bcbt bcbtg bcbv bcbvg bcby bcbyg bccbg bcdbg bcfbg bcg bcgb bcgbg bcgg bchbg bchg bcnbg bcng bcvbg bcvg bcxbg bdbg bdcbg bfbg bfcbg bgb bgbg bgcbg bgg bhbg bhcbg bhg bnbg bncbg bng bvbbg bvbg bvcbg bvg bxbg bxcbg cbb cbbb cbbbb cbbbf cbbbg cbbbh cbbbn cbbbt cbbbv cbbby cbbc cbbcf cbbcg cbbcv cbbd cbbdf cbbdg cbbf cbbfb cbbfc cbbfd cbbff cbbfg cbbfh cbbfr cbbft cbbfv cbbfy cbbgb cbbgc cbbgd cbbgf cbbgg cbbgh cbbgj cbbgn cbbgr cbbgt cbbgu cbbgv cbbgy cbbh cbbhb cbbhf cbbhg cbbhh cbbhj cbbhn cbbht cbbhu cbbhv cbbhy cbbj cbbjg cbbjh cbbmg cbbn cbbnb cbbnf cbbng cbbnh cbbnt cbbnv cbbny cbbr cbbrf cbbrg cbbrt cbbt cbbtb cbbtf cbbtg cbbth cbbtr cbbtt cbbtv cbbty cbbu cbbug cbbuh cbbuy cbbv cbbvb cbbvc cbbvf cbbvg cbbvh cbbvt cbbvv cbbvy cbby cbbyb cbbyf cbbyg cbbyh cbbyt cbbyu cbbyv cbbyy cbcbg cbcg cbcvg cbdbg cbf cbfb cbfbg cbfg cbfgb cbfgg cbfvg cbg cbgb cbgbb cbgbf cbgbg cbgbh cbgbn cbgbt cbgbv cbgby cbgf cbgfb cbgfg cbgg cbggb cbggf cbggg cbggh cbggt cbggv cbggy cbgh cbghb cbghg cbgn cbgnb cbgng cbgt cbgtb cbgtg cbgv cbgvb cbgvg cbgy cbgyb cbgyg cbh cbhb cbhbb cbhbf cbhbg cbhbh cbhbt cbhbv cbhby cbhf cbhfg cbhg cbhgb cbhgf cbhgg cbhgh cbhgt cbhgv cbhgy cbhh cbhhg cbhjg cbhng cbht cbhtg cbhug cbhv cbhvg cbhy cbhyg cbjbg cbjg cbjhg cbjng cbmbg cbmg cbmng cbn cbnb cbnbb cbnbf cbnbg cbnbh cbnbt cbnbv cbnby cbnf cbnfg cbng cbngb cbngf cbngg cbngh cbngt cbngv cbngy cbnh cbnhg cbnjg cbnmg cbnng cbnt cbntg cbnv cbnvg cbny cbnyg cbt cbtb cbtbg cbtg cbtgb cbtgg cbubg cbug cbuhg cbv cbvb cbvbb cbvbf cbvbg cbvbh cbvbt cbvbv cbvby cbvcg cbvf cbvfg cbvg cbvgb cbvgf cbvgg cbvgh cbvgt cbvgv cbvgy cbvh cbvhg cbvng cbvt cbvtg cbvv cbvvg cbvy cbvyg cbxbg cby cbyb cbybg cbyg cbygb cbygg cbyhg ccbb ccbbb ccbbf ccbbg ccbbh ccbbt ccbbv ccbby ccbg ccbgb ccbgg ccbhg ccbng ccbvg ccgbg cchbg ccnbg ccvbg cdbb cdbbb cdbbf cdbbg cdbbh cdbbt cdbbv cdbby cdbg cdbgb cdbgg cdbhg cdbng cdbvg cdgbg cdhbg cdnbg cdvbg cebbg cfbb cfbbb cfbbf cfbbg cfbbh cfbbt cfbbv cfbby cfbg cfbgb cfbgg cfbhg cfbng cfbvg cfgbg cfhbg cfnbg cfvbg cgb cgbb cgbbb cgbbf cgbbg cgbbh cgbbt cgbbv cgbby cgbf cgbfg cgbg cgbgb cgbgf cgbgg cgbgh cgbgt cgbgv cgbgy cgbh cgbhg cgbng cgbt cgbtg cgbv cgbvg cgby cgbyg cgfbg cgg cggb cggbg cggg cghbg cghg cgnbg cgng cgtbg cgvbg cgvg cgybg chb chbb chbbb chbbf chbbg chbbh chbbt chbbv chbby chbf chbfg chbg chbgb chbgf chbgg chbgh chbgt chbgv chbgy chbh chbhg chbng chbt chbtg chbv chbvg chby chbyg chg chgb chgbg chgg chhbg chhg chjbg chnbg chng chubg chvbg chvg chybg cjbbg cjbg cjhbg cjnbg cmbbg cmbg cmnbg cnb cnbb cnbbb cnbbf cnbbg cnbbh cnbbt cnbbv cnbby cnbf cnbfg cnbg cnbgb cnbgf cnbgg cnbgh cnbgt cnbgv cnbgy cnbh cnbhg cnbng cnbt cnbtg cnbv cnbvg cnby cnbyg cng cngb cngbg cngg cnhbg cnhg cnjbg cnmbg cnnbg cnng cnvbg cnvg crbbg csbbg ctbbg ctbg ctgbg cubbg cubg cuhbg cvb cvbb cvbbb cvbbf cvbbg cvbbh cvbbt cvbbv cvbby cvbf cvbfg cvbg cvbgb cvbgf cvbgg cvbgh cvbgt cvbgv cvbgy cvbh cvbhg cvbng cvbt cvbtg cvbv cvbvg cvby cvbyg cvcbg cvfbg cvg cvgb cvgbg cvgg cvhbg cvhg cvnbg cvng cvvbg cvvg cxbb cxbbb cxbbf cxbbg cxbbh cxbbt cxbbv cxbby cxbg cxbgb cxbgg cxbhg cxbng cxbvg cxgbg cxhbg cxnbg cxvbg cybbg cybg cygbg cyhbg czbbg dbb dbbb dbbbg dbbf dbbfg dbbg dbbgb dbbgf dbbgg dbbgh dbbgt dbbgv dbbgy dbbh dbbhg dbbng dbbt dbbtg dbbv dbbvg dbby dbbyg dbcbg dbg dbgb dbgbg dbgg dbhbg dbhg dbnbg dbng dbvbg dbvg dcbb dcbbb dcbbf dcbbg dcbbh dcbbt dcbbv dcbby dcbg dcbgb dcbgg dcbhg dcbng dcbvg dcgbg dchbg dcnbg dcvbg ddbbg debbg dfbbg dgbbg dgbg dhbbg dhbg dnbbg dnbg drbbg dsbbg dvbbg dvbg dxbbg ebbg ecbbg edbbg fbb fbbb fbbbg fbbf fbbfg fbbg fbbgb fbbgf fbbgg fbbgh fbbgt fbbgv fbbgy fbbh fbbhg fbbng fbbt fbbtg fbbv fbbvg fbby fbbyg fbcbg fbg fbgb fbgbg fbgg fbhbg fbhg fbnbg fbng fbvbg fbvg fcbb fcbbb fcbbf fcbbg fcbbh fcbbt fcbbv fcbby fcbg fcbgb fcbgg fcbhg fcbng fcbvg fcgbg fchbg fcnbg fcvbg fdbbg ffbbg fgbbg fgbg fhbbg fhbg fnbbg fnbg frbbg ftbbg fvbbg fvbg fxbbg gbbg gbcbg gbg gcbbg gcbg gfbbg gvbbg hbbg hbcbg hbg hcbbg hcbg nbbg nbcbg nbg ncbbg ncbg rbbg rcbbg rdbbg rfbbg sbbg scbbg sdbbg sxbbg tbbg tcbbg tfbbg vbb vbbb vbbbg vbbf vbbfg vbbg vbbgb vbbgf vbbgg vbbgh vbbgt vbbgv vbbgy vbbh vbbhg vbbng vbbt vbbtg vbbv vbbvg vbby vbbyg vbcbg vbg vbgb vbgbg vbgg vbhbg vbhg vbnbg vbng vbvbg vbvg vcbb vcbbb vcbbf vcbbg vcbbh vcbbt vcbbv vcbby vcbg vcbgb vcbgg vcbhg vcbng vcbvg vcgbg vchbg vcnbg vcvbg vdbbg vfbbg vgbbg vgbg vhbbg vhbg vnbbg vnbg vvbbg vvbg vxbbg xbb xbbb xbbbg xbbf xbbfg xbbg xbbgb xbbgf xbbgg xbbgh xbbgt xbbgv xbbgy xbbh xbbhg xbbng xbbt xbbtg xbbv xbbvg xbby xbbyg xbcbg xbg xbgb xbgbg xbgg xbhbg xbhg xbnbg xbng xbvbg xbvg xcbb xcbbb xcbbf xcbbg xcbbh xcbbt xcbbv xcbby xcbg xcbgb xcbgg xcbhg xcbng xcbvg xcgbg xchbg xcnbg xcvbg xdbbg xfbbg xgbbg xgbg xhbbg xhbg xnbbg xnbg xsbbg xvbbg xvbg xxbbg xzbbg zbbg zcbbg zxbbg
-->
