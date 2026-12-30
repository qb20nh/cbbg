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
    mavenCentral()
    gradlePluginPortal()
    withType(MavenArtifactRepository).configureEach { repo ->
        repo.url = uri("fixture/${repo.name}")
        repo.setArtifactUrls([])
        repo.metadataSources { artifact() }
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
    probe 'net.minecraftforge.gradle:net.minecraftforge.gradle.gradle.plugin:1'
    probe 'com.guardsquare:proguard-gradle:1'
}
tasks.register('verifyRouting') {
    doLast {
        def origins = configurations.probe.files.collectEntries { [(it.name): it.text] }
        assert origins == ['forgegradle-1.jar': 'ForgePlugins',
                'net.minecraftforge.gradle.gradle.plugin-1.jar': 'ForgePlugins',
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
        // The plugin repository must serve Forge itself, even when it also mirrors Central.
        module('ForgePlugins', 'net/minecraftforge', 'forgegradle')
        module('ForgePlugins', 'net/minecraftforge/gradle', 'net.minecraftforge.gradle.gradle.plugin')
        module('ForgePlugins', 'com/guardsquare', 'proguard-gradle')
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
        // CI must supply the mirror to TestKit itself, including builds without explicit init scripts.
        def args = ['--offline', 'verifyRouting']
        if (System.getenv('GITHUB_ACTIONS') != 'true') {
            def init = new File(System.getProperty('cbbg.repository'), 'gradle/ci-maven.init.gradle')
            args.addAll(['--init-script', init.absolutePath])
        }
        GradleRunner.create().withProjectDir(directory).withArguments(args).build()
    }

    private void module(String repo, String group, String name) {
        File jar = new File(directory, "fixture/${repo}/${group}/${name}/1/${name}-1.jar")
        jar.parentFile.mkdirs()
        jar.text = repo
    }
}
