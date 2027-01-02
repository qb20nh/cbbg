package cbbg.gradle

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.GradleException
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import static org.junit.jupiter.api.Assertions.*
import static org.junit.jupiter.api.Assumptions.assumeFalse

class CodeqlScanTest {
    @TempDir File directory

    private static Map catalog() {
        new JsonSlurper().parse(new File(System.getProperty('cbbg.repository'), 'targets.json')) as Map
    }

    private static Map<String, Map> expectedOwners(Map data) {
        Set ids = (data.ciTargets + ['26.2-fabric']) as Set
        Map byId = data.targets.collectEntries { [(it.id): it] }
        data.targets.findAll { it.implemented || ids.contains(it.id) }.collectEntries { target ->
            String owner = target.artifactOf ?: target.id
            [(owner): byId[owner]]
        }
    }

    private static void disableArtifact(Map data, String owner) {
        data.targets.findAll { it.id == owner || it.artifactOf == owner }.each { target ->
            data.ciTargets.remove(target.id)
            target.implemented = false
        }
    }

    @Test
    void coversArtifactOwnersAndPreservesHistoricalCategory() {
        Map data = catalog()
        Set owners = expectedOwners(data).keySet()
        List<Map> rows = CodeqlScan.targets(new TargetCatalog(data), '26.2-fabric')
        assertEquals(owners, rows*.id as Set)
        assertEquals(owners.size(), rows.size())
        assertEquals('/language:java-kotlin', rows.find { it.id == '26.2-fabric' }.category)
        assertEquals('/language:java-kotlin/target:26.1-fabric', rows.find { it.id == '26.1-fabric' }.category)
        assertEquals(owners.size(), rows*.category.toSet().size())
        disableArtifact(data, '26.2-fabric')
        assertFalse(CodeqlScan.targets(new TargetCatalog(data), '')*.id.contains('26.2-fabric'))
        assertEquals(rows, CodeqlScan.targets(new TargetCatalog(data), '26.2-fabric'))
    }

    @Test
    void includesNewImplementedOwnersEvenOutsideCiSelection() {
        for (String id : ['1.21.11-fabric', '1.12.2-legacy-fabric', '1.7.10-legacy-fabric']) {
            Map data = catalog()
            disableArtifact(data, id)
            assertFalse(CodeqlScan.targets(new TargetCatalog(data), '26.2-fabric')*.id.contains(id))
            Map target = data.targets.find { it.id == id }
            target.implemented = true
            Map scan = CodeqlScan.targets(new TargetCatalog(data), '26.2-fabric').find { it.id == id }
            assertEquals(target.buildProfile, scan.buildProfile)
        }
        assertThrows(IllegalArgumentException) {
            CodeqlScan.targets(new TargetCatalog(catalog()), 'unknown')
        }
    }

    @Test
    void batchesEveryOwnerOnceAndKeepsForgePreparationDistributed() {
        Map data = catalog()
        def catalog = new TargetCatalog(data)
        List<List<String>> batches = CodeqlScan.batches(CodeqlScan.targets(catalog, '26.2-fabric'))
        assertEquals(expectedOwners(data).keySet().sort(), batches.flatten().sort())
        assertEquals(4, batches.size())
        Map byId = catalog.select().collectEntries { [(it.id): it] }
        def weights = batches.collect { batch -> batch.sum { CodeqlScan.cost(byId[it]) } }
        assertTrue(weights.max() - weights.min() <= 3, weights.toString())
        List<Map> rows = CodeqlScan.targets(catalog, '26.2-fabric')
        List<List<String>> stacked = CodeqlScan.batches(rows, 2)
        assertEquals(2, stacked.size())
        assertEquals(batches.flatten().sort(), stacked.flatten().sort())
        assertThrows(GradleException) { CodeqlScan.batches(rows, 0) }
        assertThrows(GradleException) { CodeqlScan.batches(rows, 7) }
        assertTrue(batches*.size().max() - batches*.size().min() <= 1)
        assertTrue(batches.every { batch -> batch.count { byId[it].buildProfile == 'forge-legacy' } <= 1 })
        assertTrue(batches.every { batch -> batch.count { byId[it].buildProfile == 'forge-classic' } == 1 })
        def forgeCounts = batches.collect { batch ->
            catalog.select(batch.join(',')).count { it.buildProfile == 'forge-modern' }
        }
        assertTrue(forgeCounts.max() - forgeCounts.min() <= 1)
    }

    @Test
    void rejectsMissingBatch() {
        def gradle = runner(fixture())
        assertTrue(gradle.withArguments(gradle.arguments + ['-PcodeqlBatch=77']).buildAndFail()
                .output.contains('Invalid CodeQL batch number'))
    }

    private File fixture(String failure = '') {
        assumeFalse(System.getProperty('os.name').toLowerCase(Locale.ROOT).contains('windows'))
        File root = new File(directory, "repo with 'quotes")
        root.mkdirs()
        new File(root, 'settings.gradle').text = "rootProject.name = 'codeql-test'\n"
        new File(root, 'build.gradle').text = "plugins { id 'cbbg.targets' }\n"
        Map data = catalog()
        new File(root, 'targets.json').text = JsonOutput.toJson(data)
        for (String profile : expectedOwners(data).values()*.buildProfile.toSet()) {
            File build = new File(root, 'build-config/' + profile + '/build.gradle')
            build.parentFile.mkdirs()
            build.text = ''
        }
        File wrapper = new File(root, 'gradlew')
        wrapper.text = '''#!/usr/bin/env python3
import json, os, pathlib, sys, time
args = sys.argv[1:]
if 'PARALLEL' and 'compileJava' in args and '--dry-run' not in args:
    assert '-XX:TieredStopAtLevel=1' in os.environ['JAVA_TOOL_OPTIONS'].split()
    cpus = os.sched_getaffinity(0)
    assert len(cpus) == 1 and '--max-workers=1' in args
    root = pathlib.Path.cwd()
    shared = pathlib.Path(os.environ['SCAN_TEST'])
    print('partial-', end='', flush=True)
    (shared / ('started-' + root.name)).write_text(str(next(iter(cpus))))
    for _ in range(200):
        if len(list(shared.glob('started-*'))) >= 4:
            break
        time.sleep(0.05)
    else:
        sys.exit('Four independent builds did not overlap')
    print(root.name)
    print('tail-' + root.name, end='', file=sys.stderr)
    (root / 'exclusive-output').touch(exist_ok=False)
with open('gradle.jsonl', 'a') as log:
    log.write(json.dumps({'args': args, 'java': os.environ.get('JAVA_HOME')}) + '\\n')
if ('--dry-run' in args and 'FAIL_PREPARE') or (':compilePatchedMcJava' in args and 'FAIL_SDK'):
    sys.exit(9)
'''.replace('PARALLEL', failure == 'parallel' ? 'yes' : '').replace('FAIL_PREPARE', failure == 'prepare' ? 'yes' : '')
                .replace('FAIL_SDK', failure == 'sdk' ? 'yes' : '')
        assertTrue(wrapper.setExecutable(true))
        File cli = new File(root, 'fake-codeql')
        cli.text = '''#!/usr/bin/env python3
import json, os, pathlib, subprocess, sys, time
root = pathlib.Path(__file__).parent
args = sys.argv[1:]
with (root / 'calls.jsonl').open('a') as log:
    log.write(json.dumps({'args': args, 'java': os.environ.get('JAVA_HOME')}) + '\\n')
if args[1] == 'init':
    if 'FAIL_FIRST':
        try:
            (root / 'first-init').touch(exist_ok=False)
        except FileExistsError:
            time.sleep(1)
        else:
            sys.exit(7)
    database = pathlib.Path(args[2])
    database.mkdir(parents=True)
elif args[1] == 'trace-command':
    subprocess.run(args[4:], check=True)
elif args[1] == 'analyze':
    if pathlib.Path(args[2]).name == 'FAILURE':
        sys.exit(7)
    output = pathlib.Path(next(a.split('=', 1)[1] for a in args if a.startswith('--output=')))
    category = next(a.split('=', 1)[1] for a in args if a.startswith('--sarif-category='))
    if 'WRONG_CATEGORY':
        category = '/wrong'
    output.write_text(json.dumps({'version': '2.1.0', 'runs': [{
        'automationDetails': {'id': category + '/'},
        'tool': {'driver': {'name': 'CodeQL', 'rules': [{'id': 'java/example'}]}},
        'results': [{'ruleId': 'java/example', 'message': {'text': 'fixture finding'},
                     'partialFingerprints': {'primaryLocationLineHash': 'fixture'}}]
    }]}))
'''.replace('FAIL_FIRST', failure == 'first' ? 'yes' : '').replace('FAILURE', failure == 'command' ? '26.3-fabric' : '')
                .replace('WRONG_CATEGORY', failure == 'category' ? 'yes' : '')
        assertTrue(cli.setExecutable(true))
        root
    }

    private GradleRunner runner(File root) {
        GradleRunner.create().withProjectDir(root).withPluginClasspath().withArguments(
                'codeqlScan', '-PcodeqlExecutable=' + new File(root, 'fake-codeql').absolutePath,
                '-PcodeqlLegacyTarget=26.2-fabric', '--offline', '--stacktrace')
    }

    @Test
    void validatesLinuxAffinityBeforeSchedulingWorkers() {
        assertEquals([1, 3, 4, 5, 9], CodeqlScan.allowedCpus(['Name: java', 'Cpus_allowed_list: 1,3-5,9']))
        for (String line : ['Name: java', 'Cpus_allowed_list:', 'Cpus_allowed_list: 0-,1']) {
            assertThrows(GradleException) { CodeqlScan.allowedCpus([line]) }
        }
    }

    @Test
    void onlyMavenizerBuildsWaitForThePreviousForgeTrace() {
        def queue = new CodeqlScan.BatchQueue()
        def first = [target: [id: '26.2-forge', buildProfile: 'forge-modern']]
        def second = [target: [id: '26.3-forge', buildProfile: 'forge-modern']]
        def independent = [target: [id: '26.2-fabric', buildProfile: 'fabric-upstream']]
        queue.targets.addAll([first, second, independent])
        assertSame(first, queue.poll())
        assertSame(independent, queue.poll())
        assertNull(queue.poll())
        queue.forgeTraced()
        assertSame(second, queue.poll())
        assertTrue(queue.targets.empty)
    }

    @Test
    void failureStopsOtherWorkersFromTakingMoreTargets() {
        assumeFalse(!new File('/proc/self/status').isFile() || Runtime.runtime.availableProcessors() < 2)
        File root = fixture('first')
        assertEquals(0, new ProcessBuilder('git', 'init', '-q').directory(root).start().waitFor())
        assertEquals(0, new ProcessBuilder('git', 'add', '.').directory(root).start().waitFor())
        def gradle = runner(root)
        def result = gradle.withArguments(gradle.arguments + ['--max-workers=2', '-PcodeqlBatch=1', '-PcodeqlParallel=true']).buildAndFail()
        def calls = new File(root, 'calls.jsonl').readLines().collect { new JsonSlurper().parseText(it).args }
        assertTrue(calls.count { it[1] == 'init' } in 1..2)
        assertTrue(result.output.contains('CodeQL batch 1 stopped assigning targets after failure in '))
        assertTrue(result.output.contains('exit value 7'))
    }

    @Test
    void runsFourIndependentBuildsOnDistinctCpus() {
        File root = fixture('parallel')
        assumeFalse(!new File('/proc/self/status').isFile() || Runtime.runtime.availableProcessors() < 4)
        assertEquals(0, new ProcessBuilder('git', 'init', '-q').directory(root).start().waitFor())
        assertEquals(0, new ProcessBuilder('git', 'add', '.').directory(root).start().waitFor())
        def gradle = runner(root).withEnvironment(System.getenv() + [SCAN_TEST: root.absolutePath])
        def result = gradle.withArguments(gradle.arguments + ['--max-workers=4', '-PcodeqlBatch=1', '-PcodeqlParallel=true']).build()
        def markers = root.listFiles().findAll { it.name.startsWith('started-') }
        assertEquals(4, markers*.text.toSet().size())
        def calls = new File(root, 'calls.jsonl').readLines().collect { new JsonSlurper().parseText(it).args }
        def plan = new JsonSlurper().parse(new File(root, '.gradle/codeql-results/plan.json'))
        assertEquals(plan*.id.toSet(), markers.collect { it.name.substring(8) }.toSet())
        plan.each { target ->
            String cpu = new File(root, 'started-' + target.id).text
            String prefix = "[B1 CPU${cpu} ${target.id} trace]"
            assertTrue(result.output.contains(prefix + ' partial-' + target.id))
            assertTrue(result.output.contains(prefix + ' tail-' + target.id))
            def steps = calls.findAll { new File(it[2]).name == target.id }
            assertEquals(['init', 'trace-command', 'finalize', 'analyze'], steps.collect { it[1] })
            def trace = steps[1]
            assertTrue(trace.contains('--no-build-cache'))
            if (trace.any { it.endsWith('/build-config/forge-modern') }) {
                assertTrue(trace.contains('--init-script'))
                assertTrue(trace.last().endsWith('/gradle/codeql-trace.init.gradle'))
            } else {
                assertTrue(trace.contains('--rerun-tasks'))
            }
            assertTrue(steps.takeRight(2).every { it.contains('--threads=1') })
        }
    }

    @Test
    void tracesOnlyTheRequestedBatchAndPreservesHistoricalReports() {
        File root = fixture()
        runner(root).withArguments('planCodeql', '-PcodeqlLegacyTarget=26.2-fabric',
                '-Poutput=batches.json', '-PcodeqlBatchLimit=2', '--offline').build()
        List batches = new JsonSlurper().parse(new File(root, 'batches.json')) as List
        assertEquals(2, batches.size())
        int batch = batches.findIndexOf { '26.2-fabric' in it }
        assertTrue(batch >= 0)
        def gradle = runner(root)
        gradle.withArguments(gradle.arguments + ['-PcodeqlBatch=' + (batch + 1), '-PcodeqlBatchLimit=2']).build()
        Set expected = batches[batch].collect { it + '.sarif' } as Set
        expected.add('26.2-fabric-target.sarif')
        assertEquals(expected, new File(root, '.gradle/codeql-results/sarif').list() as Set)
    }

    @Test
    void tracesCleanBuildsInSeparateDatabasesAndRetainsEveryReport() {
        File root = fixture()
        runner(root).build()
        File output = new File(root, '.gradle/codeql-results')
        Set owners = expectedOwners(catalog()).keySet()
        Set<String> reports = owners.collect { it + '.sarif' } as Set
        reports.add('26.2-fabric-target.sarif')
        assertEquals(reports, new File(output, 'sarif').list() as Set)
        Map primary = new JsonSlurper().parse(new File(output, 'sarif/26.2-fabric.sarif')) as Map
        Map target = new JsonSlurper().parse(new File(output, 'sarif/26.2-fabric-target.sarif')) as Map
        assertEquals('/language:java-kotlin/', primary.runs.first().automationDetails.id)
        assertEquals('/language:java-kotlin/target:26.2-fabric/', target.runs.first().automationDetails.id)
        primary.runs.first().automationDetails.id = target.runs.first().automationDetails.id
        assertEquals(primary, target)
        List<Map> calls = new File(root, 'calls.jsonl').readLines().collect { new JsonSlurper().parseText(it) as Map }
        List<Map> builds = calls.findAll { it.args[1] == 'trace-command' }
        assertEquals(owners, builds.collect { new File(it.args[2] as String).name }.toSet())
        assertEquals(owners.size(), calls.count { it.args[1] == 'analyze' })
        List<Map> expectedGradle = []
        builds.each { call ->
            assertTrue(new File(call.java as String).isDirectory())
            List<String> command = call.args.drop(4)
            assertFalse(command.contains('--dry-run'))
            if (command.contains(new File(root, 'build-config/forge-modern').canonicalPath)) {
                expectedGradle.add([args: command.drop(1) + ['--dry-run'], java: call.java])
            }
            if (command.contains(new File(root, 'build-config/forge-legacy').canonicalPath)) {
                assertEquals(['-x', ':compilePatchedMcJava'], command.takeRight(2))
                List<String> preparation = command.drop(1).dropRight(2) - ['--rerun-tasks', '--no-build-cache']
                preparation[preparation.indexOf('compileJava')] = ':compilePatchedMcJava'
                expectedGradle.add([args: preparation, java: call.java])
            } else {
                assertFalse(command.contains('-x'))
            }
            expectedGradle.add([args: command.drop(1), java: call.java])
            assertFalse(command.contains('clean'))
            assertTrue(command.containsAll(['compileJava', '--rerun-tasks', '--no-build-cache']))
            if (call.args[2].endsWith('26.2-fabric')) {
                assertFalse(command.any { it.startsWith('-Ptarget=') })
            }
            else {
                assertTrue(command.any { it.startsWith('-Ptarget=') })
            }
            if (call.args[2].endsWith('1.20.1-fabric')) {
                assertTrue(command.contains('-Ptarget=1.20.1-fabric'))
                assertTrue(command.contains(new File(root, 'build-config/fabric-classic').canonicalPath))
            }
            assertFalse(new File(call.args[2] as String).exists())
        }
        assertEquals(expectedGradle, new File(root, 'gradle.jsonl').readLines().collect {
            new JsonSlurper().parseText(it)
        })
        runner(root).build()
        assertEquals(8 * owners.size(), new File(root, 'calls.jsonl').readLines().size())
    }

    @Test
    void failsBeforeTracingWhenTheGeneratedMinecraftBuildFails() {
        File root = fixture('sdk')
        String output = runner(root).buildAndFail().output
        assertTrue(output.contains('non-zero exit value 9'), output)
        def calls = new File(root, 'calls.jsonl').readLines().collect { new JsonSlurper().parseText(it) }
        assertFalse(calls.any { it.args[1] == 'trace-command' && it.args.contains(new File(root, 'build-config/forge-legacy').canonicalPath) })
    }

    @Test
    void failsWhenForgePreparationFails() {
        File root = fixture('prepare')
        String output = runner(root).buildAndFail().output
        assertTrue(output.contains('non-zero exit value 9'), output)
        assertFalse(new File(root, '.gradle/codeql-results/sarif/26.3-forge.sarif').exists())
    }

    @Test
    void failsWhenAnyAnalysisFails() {
        File root = fixture('command')
        String output = runner(root).buildAndFail().output
        assertTrue(output.contains('non-zero exit value 7'), output)
        assertFalse(new File(root, '.gradle/codeql-results/sarif/26.3-fabric.sarif').exists())
    }

    @Test
    void rejectsReportsFromAnotherCategory() {
        assertTrue(runner(fixture('category')).buildAndFail().output.contains('Unexpected CodeQL report'))
    }
}
