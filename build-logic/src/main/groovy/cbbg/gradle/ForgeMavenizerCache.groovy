package cbbg.gradle

import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import org.gradle.api.logging.Logging

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/** Stages verified Forge inputs for CI, including Mavenizer's separate five-second downloader. */
class ForgeMavenizerCache {
    private static final URI FORGE = new URI('https://maven.minecraftforge.net/')
    private static final URI SPONGE = new URI('https://repo.spongepowered.org/repository/maven-public/')
    private static final String MIXIN = 'org/spongepowered/mixin/'
    private static final Logger LOG = Logging.getLogger(ForgeMavenizerCache)

    static void prepare(File root, File gradleHome, Map target,
                        URI repository = FORGE,
                        URI sponge = SPONGE,
                        URI central = new URI('https://maven-central.storage-download.googleapis.com/maven2/')) {
        File cache = new File(gradleHome, 'caches/minecraftforge/forgegradle/mavenizer/caches/maven')
        List<Callable> missing = []
        // Forge and MCP can request the same tool in two separate cache directories.
        def artifacts = inputs(root, target).groupBy { path, digest -> path.substring(path.indexOf('/') + 1) }
        artifacts.each { coordinate, pins ->
            boolean vineflower = coordinate.startsWith('org/vineflower/vineflower/')
            URI source = (vineflower ? central : sponge).resolve(coordinate)
            // The two Forge URLs often share the same timeout. Try the independent copy first.
            URI retry = vineflower || coordinate.startsWith(MIXIN) ? source : repository.resolve(coordinate)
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
                    populate(absent, source, retry, digest, local)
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

    static Map<String, String> classicInputs(File root, Map target) {
        String profile = "${target.minecraft}-${target.dependencies.forge}"
        Map<String, String> pins = [:]
        new File(root, 'build-config/forge-classic/mcp.sha256').eachLine('UTF-8') { line ->
            def (digest, path, owner) = line.tokenize()
            if (owner != profile) {
                return
            }
            if (!(digest ==~ /[0-9a-f]{64}/) || path.contains('..') ||
                    !(path ==~ /de\/oceanlabs\/mcp\/(mcp_config|mcinjector)\/[0-9.-]+\/[a-z0-9_.-]+\.(zip|jar)/)) {
                throw new GradleException("Invalid classic MCP input: ${path}")
            }
            pins[path] = digest
        }
        if (pins.keySet().count { it.startsWith("de/oceanlabs/mcp/mcp_config/${target.minecraft}-") } != 1) {
            throw new GradleException("Expected one pinned MCP configuration for ${profile}")
        }
        pins
    }

    // ForgeGradle resolves these outside Gradle's normal dependency cache. The bare
    // coordinate can vary across mirrors, so both names use the same dated ZIP.
    static List<File> prepareClassicMcp(File root, File gradleHome, Map target,
                                        URI repository = FORGE, URI sponge = SPONGE) {
        File cache = new File(gradleHome, 'caches/forge_gradle')
        File downloads = new File(cache, 'maven_downloader')
        List<File> prepared = []
        classicInputs(root, target).each { path, digest ->
            URI source = sponge.resolve(path)
            List<File> files = [new File(downloads, path)]
            if (path.endsWith('.zip')) {
                String mc = target.minecraft
                files.add(new File(downloads, "de/oceanlabs/mcp/mcp_config/${mc}/mcp_config-${mc}.zip"))
                File extracted = new File(cache, "minecraft_repo/versions/${mc}/mcp.zip")
                if (extracted.isFile()) {
                    verify(extracted, digest, source)
                }
            }
            def (present, absent) = files.split { it.isFile() }
            present.each { verify(it, digest, source) }
            populate(absent, source, repository.resolve(path), digest, present ? present.first() : null)
            prepared.addAll(files)
        }
        prepared
    }

    // Forge alone publishes this fork. Never let the mirror resolve dependencies or choose versions.
    static File prepareTypeTools(File root, File gradleHome, Map target, URI repository = FORGE,
                                 URI mirror = new URI('https://repo.azisaba.net/repository/maven-public/')) {
        String module = 'net/jodah/typetools/0.8.3/typetools-0.8.3'
        Map lock = runtimeLock(root, target)
        String jar = 'libraries/' + module + '.jar'
        if (!(jar in lock.classpath || jar in lock.modulePath)) {
            return null
        }
        File local = new File(gradleHome, 'caches/cbbg/forge-typetools')
        Map pins = [jar: lock.files[jar],
                    pom: '86de7f0197fa656d4a7723a0113afccd9f3e8307f07e944e336e3bc6b128cb71',
                    module: '4f82b442e0b16503c2a1121e8b365a6876733979164d4604e748ae8f74cd85de']
        pins.each { extension, digest ->
            String path = module + '.' + extension
            File file = new File(local, path)
            URI source = repository.resolve(path)
            if (file.isFile()) {
                verify(file, digest, source)
            } else {
                fetch(file, source, mirror.resolve(path), digest, cachedModule(gradleHome, path, digest))
            }
        }
        local
    }

    private static Map runtimeLock(File root, Map target) {
        Map lock = CandidateFiles.read(new File(root, "runtime-locks/${target.id}-linux-x86_64.json")) as Map
        if (lock.profile != "${target.minecraft}-forge-${target.dependencies.forge}") {
            throw new GradleException("Unexpected Forge profile for ${target.id}")
        }
        lock
    }

    static Map<String, String> inputs(File root, Map target) {
        Map lock = runtimeLock(root, target)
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

    private static void populate(List<File> files, URI source, URI retry, String digest, File cached) {
        File local = cached
        for (File file : files) {
            fetch(file, source, retry, digest, local)
            local = file
        }
    }

    private static void fetch(File file, URI source, URI retry, String digest, File local) {
        file.parentFile.mkdirs()
        File staged = File.createTempFile('forge-', '.tmp', file.parentFile)
        try {
            if (local == null) {
                source = download(source, retry, staged)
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

    private static URI download(URI source, URI retry, File staged) {
        for (int attempt = 1; attempt <= 2; attempt++) {
            HttpURLConnection connection = source.toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = 30000
            connection.readTimeout = 30000
            connection.instanceFollowRedirects = false
            try {
                int status = connection.responseCode
                if (status == 200) {
                    saveResponse(connection, staged)
                    return source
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
            source = retry
            LOG.warn("Retrying Forge Maven download once: ${source}")
            Thread.sleep(2000L)
        }
    }
}
