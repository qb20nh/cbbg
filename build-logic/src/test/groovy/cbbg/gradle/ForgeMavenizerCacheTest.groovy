package cbbg.gradle

import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import groovy.json.JsonOutput
import org.gradle.api.GradleException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import static org.junit.jupiter.api.Assertions.*

class ForgeMavenizerCacheTest {
    @TempDir File directory

    private static final String ARTIFACT = 'net/minecraftforge/bootstrap/2.1.8/bootstrap-2.1.8.jar'
    private static final String SHA256 = 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad'
    private static final Map TARGET = [id: '26.3-forge', minecraft: '26.3', dependencies: [forge: '66.1.9']]
    private int requests
    private String lastPath
    private final HttpServer server = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)

    private File fixture(String artifact = ARTIFACT) {
        File lock = new File(directory, 'runtime-locks/26.3-forge-linux-x86_64.json')
        lock.parentFile.mkdirs()
        lock.text = JsonOutput.toJson([profile: '26.3-forge-66.1.9', classpath: ['libraries/' + artifact],
                                      modulePath: [], files: [('libraries/' + artifact): SHA256]])
        File tools = new File(directory, 'build-config/forge-modern/mavenizer.sha256')
        tools.parentFile.mkdirs()
        tools.text = ''
        new File(directory, 'caches/minecraftforge/forgegradle/mavenizer/caches/maven/forge/' + artifact)
    }

    private URI repository(String payload, int delay = 0, List<Integer> errors = [], String artifact = ARTIFACT) {
        HttpHandler serve = { exchange ->
            lastPath = exchange.requestURI.path
            if (++requests <= errors.size()) {
                exchange.sendResponseHeaders(errors[requests - 1], -1)
                exchange.close()
                return
            }
            if (delay) {
                Thread.sleep(delay)
            }
            exchange.sendResponseHeaders(200, payload.length())
            exchange.responseBody.withCloseable { it.write(payload.bytes) }
        }
        server.createContext('/' + artifact, serve)
        server.createContext('/sponge/' + artifact, serve)
        server.start()
        new URI('http://127.0.0.1:' + server.address.port + '/')
    }

    @AfterEach
    void stopServer() {
        server.stop(0)
    }

    private static final String MCP = 'de/oceanlabs/mcp/mcp_config/'
    private static final String VERSION = '26.3-20260101.123456'
    private static final String CONFIG = MCP + VERSION + '/mcp_config-' + VERSION + '.zip'

    private void classicFixture() {
        File pins = new File(directory, 'build-config/forge-classic/mcp.sha256')
        pins.parentFile.mkdirs()
        pins.text = "${SHA256}  ${CONFIG}  26.3-66.1.9\n"
    }

    @Test
    void downloadsOnlyThePinnedClassicConfigAndReusesEitherName() {
        classicFixture()
        URI source = repository('abc', 0, [], CONFIG)
        File cache = new File(directory, 'caches/forge_gradle/maven_downloader')
        File dated = new File(cache, CONFIG)
        File alias = new File(cache, MCP + '26.3/mcp_config-26.3.zip')
        def prepare = {
            ForgeMavenizerCache.prepareClassicMcp(directory, directory, TARGET, source, source.resolve('sponge/'))
        }
        assertEquals([dated, alias] as Set, prepare().toSet())
        assertEquals('/sponge/' + CONFIG, lastPath)
        assertEquals('abc', alias.text)
        assertTrue(dated.delete())
        prepare()
        assertEquals('abc', dated.text)
        assertTrue(alias.delete())
        prepare()
        assertEquals('abc', alias.text)
        assertEquals(1, requests)
        alias.text = 'wrong'
        assertThrows(GradleException) { prepare() }
        assertEquals(1, requests)
    }

    @Test
    void checksTheMappingCopyThatMinecraftRepoCanReadWithoutResolving() {
        classicFixture()
        URI source = repository('abc', 0, [], CONFIG)
        File consumed = new File(directory, 'caches/forge_gradle/minecraft_repo/versions/26.3/mcp.zip')
        consumed.parentFile.mkdirs()
        consumed.text = 'stale'
        def failure = assertThrows(GradleException) {
            ForgeMavenizerCache.prepareClassicMcp(directory, directory, TARGET, source, source)
        }
        assertTrue(failure.message.contains('checksum mismatch'))
        assertEquals(0, requests)
        assertEquals('stale', consumed.text)
    }

    @Test
    void rejectsUnexpectedClassicPinsAndUnpinnedForgeUpdates() {
        classicFixture()
        assertThrows(GradleException) {
            ForgeMavenizerCache.classicInputs(directory, TARGET + [dependencies: [forge: '66.1.10']])
        }
        File pins = new File(directory, 'build-config/forge-classic/mcp.sha256')
        pins << "${SHA256}  de/oceanlabs/mcp/mcinjector/../other.jar  26.3-66.1.9\n"
        assertThrows(GradleException) { ForgeMavenizerCache.classicInputs(directory, TARGET) }
    }

    @Test
    void neverImportsTheWrongClassicMappingsOnFallback() {
        classicFixture()
        URI source = repository('different', 0, [404], CONFIG)
        def failure = assertThrows(GradleException) {
            ForgeMavenizerCache.prepareClassicMcp(directory, directory, TARGET, source, source.resolve('sponge/'))
        }
        assertTrue(failure.message.contains('checksum mismatch'))
        assertEquals('/' + CONFIG, lastPath)
        assertEquals(2, requests)
        assertFalse(new File(directory, 'caches/forge_gradle/maven_downloader/' + CONFIG).exists())
    }

    @Test
    void selectsTheMcpInputsOfEachSupportedClassicForgeVersion() {
        File root = new File(System.getProperty('cbbg.repository'))
        def targets = CandidateFiles.read(new File(root, 'targets.json')).targets
        def classic = targets.findAll { it.implemented && it.buildProfile == 'forge-classic' }
        assertFalse(classic.empty)
        classic.each { target ->
            def paths = ForgeMavenizerCache.classicInputs(root, target).keySet()
            assertEquals(1, paths.count { it.startsWith(MCP + target.minecraft + '-') })
            assertEquals(target.minecraft == '1.16.5', paths.contains(
                    'de/oceanlabs/mcp/mcinjector/3.8.0/mcinjector-3.8.0-fatjar.jar'))
        }
    }

    @Test
    void leavesTheCentralTypeToolsVersionAlone() {
        fixture('net/jodah/typetools/0.6.3/typetools-0.6.3.jar')
        assertNull(ForgeMavenizerCache.prepareTypeTools(directory, directory, TARGET))
    }

    @Test
    void checksTheForgeTypeToolsForkAgainstTheRuntimeLockBeforeReadingMetadata() {
        String path = 'net/jodah/typetools/0.8.3/typetools-0.8.3.jar'
        fixture(path)
        URI forge = repository('wrong', 0, [404], path)
        def failure = assertThrows(GradleException) {
            ForgeMavenizerCache.prepareTypeTools(directory, directory, TARGET, forge, forge.resolve('sponge/'))
        }
        assertTrue(failure.message.contains('checksum mismatch'))
        assertEquals(2, requests)
    }

    @Test
    void preparesColdInputsAndReusesThemWithoutNetwork() {
        File cached = fixture()
        URI forge = repository('abc')
        ForgeMavenizerCache.prepare(directory, directory, TARGET, forge, forge.resolve('sponge/'))
        assertEquals('/sponge/' + ARTIFACT, lastPath)
        assertEquals('abc', cached.text)
        ForgeMavenizerCache.prepare(directory, directory, TARGET, forge, forge.resolve('sponge/'))
        assertEquals(1, requests)
        assertEquals('abc', cached.text)
    }

    @Test
    void preparesLockedMixinFromSpongeInTheForgeCache() {
        String mixin = 'org/spongepowered/mixin/0.8.7/mixin-0.8.7.jar'
        File cached = fixture(mixin)
        URI unavailable = new URI('http://127.0.0.1:1/')
        ForgeMavenizerCache.prepare(directory, directory, TARGET, unavailable, repository('abc', 0, [], mixin))
        assertEquals('abc', cached.text)
        ForgeMavenizerCache.prepare(directory, directory, TARGET, unavailable, unavailable)
        assertEquals(1, requests)
    }

    @Test
    void acceptsAResponseSlowerThanMavenizersFiveSecondTimeout() {
        File cached = fixture()
        URI source = repository('abc', 5250)
        ForgeMavenizerCache.prepare(directory, directory, TARGET, source, source)
        assertEquals('abc', cached.text)
    }

    @Test
    void retriesMissingMirrorInputsAtForge() {
        File cached = fixture()
        URI forge = repository('abc', 0, [404])
        ForgeMavenizerCache.prepare(directory, directory, TARGET, forge, forge.resolve('sponge/'))
        assertEquals('abc', cached.text)
        assertEquals(2, requests)
        assertEquals('/' + ARTIFACT, lastPath)
    }

    @Test
    void repeatedServerFailureStopsAfterOneRetry() {
        File cached = fixture()
        URI forge = repository('abc', 0, [503, 503])
        def failure = assertThrows(GradleException) {
            ForgeMavenizerCache.prepare(directory, directory, TARGET, forge, forge.resolve('sponge/'))
        }
        assertTrue(failure.message.contains('503'))
        assertTrue(failure.message.contains(ARTIFACT))
        assertEquals(2, requests)
        assertFalse(cached.exists())
    }

    @Test
    void rejectsAnIncorrectRetryResponse() {
        File cached = fixture()
        URI forge = repository('wrong', 0, [404])
        def failure = assertThrows(GradleException) {
            ForgeMavenizerCache.prepare(directory, directory, TARGET, forge, forge.resolve('sponge/'))
        }
        assertTrue(failure.message.contains('checksum mismatch'))
        assertEquals(2, requests)
        assertFalse(cached.exists())
    }

    @Test
    void neverPublishesAnUnverifiedDownload() {
        File cached = fixture()
        def failure = assertThrows(GradleException) {
            URI source = repository('wrong')
            ForgeMavenizerCache.prepare(directory, directory, TARGET, source, source)
        }
        assertTrue(failure.message.contains('checksum mismatch'))
        assertEquals([], cached.parentFile.list().toList())
        assertEquals(1, requests)
    }

    @Test
    void rejectsTamperedCachedFilesWithoutOverwritingThem() {
        File cached = fixture()
        cached.parentFile.mkdirs()
        cached.text = 'corrupt'
        def failure = assertThrows(GradleException) {
            URI source = repository('abc')
        ForgeMavenizerCache.prepare(directory, directory, TARGET, source, source)
        }
        assertTrue(failure.message.contains('checksum mismatch'))
        assertEquals('corrupt', cached.text)
    }

    @Test
    void downloadsOnlyThisVersionsVineflowerFromCentralIntoTheToolsCache() {
        fixture()
        File tools = new File(directory, 'build-config/forge-modern/mavenizer.sha256')
        String tool = 'org/vineflower/vineflower/1.12.0/vineflower-1.12.0.jar'
        tools.text = "${SHA256}  mcp-tools/${tool}  26.2,26.3\n" +
                "${SHA256}  forge/net/minecraftforge/other/1/other-1.jar  1.21.1\n"
        server.createContext('/central/' + tool) { exchange ->
            exchange.sendResponseHeaders(200, 3)
            exchange.responseBody.withCloseable { it.write('abc'.bytes) }
        }
        URI forge = repository('abc')
        ForgeMavenizerCache.prepare(directory, directory, TARGET, forge, forge, forge.resolve('central/'))
        File cache = new File(directory, 'caches/minecraftforge/forgegradle/mavenizer/caches/maven')
        assertEquals('abc', new File(cache, 'mcp-tools/' + tool).text)
        assertFalse(new File(cache, 'forge/' + tool).exists())
    }

    @Test
    void rejectsUnsafePathsAndInvalidHashesBeforeDownloading() {
        fixture()
        File tools = new File(directory, 'build-config/forge-modern/mavenizer.sha256')
        URI source = repository('abc')
        for (String entry : ["${SHA256}  forge/../outside.jar", 'xyz  forge/net/minecraftforge/test.jar']) {
            tools.text = entry + '  26.3\n'
            def error = assertThrows(GradleException) {
                ForgeMavenizerCache.prepare(directory, directory, TARGET, source)
            }
            assertTrue(error.message.contains('Invalid Mavenizer input'))
        }
    }

    @Test
    void everyModernForgeBuildUsesItsOwnDeveloperAndRuntimeArtifacts() {
        File root = new File(System.getProperty('cbbg.repository'))
        def targets = TargetCatalog.read(new File(root, 'targets.json')).select().findAll { it.buildProfile == 'forge-modern' }
        assertFalse(targets.empty)
        targets.each { target ->
            String version = target.minecraft + '-' + target.dependencies.forge
            String prefix = "forge/net/minecraftforge/forge/${version}/forge-${version}-"
            def paths = ForgeMavenizerCache.inputs(root, target).keySet()
            String universal = target.minecraft.startsWith('1.21.') ? 'universal-srg.jar' : 'universal.jar'
            assertEquals([prefix + 'sources.jar', prefix + 'userdev.jar', prefix + universal] as Set,
                    paths.findAll { it.startsWith('forge/net/minecraftforge/forge/') } as Set)
            assertTrue(paths.any { it.startsWith('mcp-tools/org/vineflower/vineflower/') })
            assertTrue(paths.any { it.startsWith('forge/net/minecraftforge/bootstrap/') })
            assertTrue(paths.any { it.startsWith('forge/org/spongepowered/mixin/') }, target.id as String)
            assertTrue(paths.any { it.startsWith('forge/de/oceanlabs/mcp/mcp_config/' + target.minecraft + '-') })
        }
    }

    @Test
    void reusesAnExactGradleModuleWithoutContactingForge() {
        File cached = fixture()
        File module = new File(directory, 'caches/modules-2/files-2.1/net.minecraftforge/bootstrap/2.1.8')
        File jar = new File(module, 'a9993e364706816aba3e25717850c26c9cd0d89d/bootstrap-2.1.8.jar')
        jar.parentFile.mkdirs()
        jar.text = 'abc'
        URI source = repository('unexpected')
        ForgeMavenizerCache.prepare(directory, directory, TARGET, source, source)
        assertEquals('abc', cached.text)
        assertEquals(0, requests)
    }

    @Test
    void downloadsSharedForgeAndMcpToolsOnlyOnce() {
        File cached = fixture()
        new File(directory, 'build-config/forge-modern/mavenizer.sha256').text =
                "${SHA256}  mcp-tools/${ARTIFACT}  26.3\n"
        URI source = repository('abc')
        ForgeMavenizerCache.prepare(directory, directory, TARGET, source, source)
        assertEquals('abc', cached.text)
        File cache = new File(directory, 'caches/minecraftforge/forgegradle/mavenizer/caches/maven')
        assertEquals('abc', new File(cache, 'mcp-tools/' + ARTIFACT).text)
        assertEquals(1, requests)
    }
}
