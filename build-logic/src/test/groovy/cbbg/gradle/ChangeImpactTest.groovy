package cbbg.gradle

import groovy.json.JsonOutput
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import static org.junit.jupiter.api.Assertions.*

class ChangeImpactTest {
    private static final List<String> DEFAULT_MODERN_LOADERS = ['26.3-forge', '26.3-neoforge']

    @TempDir File root

    private static Map target(String loader, String group, String owner = null) {
        Map target = [id: "1-${loader}".toString(), minecraft: '1', loader: loader, java: 25,
                      renderer: loader == 'forge' ? 'legacy' : 'modern',
                      backends: ['opengl'], implemented: false]
        if (owner) {
            target.artifactOf = owner
        }
        else {
            target.buildProfile = loader
            target.sourceGroups = [group]
        }
        target
    }

    private static Map catalogData(boolean includeForge = true) {
        List targets = [target('fabric', 'adapters/fabric'),
                        target('quilt', null, '1-fabric')]
        if (includeForge) {
            targets << target('forge', 'adapters/forge')
        }
        [schema: 1, ciTargets: ['1-fabric'], targets: targets]
    }

    @Test
    void selectsSharedRuntimesAndConservativeChecks() {
        TargetCatalog catalog = new TargetCatalog(catalogData())
        assertEquals(['1-fabric', '1-quilt'],
                ChangeImpact.select(catalog, ['adapters/fabric/src/A.java']).targets)
        assertEquals(['1-fabric', '1-quilt'],
                ChangeImpact.select(catalog, ['renderers/modern/A.java']).targets)
        assertEquals(['1-fabric', '1-quilt'],
                ChangeImpact.select(catalog, ['build-config/fabric/build.gradle']).targets)
        assertEquals(['1-fabric', '1-forge', '1-quilt'],
                ChangeImpact.select(catalog, ['adapters/fabric-other/A.java']).targets)
        assertTrue(ChangeImpact.select(catalog, ['core/src/A.java']).checks.contains('core-java-8-17-21-25'))
        assertEquals(['documentation', 'publication'],
                ChangeImpact.select(catalog, ['README.md', 'build-config/publishing/release.gradle']).checks)
        assertEquals([], ChangeImpact.select(catalog, []).targets)
        for (String path : ['', '../A', '/A', 'dir\\A']) {
            assertThrows(IllegalArgumentException) { ChangeImpact.select(catalog, [path]) }
        }
        Map plan = ChangeImpact.ci(catalog, ChangeImpact.select(catalog, ['core/src/A.java']))
        assertEquals(['1-fabric'], plan.matrix.include*.id)
        assertTrue(plan.build)
        assertTrue(plan.core)
        assertFalse(ChangeImpact.ci(catalog, ChangeImpact.select(catalog, ['README.md'])).build)
        assertEquals(['publication'], ChangeImpact.select(catalog,
                ['build-logic/src/main/groovy/cbbg/gradle/Publication.groovy']).checks)
    }

    @Test
    void undeclaredSourcesCannotExcludeTargets() {
        Map data = catalogData()
        data.targets.find { it.id == '1-forge' }.remove('sourceGroups')
        assertEquals(['1-fabric', '1-forge', '1-quilt'],
                ChangeImpact.select(new TargetCatalog(data), ['adapters/fabric/A.java']).targets)
    }

    @Test
    void selectsVersionSpecificBuildsIncludingNonDefaultLoaders() {
        TargetCatalog catalog = TargetCatalog.read(new File('../targets.json'))
        assertEquals(['26.3-fabric', '26.3-forge', '26.3-neoforge'], ChangeImpact.ci(catalog,
                ChangeImpact.select(catalog, ['renderers/renderpearl/src/main/java/com/qb20nh/cbbg/render/FloatAttachments.java'], true))
                .matrix.include*.id)
        for (String version : ['26.2', '26.1']) {
            String adapter = version == '26.2' ? 'fabric' : 'minecraft'
            String path = "adapters/${adapter}/${version}/src/main/java/com/qb20nh/cbbg/mixin/ScreenshotMixin.java"
            List owners = ChangeImpact.ci(catalog, ChangeImpact.select(catalog, [path], true)).matrix.include*.id
            assertTrue(owners.contains(version + '-fabric'), path)
            assertFalse(owners.any { it.startsWith('26.3-') }, path)
        }
        // Exercise an implemented loader even when it is outside the representative matrix.
        catalog.data.ciTargets.remove('26.3-neoforge')
        [
            'runtime-locks/26.3-neoforge-mods.json': '26.3-neoforge',
            'adapters/neoforge/26.3/src/packagedSmoke/java/com/qb20nh/cbbg/parity/neoforge/DebugProfiles.java': '26.3-neoforge',
            'adapters/neoforge/26.3/src/main/resources/META-INF/neoforge.mods.toml': '26.3-neoforge',
            'adapters/forge/26.3/src/main/resources/META-INF/mods.toml': '26.3-forge'
        ].each { String path, String id ->
            Map plan = ChangeImpact.ci(catalog, ChangeImpact.select(catalog, [path], true))
            assertTrue(id in plan.matrix.include*.id, path)
            assertFalse(plan.matrix.include.any { it.id.endsWith('-fabric') }, path)
            assertFalse(plan.core, path)
        }
    }

    @Test
    void directSelectionIncludesRuntimeAliasesWithoutBuildingTwice() {
        TargetCatalog catalog = TargetCatalog.read(new File('../targets.json'))
        catalog.data.targets.findAll { it.id in ['1.18.2-fabric', '1.18.2-quilt'] }.each { it.implemented = true }
        String path = 'build-config/fabric-classic/src/1.18.2/java/com/qb20nh/cbbg/parity/FabricSmokePlatform.java'
        List rows = ChangeImpact.ci(catalog, ChangeImpact.select(catalog, [path], true)).matrix.include
        assertEquals(['1.18.2-fabric'], rows*.id)
        assertEquals(['1.18.2-fabric', '1.18.2-quilt'], rows.first().runtimeTargets)
    }

    @Test
    void promotionAndRenameIncludeBothOwnersEvenWhenNotDefaults() {
        git('init')
        Map data = catalogData()
        write('targets.json', JsonOutput.toJson(data))
        write('adapters/forge/F.java', 'old')
        git('add', '.')
        git('commit', '-m', 'base')
        String base = git('rev-parse', 'HEAD')
        data.targets.find { it.id == '1-forge' }.implemented = true
        write('targets.json', JsonOutput.toJson(data))
        write('build-logic/src/main/groovy/cbbg/gradle/FabricCandidateAcceptance.groovy', 'tooling')
        git('add', '.')
        git('commit', '-m', 'promote')
        TargetCatalog catalog = new TargetCatalog(data)
        Map plan = ChangeImpact.ci(catalog, ChangeImpact.compare(root, base, 'HEAD', true))
        assertEquals(['1-forge'], plan.matrix.include*.id)
        assertTrue(plan.tooling)
        assertFalse(plan.core)
        base = git('rev-parse', 'HEAD')
        write('adapters/fabric/F.java', 'old')
        git('rm', 'adapters/forge/F.java')
        git('add', '.')
        git('commit', '-m', 'rename')
        plan = ChangeImpact.ci(catalog, ChangeImpact.compare(root, base, 'HEAD', true))
        assertEquals(['1-fabric', '1-forge'], plan.matrix.include*.id)
        assertEquals(['1-fabric'], ChangeImpact.ci(catalog, ChangeImpact.select(catalog,
                ['unknown/path'], true)).matrix.include*.id)
    }

    @Test
    void includesFilteredSharedSourcesOnlyWhereConsumed() {
        TargetCatalog catalog = TargetCatalog.read(new File('../targets.json'))
        Map<String, List<String>> cases = [
                'build-config/legacy-netty/src/main/java/com/qb20nh/cbbg/dev/LegacyPacketBuffer.java':
                        ['1.7.10-legacy-fabric', '1.7.10-forge'],
                'renderers/renderpearl/src/gametest/java/com/qb20nh/cbbg/gametest/mixin/ScenarioProgressMixin.java':
                        ['1.21.11-fabric', '26.1-fabric', '26.2-fabric', '26.3-fabric'],
                'renderers/modern/src/main/java/com/qb20nh/cbbg/render/Rgba8Capture.java':
                        ['26.2-fabric', '26.3-fabric'] + DEFAULT_MODERN_LOADERS,
                'adapters/fabric/shared/src/main/java/com/qb20nh/cbbg/render/stbn/STBNLoader.java':
                        ['1.20.1-fabric', '1.20.1-forge', '1.21.1-fabric', '1.21.11-fabric', '26.1-fabric', '26.3-fabric'] + DEFAULT_MODERN_LOADERS,
                'adapters/fabric/shared/src/gametest/java/com/qb20nh/cbbg/gametest/ClientTestAccess.java': [],
                'src/main/resources/assets/cbbg/icon.png': ['1.20.1-fabric', '1.20.1-forge', '1.21.1-fabric', '1.21.11-fabric', '26.1-fabric', '26.2-fabric', '26.3-fabric'] + DEFAULT_MODERN_LOADERS,
                'renderers/renderpearl/src/processedGametest/java/com/qb20nh/cbbg/gametest/ReleaseLifecycleGameTest.java':
                        ['26.3-fabric'],
                'renderers/renderpearl/src/processedGametest/java/com/qb20nh/cbbg/gametest/PackagedShaderFailure.java':
                        ['26.3-fabric', '26.3-neoforge'],
                'renderers/renderpearl/src/processedGametest/java/com/qb20nh/cbbg/gametest/PackagedReadback.java':
                        ['26.3-fabric'] + DEFAULT_MODERN_LOADERS,
                'libraries/fabric/src/gpu/resources/assets/cbbg/shaders/core/cbbg_dither.fsh': ['1.21.11-fabric', '26.1-fabric'],
                'libraries/fabric/src/blaze-gpu-format/resources/assets/cbbg/shaders/core/cbbg_dither.fsh': ['26.2-fabric', '26.3-fabric'] + DEFAULT_MODERN_LOADERS
        ]
        cases.each { String path, List<String> ids ->
            assertEquals(ids,
                    ChangeImpact.ci(catalog, ChangeImpact.select(catalog, [path], true)).matrix.include*.id, path)
        }
        assertEquals(['1.21.1-fabric', '1.21.11-fabric', '26.1-fabric', '26.3-fabric'] + DEFAULT_MODERN_LOADERS,
                ChangeImpact.ci(catalog, ChangeImpact.select(catalog,
                        ['renderers/renderpearl/src/main/java/com/qb20nh/cbbg/render/FloatAttachments.java'])).matrix.include*.id)
    }

    @Test
    void graphSubmissionRefreshesEveryAffectedBuildWithoutChangingPullRequestSelection() {
        TargetCatalog catalog = TargetCatalog.read(new File('../targets.json'))
        Map report = ChangeImpact.select(catalog,
                ['build-config/forge-classic/build.gradle', 'build-config/neoforge-modern/settings.gradle'], true)
        List expected = catalog.data.targets.findAll {
            it.implemented && !it.artifactOf && it.buildProfile in ['forge-classic', 'neoforge-modern']
        }*.id
        assertEquals(['1.20.1-forge', '26.3-neoforge'], ChangeImpact.ci(catalog, report).matrix.include*.id)
        assertEquals(expected.sort(), ChangeImpact.ci(catalog, report, true).matrix.include*.id.sort())
        assertEquals(['1.20.1-forge', '26.3-neoforge'], ChangeImpact.ci(catalog, report).matrix.include*.id)
        Map wrapper = ChangeImpact.select(catalog, ['build-config/forge-classic/gradle/wrapper/gradle-wrapper.properties'], true)
        assertEquals(expected.findAll { it.endsWith('-forge') },
                ChangeImpact.ci(catalog, wrapper, true).matrix.include*.id.sort())
    }

    @Test
    void sharedGraphChangesRefreshOwnersOnceAndOrdinaryEditsKeepTheirExistingMatrix() {
        TargetCatalog catalog = TargetCatalog.read(new File('../targets.json'))
        List expected = catalog.data.targets.findAll { it.implemented && !it.artifactOf }*.id.sort()
        for (String path : ['<initial-push>', 'core/build.gradle', 'libraries/utilities/build.gradle',
                            'build-config/game-classpaths.gradle', 'gradle/dependency-sbom.init.gradle',
                            'gradle/wrapper/gradle-wrapper.properties',
                            'build-logic/src/main/groovy/cbbg/gradle/ChangeImpact.groovy']) {
            Map change = ChangeImpact.select(catalog, [path], true)
            Map report = change + [after: change.changes, changes: []]
            List rows = ChangeImpact.ci(catalog, report, true).matrix.include
            assertEquals(expected, rows*.id.sort(), path)
            assertTrue(rows.containsAll(ChangeImpact.ci(catalog, report).matrix.include), path)
        }
        for (String path : ['core/src/main/java/Example.java', 'README.md',
                            'build-config/forge-classic/src/main/java/Example.java']) {
            Map report = ChangeImpact.select(catalog, [path], true)
            assertEquals(ChangeImpact.ci(catalog, report), ChangeImpact.ci(catalog, report, true), path)
        }
    }

    @Test
    void developmentToolingSkipsTargetBuildsWithoutNarrowingReleaseChecks() {
        TargetCatalog catalog = TargetCatalog.read(new File('../targets.json'))
        for (String path : ['scripts/fabric_dependency_lock.py', 'runtime-locks/26.2-fabric-mods.json',
                '.github/workflows/codeql.yml', '.github/workflows/actions.lock',
                '.github/workflows/dependabot-major-batch.yml', '.github/workflows/dependabot-major-batch-signal.yml',
                '.github/workflows/verify-actions-lock.yml', 'build-logic/src/test/groovy/cbbg/gradle/ChangeImpactTest.groovy']) {
            Map report = ChangeImpact.select(catalog, [path], true)
            assertFalse(ChangeImpact.ci(catalog, report).build, path)
            assertFalse(ChangeImpact.ci(catalog, report).core, path)
            assertTrue(ChangeImpact.ci(catalog, ChangeImpact.select(catalog, [path])).build, path)
        }
        Map mixed = ChangeImpact.ci(catalog, ChangeImpact.select(catalog,
                ['.github/workflows/actions.lock', 'gradle.properties'], true))
        assertTrue(mixed.build)
        assertTrue(mixed.tooling)
        for (String path : ['.github/workflows/gradle.yml', 'gradle.properties', 'build-config/shared-code.gradle',
                'build-logic/src/main/groovy/cbbg/gradle/QualityPlugin.groovy', 'unknown/file',
                '.github/new-build-config.gradle', 'scripts/generated-shader.py']) {
            assertEquals(['1.20.1-fabric', '1.20.1-forge', '1.21.1-fabric', '1.21.11-fabric', '26.1-fabric',
                          '26.2-fabric', '26.3-fabric'] + DEFAULT_MODERN_LOADERS,
                    ChangeImpact.ci(catalog, ChangeImpact.select(catalog, [path], true)).matrix.include*.id, path)
        }
    }

    @Test
    void developmentCatalogChangesSelectOnlyChangedArtifacts() {
        git('init')
        Map data = catalogData()
        data.ciTargets << '1-forge'
        write('targets.json', JsonOutput.toJson(data))
        git('add', '.')
        git('commit', '-m', 'base')
        String base = git('rev-parse', 'HEAD')
        data.targets.find { it.id == '1-fabric' }.dependencies = [loader: 'new']
        write('targets.json', JsonOutput.toJson(data))
        git('add', '.')
        git('commit', '-m', 'head')
        Map report = ChangeImpact.compare(root, base, 'HEAD', true)
        assertEquals(['1-fabric', '1-quilt'], report.targets)
        assertEquals(['1-fabric'], ChangeImpact.ci(new TargetCatalog(data), report).matrix.include*.id)
        assertFalse(ChangeImpact.ci(new TargetCatalog(data), report).core)
        assertEquals(['1-fabric', '1-forge', '1-quilt'], ChangeImpact.compare(root, base, 'HEAD').targets)
    }

    @Test
    void onlyDocumentationAndEmptyChangesCanSkipTooling() {
        TargetCatalog catalog = TargetCatalog.read(new File('../targets.json'))
        for (List<String> paths : [[], ['README.md', 'CONTRIBUTING.md', 'docs/multiversion-plan.md']]) {
            assertEquals(false, ChangeImpact.ci(catalog, ChangeImpact.select(catalog, paths, true)).tooling)
        }
        for (List<String> paths : [['README.md', 'targets.json'], ['unknown/file'],
                                  ['core/src/test/java/ConfigTest.java'], ['.github/workflows/dev.yml']]) {
            assertEquals(true, ChangeImpact.ci(catalog, ChangeImpact.select(catalog, paths, true)).tooling)
        }
    }

    @Test
    void coreUnitTestsNeedCoreJobsButSharedGameTestSupportNeedsTargetBuilds() {
        TargetCatalog catalog = TargetCatalog.read(new File('../targets.json'))
        for (String path : ['core/src/test/java/ConfigTest.java', 'core/rendering/src/test/resources/input.png']) {
            Map plan = ChangeImpact.ci(catalog, ChangeImpact.select(catalog, [path], true))
            assertFalse(plan.build, path)
            assertTrue(plan.core, path)
        }
        Map plan = ChangeImpact.ci(catalog,
                ChangeImpact.select(catalog, ['core/src/testSupport/java/com/qb20nh/cbbg/reference/DitherReference.java'], true))
        assertTrue(plan.build)
        assertTrue(plan.core)
    }

    @Test
    void developmentCatalogChangesIncludeNewCiTargetsButIgnoreOrdering() {
        git('init')
        Map data = catalogData()
        write('targets.json', JsonOutput.toJson(data))
        git('add', '.')
        git('commit', '-m', 'base')
        String base = git('rev-parse', 'HEAD')
        data.ciTargets << '1-forge'
        write('targets.json', JsonOutput.toJson(data))
        git('add', '.')
        git('commit', '-m', 'enable forge')
        Map report = ChangeImpact.compare(root, base, 'HEAD', true)
        assertEquals(['1-forge'], report.targets)
        base = git('rev-parse', 'HEAD')
        data.ciTargets.reverse(true)
        data.targets.reverse(true)
        write('targets.json', JsonOutput.toJson(data))
        git('add', '.')
        git('commit', '-m', 'reorder')
        assertEquals([], ChangeImpact.compare(root, base, 'HEAD', true).targets)
    }

    @Test
    void baselineBeforeCatalogCreationSelectsAllCurrentTargets() {
        git('init')
        write('README.md', 'Existing mod')
        git('add', '.')
        git('commit', '-m', 'base')
        String base = git('rev-parse', 'HEAD')
        write('targets.json', JsonOutput.toJson(catalogData()))
        git('add', '.')
        git('commit', '-m', 'head')

        Map report = ChangeImpact.compare(root, base, 'HEAD')
        assertEquals(['1-fabric', '1-forge', '1-quilt'], report.targets)
        assertTrue(report.checks.contains('core-java-8-17-21-25'))
        assertTrue(ChangeImpact.ci(new TargetCatalog(catalogData()), report).build)

        write('targets.json', '{invalid')
        git('add', '.')
        git('commit', '-m', 'invalid catalog')
        String invalid = git('rev-parse', 'HEAD')
        write('targets.json', JsonOutput.toJson(catalogData()))
        git('add', '.')
        git('commit', '-m', 'valid catalog')
        assertThrows(com.google.gson.stream.MalformedJsonException) {
            ChangeImpact.compare(root, invalid, 'HEAD')
        }
    }

    @Test
    void comparesBothCatalogsAndBothSidesOfRename() {
        git('init')
        write('targets.json', JsonOutput.toJson(catalogData()))
        write('adapters/forge/Old.java', 'class Old {}')
        git('add', '.')
        git('commit', '-m', 'base')
        String base = git('rev-parse', 'HEAD')
        write('targets.json', JsonOutput.toJson(catalogData(false)))
        new File(root, 'adapters/fabric').mkdirs()
        git('mv', 'adapters/forge/Old.java', 'adapters/fabric/New.java')
        git('add', '.')
        git('commit', '-m', 'head')
        Map report = ChangeImpact.compare(root, base, 'HEAD')
        assertEquals(['1-fabric', '1-forge', '1-quilt'], report.targets)
        assertTrue(report.before*.path.contains('adapters/forge/Old.java'))
        assertTrue(report.after*.path.contains('adapters/fabric/New.java'))
        assertEquals(40, report.head.length())
        assertThrows(IllegalArgumentException) { ChangeImpact.compare(root, '--bad', 'HEAD') }
    }

    @Test
    void hotfixRequiresReleasedAffectedTargetsAndCompleteSharedArtifactSelection() {
        git('init')
        Map baseline = catalogData()
        write('targets.json', JsonOutput.toJson(baseline))
        write('adapters/fabric/Old.java', 'class Old {}')
        git('add', '.')
        git('commit', '-m', 'base')
        String base = git('rev-parse', 'HEAD')
        write('adapters/fabric/Old.java', 'class New {}')
        git('add', '.')
        git('commit', '-m', 'head')
        File manifest = candidate('candidate.json', base, baseline, ['1-fabric', '1-quilt'])
        assertTrue(assertThrows(IllegalArgumentException) {
            ChangeImpact.hotfix(root, 'HEAD', [manifest], ['1-fabric'])
        }.message.contains('Same-artifact'))
        Map result = ChangeImpact.hotfix(root, 'HEAD', [manifest], ['1-fabric', '1-quilt'])
        assertEquals(['1-fabric', '1-quilt'], result.requiredTargets)
        assertEquals(base, result.baselines[0].base)
        assertThrows(IllegalArgumentException) {
            ChangeImpact.hotfix(root, 'HEAD', [manifest, manifest], ['1-fabric', '1-quilt'])
        }
        assertThrows(IllegalArgumentException) {
            ChangeImpact.hotfix(root, 'HEAD', [manifest], ['unknown'])
        }
    }

    @Test
    void hotfixRejectsRemovedReleasedTarget() {
        git('init')
        Map baseline = catalogData()
        write('targets.json', JsonOutput.toJson(baseline))
        write('adapters/forge/Old.java', 'class Old {}')
        git('add', '.')
        git('commit', '-m', 'base')
        String base = git('rev-parse', 'HEAD')
        File manifest = candidate('prior.json', base, baseline, ['1-forge'])
        write('targets.json', JsonOutput.toJson(catalogData(false)))
        git('rm', 'adapters/forge/Old.java')
        git('add', '.')
        git('commit', '-m', 'head')
        assertTrue(assertThrows(IllegalArgumentException) {
            ChangeImpact.hotfix(root, 'HEAD', [manifest], ['1-fabric'])
        }.message.contains('omitted'))
    }

    private File candidate(String name, String commit, Map catalog, List<String> ids) {
        File file = new File(root, name)
        file.text = JsonOutput.toJson([schema: 2, release: 'v1.0.0', commit: commit,
                catalog_sha256: CandidateFiles.canonicalHash(catalog),
                selected_targets: ids, targets: ids.collect { [id: it] }])
        file
    }

    private void write(String name, String content) {
        File file = new File(root, name)
        file.parentFile.mkdirs()
        file.text = content
    }

    private String git(String... args) {
        Process process = new ProcessBuilder(['git', '-c', 'user.name=Test',
                '-c', 'user.email=test@example.invalid', '-c', 'commit.gpgsign=false'] + args.toList())
                .directory(root).start()
        ByteArrayOutputStream output = new ByteArrayOutputStream()
        ByteArrayOutputStream errors = new ByteArrayOutputStream()
        process.waitForProcessOutput(output, errors)
        assertEquals(0, process.exitValue(), errors.toString('UTF-8'))
        output.toString('UTF-8').trim()
    }
}
