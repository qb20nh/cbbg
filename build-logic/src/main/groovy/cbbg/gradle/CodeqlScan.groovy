package cbbg.gradle

import groovy.json.JsonOutput
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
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
import org.gradle.workers.WorkQueue
import org.gradle.workers.WorkerExecutor
import javax.inject.Inject

abstract class CodeqlScan extends DefaultTask {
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

    static interface QueryParameters extends WorkParameters {
        ListProperty<String> getCommand()
        DirectoryProperty getRoot()
        DirectoryProperty getJavaHome()
    }

    abstract static class Query implements WorkAction<QueryParameters> {
        @Inject abstract ExecOperations getExecOperations()

        @Override
        void execute() {
            execOperations.exec { spec ->
                spec.workingDir parameters.root.get().asFile
                spec.environment 'JAVA_HOME', parameters.javaHome.get().asFile.absolutePath
                spec.commandLine(parameters.command.get())
            }.assertNormalExitValue()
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

    static List<List<String>> batches(List<Map> rows, int limit = 6) {
        if (limit < 1 || limit > 6) {
            throw new GradleException('Expected 1 to 6 CodeQL batches')
        }
        if (!rows) {
            throw new GradleException('No CodeQL artifact owners')
        }
        // Round-robin by profile so a cold Mavenizer cache does not stall a single runner.
        int count = Math.min(limit, (rows.size() + 3).intdiv(4))
        List<List<String>> groups = (0..<count).collect { [] }
        rows.toSorted { it.buildProfile }.eachWithIndex { row, index -> groups[index % count] << row.id }
        groups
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
        int budget = Math.min(4, project.gradle.startParameter.maxWorkerCount)
        Closure finishQuery = null
        for (Map target : selected) {
            File profile = new File(root, 'build-config/' + target.buildProfile).canonicalFile
            if (profile.parentFile != new File(root, 'build-config').canonicalFile ||
                    !new File(profile, 'build.gradle').isFile()) {
                throw new GradleException('Invalid CodeQL build profile: ' + target.buildProfile)
            }
            List<String> gradleArgs = TargetBuild.wrapperCommand(root, profile, windows) +
                    ['-p', profile.absolutePath, '--no-daemon', '--no-watch-fs', '--project-cache-dir',
                     new File(root, '.gradle/codeql/' + target.id).absolutePath]
            if (budget == 4) {
                gradleArgs.add(finishQuery == null ? '--max-workers=4' : '--max-workers=2')
            }
            if (target.buildProfile != 'fabric-upstream') {
                gradleArgs.add('-Ptarget=' + target.id)
            }
            if (project.gradle.startParameter.offline) {
                gradleArgs.add('--offline')
            }
            File javaHome = toolchains.launcherFor { spec ->
                spec.languageVersion.set(JavaLanguageVersion.of(target.buildJava as int))
            }.get().metadata.installationPath.asFile
            File database = new File(output, 'databases/' + target.id)
            database.parentFile.mkdirs()
            File report = new File(reports, target.id + '.sarif')
            logger.lifecycle('CodeQL: {} ({})', target.id, target.buildProfile)
            def run = { List<String> args ->
                execOperations.exec { spec ->
                    spec.workingDir root
                    spec.environment 'JAVA_HOME', javaHome.absolutePath
                    spec.commandLine(args)
                }.assertNormalExitValue()
            }
            List<String> build = gradleArgs + ['compileJava', '--rerun-tasks', '--no-build-cache']
            if (target.buildProfile == 'forge-legacy') {
                // RFG compiles decompiled Minecraft as a prerequisite of CBBG. Keep only
                // that compiler invocation outside the trace, even on a cold runner.
                run(gradleArgs + [':compilePatchedMcJava'])
                build.addAll(['-x', ':compilePatchedMcJava'])
            } else if (target.buildProfile == 'forge-modern') {
                // Mavenizer recompiles Minecraft during configuration. Prepare it outside the CBBG trace.
                run(build + ['--dry-run'])
            }
            run([executable, DATABASE, 'init', database.absolutePath, '--language=java', '--build-mode=manual',
                 '--source-root=' + root.absolutePath])
            run([executable, DATABASE, 'trace-command', database.absolutePath, '--'] + build)
            // Builds share Gradle outputs. Only query a finalized database alongside the next build.
            finishQuery?.call()
            boolean overlap = budget == 4 && target != selected.last()
            String threads = budget == 4 ? '--threads=4' : '--threads=2'
            run([executable, DATABASE, 'finalize', database.absolutePath, threads, '--ram=4096'])
            List<String> query = [executable, DATABASE, 'analyze', database.absolutePath,
                    'codeql/java-queries:codeql-suites/java-code-scanning.qls',
                    '--format=sarif-latest', '--output=' + report.absolutePath,
                    '--sarif-category=' + target.category, overlap ? '--threads=2' : threads, '--ram=4096']
            if (overlap) {
                WorkQueue queue = getWorkers().noIsolation()
                queue.submit(Query) { params ->
                    params.root.set(root)
                    params.javaHome.set(javaHome)
                    params.command.set(query)
                }
                finishQuery = completion(queue, target, database, report)
            } else {
                run(query)
                verifyReport(target, database, report)
            }
        }
        logger.lifecycle('Analyzed {} distinct artifact builds', selected.size())
    }

    private Closure completion(WorkQueue queue, Map target, File database, File report) {
        return {
            queue.await()
            verifyReport(target, database, report)
        }
    }

    void verifyReport(Map target, File database, File report) {
        Map result = CandidateFiles.read(report) as Map
        if (result.version != '2.1.0' || !(result.runs instanceof List) || result.runs.size() != 1 ||
                result.runs.first().automationDetails?.id?.replaceFirst('/+$', '') != target.category) {
            throw new GradleException('Unexpected CodeQL report for ' + target.id)
        }
        if (target.category == '/language:java-kotlin') {
            // Preserve the target category previously uploaded by the Java matrix.
            result.runs.first().automationDetails.id = '/language:java-kotlin/target:' + target.id + '/'
            new File(report.parentFile, target.id + '-target.sarif').setText(JsonOutput.toJson(result) + '\n', 'UTF-8')
        }
        project.delete(database)
    }
}
