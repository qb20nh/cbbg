package cbbg.gradle

import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import org.gradle.api.logging.Logging

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/** ForgeGradle 7.0.17 runs Mavenizer with a fixed five-second HTTP timeout, outside Gradle's repositories. */
class ForgeMavenizerCache {
    private static final String MIXIN = 'org/spongepowered/mixin/'
    private static final Logger LOG = Logging.getLogger(ForgeMavenizerCache)

    static void prepare(File root, File gradleHome, Map target,
                        URI repository = new URI('https://maven.minecraftforge.net/'),
                        URI sponge = new URI('https://repo.spongepowered.org/repository/maven-public/'),
                        URI central = new URI('https://maven-central.storage-download.googleapis.com/maven2/')) {
        File cache = new File(gradleHome, 'caches/minecraftforge/forgegradle/mavenizer/caches/maven')
        List<Callable> missing = []
        // Forge and MCP can request the same tool in two separate cache directories.
        def artifacts = inputs(root, target).groupBy { path, digest -> path.substring(path.indexOf('/') + 1) }
        artifacts.each { coordinate, pins ->
            URI origin = repository
            if (coordinate.startsWith(MIXIN)) {
                origin = sponge
            } else if (coordinate.startsWith('org/vineflower/vineflower/')) {
                origin = central
            }
            URI source = origin.resolve(coordinate)
            if (pins.values().toSet().size() != 1) {
                throw new GradleException("Conflicting checksums for ${source}")
            }
            String digest = pins.values().first()
            def files = pins.keySet().collect { new File(cache, it) }
            def (present, absent) = files.split { it.isFile() }
            present.each { verify(it, digest, source) }
            if (absent) {
                missing.add({ ->
                    File local = present ? present.first() : cachedModule(gradleHome, coordinate, digest)
                    populate(absent, source, digest, local)
                } as Callable)
            }
        }
        if (missing.empty) {
            return
        }
        LOG.lifecycle("Preparing ${missing.size()} missing Forge Mavenizer inputs for ${target.id}")
        def pool = Executors.newFixedThreadPool(3)
        try {
            pool.invokeAll(missing).each { it.get() }
        } catch (ExecutionException failure) {
            throw failure.cause
        } finally {
            pool.shutdownNow()
        }
    }

    static Map<String, String> inputs(File root, Map target) {
        Map lock = CandidateFiles.read(new File(root, "runtime-locks/${target.id}-linux-x86_64.json")) as Map
        if (lock.profile != "${target.minecraft}-forge-${target.dependencies.forge}") {
            throw new GradleException("Unexpected Forge profile for ${target.id}")
        }
        Map<String, String> inputs = [:]
        new File(root, 'build-config/forge-modern/mavenizer.sha256').eachLine('UTF-8') { line ->
            def (digest, path, versions) = line.tokenize()
            if (versions.split(',').contains(target.minecraft)) {
                inputs[path] = digest
            }
        }
        // Older userdev profiles use universal-srg instead of the launcher's universal.
        (lock.classpath + lock.modulePath).each { name ->
            boolean hosted = name.startsWith('libraries/net/minecraftforge/') || name.startsWith('libraries/' + MIXIN)
            if (!hosted || name.endsWith('-client.jar')) {
                return
            }
            String path = 'forge/' + name.substring('libraries/'.length())
            if (!inputs.containsKey(path.replace('-universal.jar', '-universal-srg.jar'))) {
                inputs[path] = lock.files[name]
            }
        }
        inputs.each { path, digest ->
            if (!(path ==~ /(?:forge|mcp-tools)\/[A-Za-z0-9_.+\/-]+\.(?:jar|zip)/) ||
                    path.contains('..') || path.contains('//') || !(digest ==~ /[0-9a-f]{64}/)) {
                throw new GradleException("Invalid Mavenizer input: ${path}")
            }
        }
        inputs
    }

    // setup-gradle can restore modules even when the much larger loader cache is evicted.
    private static File cachedModule(File gradleHome, String coordinate, String digest) {
        List<String> parts = coordinate.tokenize('/')
        String group = parts.dropRight(3).join('.')
        File version = new File(gradleHome, "caches/modules-2/files-2.1/${group}/${parts[-3]}/${parts[-2]}")
        version.listFiles()?.collect { new File(it, parts.last()) }?.find {
            it.isFile() && CandidateFiles.sha256(it) == digest
        }
    }

    private static void verify(File file, String digest, URI source) {
        if (CandidateFiles.sha256(file) != digest) {
            throw new GradleException("Forge Maven checksum mismatch for ${source}")
        }
    }

    private static void populate(List<File> files, URI source, String digest, File cached) {
        File local = cached
        for (File file : files) {
            fetch(file, source, digest, local)
            local = file
        }
    }

    private static void fetch(File file, URI source, String digest, File local) {
        file.parentFile.mkdirs()
        File staged = File.createTempFile('forge-', '.tmp', file.parentFile)
        try {
            if (local == null) {
                download(source, staged)
            } else {
                Files.copy(local.toPath(), staged.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            verify(staged, digest, source)
            Files.move(staged.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            staged.delete()
        }
    }

    private static void saveResponse(HttpURLConnection connection, File staged) {
        connection.inputStream.withCloseable {
            Files.copy(it, staged.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private static void download(URI source, File staged) {
        for (int attempt = 1; attempt <= 2; attempt++) {
            HttpURLConnection connection = source.toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = 30000
            connection.readTimeout = 30000
            connection.instanceFollowRedirects = false
            try {
                int status = connection.responseCode
                if (status == 200) {
                    saveResponse(connection, staged)
                    return
                }
                // Forge Maven also returned short-lived 404s for known, immutable releases.
                if (attempt == 2 || (status < 500 && status != 404 && status != 408)) {
                    throw new GradleException("HTTP ${status} downloading ${source}")
                }
            } catch (SocketTimeoutException timeout) {
                if (attempt == 2) {
                    throw new GradleException("Timed out downloading ${source}", timeout)
                }
            } finally {
                connection.disconnect()
            }
            // The root mirror and Forge's release repository can disagree on availability.
            if (source.path.startsWith('/net/minecraftforge/') || source.path.startsWith('/de/oceanlabs/mcp/')) {
                source = source.resolve('/releases' + source.path)
            }
            LOG.warn("Retrying Forge Maven download once: ${source}")
            Thread.sleep(2000L)
        }
    }
}
