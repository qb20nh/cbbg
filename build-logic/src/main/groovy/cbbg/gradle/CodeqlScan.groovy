package cbbg.gradle

import groovy.json.JsonOutput
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.logging.Logging
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.process.ExecOperations
import org.gradle.workers.WorkAction
import org.gradle.workers.WorkParameters
import org.gradle.workers.WorkerExecutor
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject

abstract class CodeqlScan extends DefaultTask {
    private static final String FORGE_MODERN = 'forge-modern'
    private static final String CPU_FIELD = 'Cpus_allowed_list:'
    static final int DEFAULT_BATCHES = 4
    private static final String DATABASE = 'database'

    @Internal abstract DirectoryProperty getRepositoryDirectory()
    @Internal abstract RegularFileProperty getCodeqlExecutable()
    @InputFile abstract RegularFileProperty getCatalogFile()
    @Input abstract Property<String> getLegacyTarget()
    @Input abstract Property<Integer> getBatchNumber()
    @Input abstract Property<Integer> getBatchLimit()
    @OutputDirectory abstract DirectoryProperty getOutputDirectory()
    @Inject abstract ExecOperations getExecOperations()
    @Inject abstract JavaToolchainService getToolchains()

    @Inject abstract WorkerExecutor getWorkers()
    @Inject abstract FileSystemOperations getFiles()

    abstract static class Pending implements BuildService<BuildServiceParameters.None> {
        final Queue<Map> targets = new ConcurrentLinkedQueue<>()
    }

    static interface ScanParameters extends WorkParameters {
        Property<Pending> getPending()
        Property<Integer> getCpu()
    }

    abstract static class ScanWorker implements WorkAction<ScanParameters> {
        @Inject abstract ExecOperations getExecOperations()
        @Inject abstract FileSystemOperations getFiles()

        @Override
        void execute() {
            Map job
            while ((job = parameters.pending.get().targets.poll()) != null) {
                CodeqlScan.scanTarget(job, parameters.cpu.get(), execOperations, files)
            }
        }
    }

    static List<Map> targets(TargetCatalog catalog, String legacyTarget) {
        List<String> ids = catalog.defaults()*.id + catalog.select().findAll { it.implemented }*.id
        if (legacyTarget) {
            ids.add(legacyTarget)
        }
        String legacyOwner = legacyTarget ? catalog.artifacts(legacyTarget).first().id : null
        catalog.artifacts(ids.unique().join(',')).collect { target ->
            if (!(target.id ==~ /[A-Za-z0-9][A-Za-z0-9._+-]*/) || !target.buildProfile) {
                throw new IllegalArgumentException('Invalid CodeQL build target: ' + target.id)
            }
            [id: target.id, buildProfile: target.buildProfile, buildJava: target.buildJava ?: 25,
             category: target.id == legacyOwner ? '/language:java-kotlin' :
                     '/language:java-kotlin/target:' + target.id]
        }
    }

    static List<List<String>> batches(List<Map> rows, int limit = DEFAULT_BATCHES) {
        if (limit < 1 || limit > 6) {
            throw new GradleException('Expected 1 to 6 CodeQL batches')
        }
        if (!rows) {
            throw new GradleException('No CodeQL artifact owners')
        }
        int count = Math.min(limit, (rows.size() + 3).intdiv(4))
        List<List<String>> groups = (0..<count).collect { [] }
        int extra = rows.size() % count
        // Reserve the minimum cost for each slot, then place expensive builds first.
        List<Integer> capacity = (0..<count).collect { rows.size().intdiv(count) + (it < extra ? 1 : 0) }
        List<Integer> loads = capacity.collect { it * 8 }
        def ordered = rows.toSorted { a, b -> cost(b) <=> cost(a) }
        // The workflow can restore at most two Mavenizer entries per runner.
        def modern = ordered.findAll { it.buildProfile == FORGE_MODERN }
        modern.eachWithIndex { target, index ->
            int slot = count - 1 - index % count
            groups[slot] << target.id
            loads[slot] += cost(target) - 8
        }
        (ordered - modern).each { target ->
            int slot = (0..<count).findAll { groups[it].size() < capacity[it] }.min { loads[it] }
            groups[slot] << target.id
            loads[slot] += cost(target) - 8
        }
        groups
    }

    // Approximate ten-second units from six hosted scans, excluding query time.
    static int cost(Map target) {
        switch (target.buildProfile) {
            case 'forge-classic': return 13
            case FORGE_MODERN: return 12
            case 'forge-legacy': return 11
            case 'legacy-fabric':
            case 'fabric-classic':
            case 'fabric-upstream': return 8
            default: return 10
        }
    }

    static List<Integer> allowedCpus(List<String> status) {
        String value = status.find { it.startsWith(CPU_FIELD) }?.substring(CPU_FIELD.length())?.trim()
        if (!value) {
            throw new GradleException('Missing Linux CPU affinity list')
        }
        value.split(',', -1).collectMany { block ->
            if (!(block ==~ /[0-9]+(-[0-9]+)?/)) {
                throw new GradleException('Invalid Linux CPU affinity list')
            }
            def bounds = block.split('-')*.toInteger()
            bounds.first()..bounds.last()
        }
    }

    @TaskAction
    void scan() {
        File root = repositoryDirectory.get().asFile.canonicalFile
        boolean windows = System.getProperty('os.name').toLowerCase(Locale.ROOT).contains('windows')
        List<Map> selected = targets(TargetCatalog.read(catalogFile.get().asFile), legacyTarget.get())
        int number = batchNumber.get()
        if (number != 0) {
            List<List<String>> groups = batches(selected, batchLimit.get())
            if (number < 1 || number > groups.size()) {
                throw new GradleException('Invalid CodeQL batch number: ' + number)
            }
            selected = selected.findAll { it.id in groups[number - 1] }
        }
        File output = outputDirectory.get().asFile
        project.delete(output)
        File reports = new File(output, 'sarif')
        reports.mkdirs()
        new File(output, 'plan.json').text = JsonOutput.prettyPrint(JsonOutput.toJson(selected)) + '\n'
        String executable = codeqlExecutable.get().asFile.absolutePath
        boolean parallel = project.providers.gradleProperty('codeqlParallel').getOrElse('false').toBoolean()
        boolean offline = project.gradle.startParameter.offline
        def pending = project.gradle.sharedServices.registerIfAbsent('codeqlPending', Pending) {}
        def ordered = parallel ? selected.toSorted { a, b -> cost(b) <=> cost(a) } : selected
        for (Map target : ordered) {
            File javaHome = toolchains.launcherFor { spec ->
                spec.languageVersion.set(JavaLanguageVersion.of(target.buildJava as int))
            }.get().metadata.installationPath.asFile
            File source = root
            if (parallel) {
                // Each compiler needs its own core, build-logic and generated sources.
                source = new File(output, 'sources/' + target.id)
                execOperations.exec { spec ->
                    spec.workingDir root
                    spec.commandLine('git', 'checkout-index', '--all', '--prefix=' + source.absolutePath + '/')
                }
            }
            Map job = [root: source, output: output, executable: executable, target: target,
                       javaHome: javaHome, offline: offline, windows: windows]
            if (parallel) {
                pending.get().targets.add(job)
            } else {
                scanTarget(job, null, execOperations, files)
            }
        }
        if (parallel) {
            def queue = workers.noIsolation()
            List<Integer> cpus = allowedCpus(new File('/proc/self/status').readLines())
            int limit = Math.min(4, project.gradle.startParameter.maxWorkerCount)
            cpus.take(limit).each { core ->
                queue.submit(ScanWorker) { params ->
                    params.pending.set(pending)
                    params.cpu.set(core)
                }
            }
            queue.await()
            if (!pending.get().targets.isEmpty()) {
                throw new GradleException('Unprocessed CodeQL targets')
            }
        }
        logger.lifecycle('Analyzed {} distinct artifact builds', selected.size())
    }

    static void scanTarget(Map job, Integer cpu, ExecOperations execOperations, FileSystemOperations files) {
        File root = job.root
        File output = job.output
        File reports = new File(output, 'sarif')
        File javaHome = job.javaHome
        Map target = job.target
        String executable = job.executable
        boolean windows = job.windows
        String threads = cpu == null ? '--threads=2' : '--threads=1'
        String ram = cpu == null ? '--ram=4096' : '--ram=2560'
        File profile = new File(root, 'build-config/' + target.buildProfile).canonicalFile
        if (profile.parentFile != new File(root, 'build-config').canonicalFile ||
                !new File(profile, 'build.gradle').isFile()) {
            throw new GradleException('Invalid CodeQL build profile: ' + target.buildProfile)
        }
        List<String> gradleArgs = TargetBuild.wrapperCommand(root, profile, windows) +
                ['-p', profile.absolutePath, '--no-daemon', '--no-watch-fs', '--project-cache-dir',
                 new File(root, '.gradle/codeql/' + target.id).absolutePath]
        if (target.buildProfile != 'fabric-upstream') {
            gradleArgs.add('-Ptarget=' + target.id)
        }
        if (cpu != null) {
            gradleArgs.add('--max-workers=1')
        }
        if (job.offline) {
            gradleArgs.add('--offline')
        }
        File database = new File(output, 'databases/' + target.id)
        database.parentFile.mkdirs()
        File report = new File(reports, target.id + '.sarif')
        Logging.getLogger(CodeqlScan).lifecycle(
                'CodeQL: {} ({}) cpu={}', target.id, target.buildProfile, cpu)
        def run = { List<String> args ->
            execOperations.exec { spec ->
                spec.workingDir root
                spec.environment 'JAVA_HOME', javaHome.absolutePath
                spec.commandLine(cpu == null ? args : ['taskset', '--cpu-list', cpu.toString()] + args)
            }.assertNormalExitValue()
        }
        List<String> build = gradleArgs + ['compileJava', '--rerun-tasks', '--no-build-cache']
        if (target.buildProfile == 'forge-legacy') {
            // RFG compiles decompiled Minecraft as a prerequisite of CBBG. Keep only
            // that compiler invocation outside the trace, even on a cold runner.
            run(gradleArgs + [':compilePatchedMcJava'])
            build.addAll(['-x', ':compilePatchedMcJava'])
        } else if (target.buildProfile == FORGE_MODERN) {
            // Mavenizer recompiles Minecraft during configuration. Prepare it outside the CBBG trace.
            run(build + ['--dry-run'])
        }
        run([executable, DATABASE, 'init', database.absolutePath, '--language=java', '--build-mode=manual',
             '--source-root=' + root.absolutePath])
        Logging.getLogger(CodeqlScan).lifecycle('Trace started {} cpu={}', target.id, cpu)
        run([executable, DATABASE, 'trace-command', database.absolutePath, '--'] + build)
        Logging.getLogger(CodeqlScan).lifecycle('Trace finished {} cpu={}', target.id, cpu)
        run([executable, DATABASE, 'finalize', database.absolutePath, threads, ram])
        run([executable, DATABASE, 'analyze', database.absolutePath,
             'codeql/java-queries:codeql-suites/java-code-scanning.qls',
             '--format=sarif-latest', '--output=' + report.absolutePath,
             '--sarif-category=' + target.category, threads, ram])
        Map result = CandidateFiles.read(report) as Map
        if (result.version != '2.1.0' || !(result.runs instanceof List) || result.runs.size() != 1 ||
                result.runs.first().automationDetails?.id?.replaceFirst('/+$', '') != target.category) {
            throw new GradleException('Unexpected CodeQL report for ' + target.id)
        }
        if (target.category == '/language:java-kotlin') {
            // Preserve the target category previously uploaded by the Java matrix.
            result.runs.first().automationDetails.id = '/language:java-kotlin/target:' + target.id + '/'
            new File(reports, target.id + '-target.sarif').setText(JsonOutput.toJson(result) + '\n', 'UTF-8')
        }
        files.delete { spec ->
            spec.delete(database)
            if (cpu != null) {
                spec.delete(root)
            }
        }
    }
}
