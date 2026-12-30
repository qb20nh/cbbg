package cbbg.gradle

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import java.util.jar.JarOutputStream

class DependencyPatchesTest {
    @TempDir File directory

    @Test
    void restoresDependenciesMissingFromLegacyLoomLaunches() {
        Map<String, String> modules = [
                'io.netty:netty-all:4.1.137.Final': 'io.netty:netty-buffer:4.1.137.Final',
                'com.google.guava:guava:33.8.0-jre': 'com.google.guava:failureaccess:1.0.3',
                'org.apache.commons:commons-compress:1.28.0': 'commons-codec:commons-codec:1.19.0',
                'com.example:unchanged:1': 'com.example:absent:1'
        ]
        (modules.keySet() + modules.values().findAll { !it.endsWith(':absent:1') }).each { String id ->
            def (group, name, version) = id.tokenize(':')
            File repo = new File(directory, "repo/${group.replace('.', '/')}/${name}/${version}")
            repo.mkdirs()
            new JarOutputStream(new FileOutputStream(new File(repo, "${name}-${version}.jar"))).close()
            def (g, n, v) = modules[id]?.tokenize(':') ?: []
            String dependency = g ? "<dependency><groupId>${g}</groupId><artifactId>${n}</artifactId><version>${v}</version></dependency>" : ''
            new File(repo, "${name}-${version}.pom").text = """<project><modelVersion>4.0.0</modelVersion>
<groupId>${group}</groupId><artifactId>${name}</artifactId><version>${version}</version>
<dependencies>${dependency}</dependencies></project>"""
        }
        new File(directory, 'settings.gradle').text = "rootProject.name = 'loom-libraries'\n"
        new File(directory, 'patches.gradle').text = new File(System.getProperty('cbbg.repository'),
                'build-config/game-classpaths.gradle').text
        new File(directory, 'build.gradle').text = '''
repositories { maven { url = uri('repo') } }
apply from: 'patches.gradle'
configurations {
    minecraftClientLibraries { transitive = false }
    minecraftServerLibraries { transitive = false }
    runtimeClasspath { extendsFrom minecraftClientLibraries, minecraftServerLibraries }
}
dependencies {
    minecraftClientLibraries('io.netty:netty-all:4.1.25.Final') { transitive = false }
    minecraftServerLibraries('com.google.guava:guava:15.0') { transitive = false }
    minecraftClientLibraries('org.apache.commons:commons-compress:1.8.1') { transitive = false }
    minecraftClientLibraries('com.example:unchanged:1') { transitive = false }
}
tasks.register('verifyLaunch') {
    doLast {
        assert configurations.runtimeClasspath.files*.name.sort() == [
            'commons-codec-1.19.0.jar', 'commons-compress-1.28.0.jar', 'failureaccess-1.0.3.jar',
            'guava-33.8.0-jre.jar', 'netty-all-4.1.137.Final.jar', 'netty-buffer-4.1.137.Final.jar', 'unchanged-1.jar'
        ]
    }
}
'''
        GradleRunner.create().withProjectDir(directory).withArguments('verifyLaunch', '--offline').build()
    }

    @Test
    void resolvesCompilerToolsAndStrictGameLibrariesWithoutDowngradingNewerVersions() {
        // Only the expected artifacts exist. Resolving the configurations also verifies
        // that a substitution actually supplies the file, even for an exact constraint.
        [
                'com.google.guava:guava:33.8.0-jre',
                'com.google.guava:guava:34.0.0-jre',
                'org.apache.commons:commons-compress:1.28.0',
                'org.apache.commons:commons-lang3:3.20.0',
                'org.apache.logging.log4j:log4j-slf4j18-impl:2.15.0',
                'org.apache.logging.log4j:log4j-core:2.26.1',
                'at.yawk.lz4:lz4-java:1.11.4',
                'io.netty:netty-handler:4.1.137.Final',
                'io.netty:netty-buffer:4.1.137.Final',
                'io.netty:netty-codec-http:4.2.19.Final'
        ].each { String coordinate ->
            def (group, name, version) = coordinate.tokenize(':')
            File repo = new File(directory, "repo/${group.replace('.', '/')}/${name}/${version}")
            repo.mkdirs()
            new JarOutputStream(new FileOutputStream(new File(repo, "${name}-${version}.jar"))).close()
        }
        new File(directory, 'settings.gradle').text = "rootProject.name = 'patched-inputs'\n"
        File script = new File(System.getProperty('cbbg.repository'), 'build-config/game-classpaths.gradle')
        new File(directory, 'patches.gradle').text = script.text
        new File(directory, 'build.gradle').text = '''
repositories { maven { url = uri('repo'); metadataSources { artifact() } } }
configurations { minecraft; runtimeClasspath; newer }
apply from: 'patches.gradle'
configurations { _compileJava_1; neoFormRuntimeExternalTools }
dependencies {
    minecraft 'com.google.guava:guava:21.0'
    minecraft 'org.apache.logging.log4j:log4j-slf4j18-impl:2.15.0'
    minecraft 'org.apache.logging.log4j:log4j-core:2.15.0'
    _compileJava_1 'org.lz4:lz4-java:1.8.0'
    _compileJava_1 'io.netty:netty-buffer:4.1.77.Final'
    _compileJava_1 'io.netty:netty-handler:4.1.77.Final'
    neoFormRuntimeExternalTools 'org.apache.commons:commons-compress:1.18'
    neoFormRuntimeExternalTools 'org.apache.commons:commons-lang3:3.9'
    runtimeClasspath('io.netty:netty-codec-http') { version { strictly '4.2.7.Final' } }
    newer 'com.google.guava:guava:34.0.0-jre'
}
tasks.register('verifyInputs') {
    doLast {
        assert configurations.minecraft.files.size() == 3
        assert configurations._compileJava_1.files.size() == 3
        assert configurations.neoFormRuntimeExternalTools.files.size() == 2
        assert configurations.runtimeClasspath.singleFile.name == 'netty-codec-http-4.2.19.Final.jar'
        assert configurations.newer.singleFile.name == 'guava-34.0.0-jre.jar'
    }
}
'''
        GradleRunner.create().withProjectDir(directory).withArguments('verifyInputs', '--offline').build()
    }
}
