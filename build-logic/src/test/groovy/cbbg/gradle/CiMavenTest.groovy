package cbbg.gradle

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CiMavenTest {
    @TempDir File directory

    @Test void routesForgePluginsAndCentralDependenciesToTheirOwnRepositories() {
        new File(directory, 'settings.gradle').text = '''
pluginManagement {
    repositories {
        maven {
            name = 'ForgePlugins'
            url = 'https://maven.minecraftforge.net/'
        }
    }
}
gradle.ext.forgePlugins = pluginManagement.repositories.ForgePlugins
rootProject.name = 'routing'
'''
        new File(directory, 'build.gradle').text = '''
repositories {
    add(gradle.ext.forgePlugins)
    maven {
        name = 'ForgeLibraries'
        url = 'https://maven.minecraftforge.net/'
    }
    mavenCentral()
    gradlePluginPortal()
    withType(MavenArtifactRepository).configureEach { repo ->
        def mirrors = ['https://maven.minecraftforge.net/': 'ForgeOrigin',
                       'https://maven.minecraftforge.net/releases/': 'ForgeReleases',
                       'https://repo.spongepowered.org/repository/maven-public/': 'SpongeForge']
        repo.url = uri('fixture/' + (mirrors[repo.url.toString()] ?: repo.name))
        repo.setArtifactUrls(repo.artifactUrls.collect { mirrors[it.toString()] }.findAll().collect { uri('fixture/' + it) })
        repo.metadataSources {
            mavenPom()
            artifact()
        }
    }
}
configurations { probe }
dependencies {
    probe 'net.ltgt.gradle:gradle-errorprone-plugin:1'
    probe 'org.cyclonedx:cyclonedx-gradle-plugin:1'
    probe 'gradle.plugin.org.jetbrains.gradle.plugin.idea-ext:gradle-idea-ext:1'
    probe 'com.modrinth.minotaur:com.modrinth.minotaur.gradle.plugin:1'
    probe 'com.modrinth.minotaur:Minotaur:1'
    probe 'org.cyclonedx:cyclonedx-core-java:1'
    probe 'fixture:fallback:1'
    probe 'net.minecraftforge:forgegradle:1'
    probe 'net.minecraftforge:jarjar-gradle:1'
    probe 'net.minecraftforge:unsafe:1'
    probe 'de.oceanlabs.mcp:mcp_config:1'
    probe 'cpw.mods:modlauncher:1'
    probe 'cpw.mods:securejarhandler:1'
    probe 'cpw.mods:bootstraplauncher:1'
    probe 'net.jodah:typetools:1'
    probe 'org.spongepowered:mixin:1'
    probe 'io.netty:netty-buffer:1'
    probe 'net.minecraftforge.gradle:net.minecraftforge.gradle.gradle.plugin:1'
    probe 'com.guardsquare:proguard-gradle:1'
}
tasks.register('verifyRouting') {
    doLast {
        def origins = configurations.probe.files.collectEntries { [(it.name): it.text] }
        assert origins == ['forgegradle-1.jar': 'ForgeReleases',
                'jarjar-gradle-1.jar': 'SpongeForge',
                'unsafe-1.jar': 'ForgeOrigin',
                'mcp_config-1.jar': 'ForgeReleases',
                'modlauncher-1.jar': 'ForgeReleases',
                'securejarhandler-1.jar': 'ForgeReleases',
                'bootstraplauncher-1.jar': 'NeoForgeBootstrap',
                'typetools-1.jar': 'ForgeReleases',
                'mixin-1.jar': 'SpongeForge',
                'netty-buffer-1.jar': 'MavenRepo',
                'net.minecraftforge.gradle.gradle.plugin-1.jar': 'SpongeForge',
                'proguard-gradle-1.jar': 'MavenRepo',
                'gradle-errorprone-plugin-1.jar': 'Gradle Central Plugin Repository',
                'cyclonedx-gradle-plugin-1.jar': 'Gradle Central Plugin Repository',
                'gradle-idea-ext-1.jar': 'Gradle Central Plugin Repository',
                'com.modrinth.minotaur.gradle.plugin-1.jar': 'Gradle Central Plugin Repository',
                'Minotaur-1.jar': 'Gradle Central Plugin Repository',
                'cyclonedx-core-java-1.jar': 'MavenRepo', 'fallback-1.jar': 'MavenCentralFallback']
    }
}
'''
        // A timeout stops resolution, so prefer the independent copy over both Forge endpoints.
        missingJar('SpongeForge', 'net.minecraftforge', 'forgegradle')
        module('SpongeForge', 'net/minecraftforge', 'jarjar-gradle')
        module('ForgeOrigin', 'net/minecraftforge', 'jarjar-gradle')
        // A missing descriptor still falls through to the original repository.
        module('ForgeOrigin', 'net/minecraftforge', 'unsafe')
        // The unversioned MCP alias can differ on a mirror. Use only official copies.
        module('SpongeForge', 'de/oceanlabs/mcp', 'mcp_config')
        module('ForgeReleases', 'de/oceanlabs/mcp', 'mcp_config')
        missingJar('ForgeOrigin', 'cpw.mods', 'modlauncher')
        module('ForgeReleases', 'cpw/mods', 'securejarhandler')
        module('NeoForgeBootstrap', 'cpw/mods', 'bootstraplauncher')
        module('ForgeOrigin', 'cpw/mods', 'bootstraplauncher')
        module('ForgeReleases', 'net/jodah', 'typetools')
        missingJar('ForgeOrigin', 'io.netty', 'netty-buffer')
        missingJar('ForgeOrigin', 'org.spongepowered', 'mixin')
        module('MavenRepo', 'io/netty', 'netty-buffer')
        module('SpongeForge', 'org/spongepowered', 'mixin')
        module('NeoForgeBootstrap', 'io/netty', 'netty-buffer')
        module('SpongeForge', 'io/netty', 'netty-buffer')
        module('SpongeForge', 'net/minecraftforge/gradle', 'net.minecraftforge.gradle.gradle.plugin')
        module('ForgeOrigin', 'net/minecraftforge/gradle', 'net.minecraftforge.gradle.gradle.plugin')
        module('ForgeOrigin', 'com/guardsquare', 'proguard-gradle')
        module('MavenRepo', 'com/guardsquare', 'proguard-gradle')

        // Deliberate shadows make a lookup at either Central endpoint observable offline.
        ['MavenRepo', 'MavenCentralFallback', 'Gradle Central Plugin Repository'].each { repo ->
            module(repo, 'net/ltgt/gradle', 'gradle-errorprone-plugin')
            module(repo, 'org/cyclonedx', 'cyclonedx-gradle-plugin')
            module(repo, 'gradle/plugin/org/jetbrains/gradle/plugin/idea-ext', 'gradle-idea-ext')
            module(repo, 'com/modrinth/minotaur', 'com.modrinth.minotaur.gradle.plugin')
            module(repo, 'com/modrinth/minotaur', 'Minotaur')
            module(repo, 'org/cyclonedx', 'cyclonedx-core-java')
            if (repo != 'MavenRepo') module(repo, 'fixture', 'fallback')
        }
        runner('verifyRouting').build()
    }

    @Test void keepsTheForgeEventBusSelectorOnForgeReleasesWithoutChangingFixedVersions() {
        new File(directory, 'settings.gradle').text = "rootProject.name = 'cbbg-forge-classic'"
        for (String version : ['10.0.8', '10.0.9', '10.0.10']) {
            File jar = new File(directory, "repo/cpw/mods/modlauncher/${version}/modlauncher-${version}.jar")
            jar.parentFile.mkdirs()
            jar.text = version
        }
        new File(directory, 'build.gradle').text = '''
repositories { maven { url = uri('repo'); metadataSources { artifact() } } }
configurations { eventBus; fixed }
dependencies {
    eventBus 'cpw.mods:modlauncher:10.0.+'
    fixed 'cpw.mods:modlauncher:10.0.8'
}
tasks.register('verifyLauncher') {
    doLast {
        assert configurations.eventBus.singleFile.text == '10.0.9'
        assert configurations.fixed.singleFile.text == '10.0.8'
    }
}
'''
        runner('verifyLauncher').build()
    }

    @Test void rejectsAnUnexpectedJarJarWorkerBeforeExecution() {
        // Register the same plugin ID and worker input without making TestKit download Forge.
        new File(directory, 'settings.gradle').text = "rootProject.name = 'jarjar'"
        File marker = new File(directory, 'plugin/META-INF/gradle-plugins/net.minecraftforge.jarjar.properties')
        marker.parentFile.mkdirs()
        marker.text = 'implementation-class=org.gradle.api.plugins.BasePlugin'
        File tool = new File(directory, 'repo/net/minecraftforge/JarJarMetadata/0.3.33/JarJarMetadata-0.3.33-fatjar.jar')
        tool.parentFile.mkdirs()
        tool.text = 'unexpected'
        new File(directory, 'build.gradle').text = '''
buildscript { dependencies { classpath files('plugin') } }
apply plugin: 'net.minecraftforge.jarjar'
repositories { maven { url = uri('repo'); metadataSources { artifact() } } }
abstract class Metadata extends DefaultTask {
    @Classpath abstract ConfigurableFileCollection getWorkerClasspath()
}
tasks.register('jarJarMetadata', Metadata) {
    doLast { throw new GradleException('Unverified worker reached execution') }
}
'''
        assert runner('jarJarMetadata').buildAndFail().output.contains('JarJarMetadata checksum mismatch')
    }

    private GradleRunner runner(String task) {
        // CI must supply the mirror to TestKit itself, including builds without explicit init scripts.
        def args = ['--offline', task]
        if (System.getenv('GITHUB_ACTIONS') != 'true') {
            def init = new File(System.getProperty('cbbg.repository'), 'gradle/ci-maven.init.gradle')
            args.addAll(['--init-script', init.absolutePath])
        }
        GradleRunner.create().withProjectDir(directory).withArguments(args)
    }

    private void missingJar(String repo, String group, String name, String fallback = 'ForgeReleases') {
        String path = group.replace('.', '/')
        File pom = new File(directory, "fixture/${repo}/${path}/${name}/1/${name}-1.pom")
        pom.parentFile.mkdirs()
        pom.text = "<project><modelVersion>4.0.0</modelVersion><groupId>${group}</groupId>" +
                "<artifactId>${name}</artifactId><version>1</version></project>"
        module(fallback, path, name)
    }

    private void module(String repo, String group, String name) {
        File jar = new File(directory, "fixture/${repo}/${group}/${name}/1/${name}-1.jar")
        jar.parentFile.mkdirs()
        jar.text = repo
    }
}
