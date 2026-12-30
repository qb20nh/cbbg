package cbbg.gradle

import org.gradle.api.GradleException

/** Reviewed, per-release smoke results. These never add supported build targets. */
class CoincidentalCompatibility {
    private static final Map LABELS = [fabric: 'Fabric', quilt: 'Quilt', 'legacy-fabric': 'Legacy Fabric',
                                       forge: 'Forge', neoforge: 'NeoForge']

    static List<Map> read(File source, ReleaseIdentity identity, Collection<Map> targets) {
        if (identity.product != 'cbbg') return []
        File file = new File(source, "runtime-locks/coincidental/${identity.version}.json")
        if (!file.exists()) return []
        Object entries = CandidateFiles.read(file)
        if (!(entries instanceof List)) throw new GradleException('Invalid coincidental compatibility list')
        Set seen = []
        List<Map> results = []
        for (def entry : entries) {
            if (!(entry instanceof Map) || !(entry.minecraft instanceof String) ||
                    !(entry.minecraft ==~ /[0-9]+(\.[0-9]+)+/) || !(entry.target instanceof String) ||
                    !(entry.artifact_sha256 ==~ /[0-9a-f]{64}/) || !(entry.receipt_sha256 ==~ /[0-9a-f]{64}/)) {
                throw new GradleException('Invalid coincidental compatibility result')
            }
            Map runtime = targets.find { it.id == entry.target }
            if (runtime == null) continue
            if (targets.any { it.minecraft == entry.minecraft && it.loader == runtime.loader }) {
                throw new GradleException('Minecraft ' + entry.minecraft + ' is already supported on ' + runtime.loader)
            }
            if (!seen.add([entry.minecraft, runtime.loader])) {
                throw new GradleException('Duplicate coincidental compatibility result for ' + entry.minecraft)
            }
            results.add([owner: runtime.artifactOf ?: runtime.id, loader: runtime.loader,
                         minecraft: entry.minecraft, sha256: entry.artifact_sha256])
        }
        results
    }

    static void verifyCandidate(File source, CandidateManifest candidate) {
        Collection<Map> targets = candidate.specifications.values()
        List<Map> tests = read(source, candidate.identity, targets)
        tests.groupBy { it.owner }.each { owner, results ->
            Map record = candidate.records[owner]
            List<Map> family = targets.findAll { (it.artifactOf ?: it.id) == owner } as List
            List loaders = Publication.installMetadata(family, record.client_tests.runtime_locks).loaders
            versions(family, record.artifact, loaders, results)
        }
    }

    static String footnote(List<Map> results) {
        if (!results) return ''
        List lines = results.groupBy { it.loader }.collect { loader, tests ->
            List<String> games = tests*.minecraft
            String names = games.size() == 1 ? games.first() : games.init().join(', ') + ' and ' + games.last()
            'Minecraft ' + names + ' on ' + LABELS[loader]
        }
        String status = results.size() == 1 ? 'This combination worked in testing but isn’t officially supported.' :
                'These combinations worked in testing but aren’t officially supported.'
        '\n\n**Also tested** · ' + lines.join(' · ') + '\\*\n\n\\* ' + status + ' Future updates may stop working.'
    }

    static List<String> versions(List<Map> runtimes, Map artifact, List<String> loaders, List<Map> tests) {
        if (tests.any { it.sha256 != artifact.sha256 }) {
            throw new GradleException('Coincidental compatibility was tested with a different JAR')
        }
        List<String> supported = runtimes.collect { it.minecraft }.unique()
        // A file listing has one set of loaders and one set of game versions.
        for (String game : tests*.minecraft.unique()) {
            List covered = (runtimes + tests).findAll { it.minecraft == game }*.loader
            if (!covered.containsAll(loaders)) {
                throw new GradleException('Missing loader test for Minecraft ' + game)
            }
            if (!supported.contains(game)) supported.add(game)
        }
        supported
    }
}
