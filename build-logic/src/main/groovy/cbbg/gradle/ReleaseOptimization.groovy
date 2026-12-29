package cbbg.gradle

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import proguard.gradle.ProGuardTask

import javax.inject.Inject

class ReleaseOptimization {
    final RegularFileProperty inputJar
    final RegularFileProperty outputJar
    final RegularFileProperty optimizedJar
    final RegularFileProperty mappingFile
    final RegularFileProperty rulesFile
    final RegularFileProperty usageFile
    final RegularFileProperty configurationFile
    final ConfigurableFileCollection libraryJars
    final ConfigurableFileCollection jdkLibraries
    private final Project project

    @Inject ReleaseOptimization(ObjectFactory objects, Project project) {
        this.project = project
        inputJar = objects.fileProperty()
        outputJar = objects.fileProperty()
        optimizedJar = objects.fileProperty()
        optimizedJar.convention(outputJar)
        mappingFile = objects.fileProperty()
        rulesFile = objects.fileProperty()
        usageFile = objects.fileProperty()
        configurationFile = objects.fileProperty()
        libraryJars = objects.fileCollection()
        jdkLibraries = objects.fileCollection()
    }

    void addLibrariesTo(ProGuardTask task) {
        libraryJars.files.each { task.libraryjars(it) }
        if (jdkLibraries.files.isEmpty()) {
            throw new org.gradle.api.GradleException('Release optimization requires target JDK libraries')
        }
        jdkLibraries.files.sort().each { library ->
            if (library.name.endsWith('.jmod')) {
                task.libraryjars(library, jarfilter: '!**.jar', filter: '!module-info.class')
            } else {
                task.libraryjars(library)
            }
        }
    }

    void targetJdk(JavaToolchainService toolchains, int javaVersion) {
        targetJdk(toolchains.launcherFor {
            languageVersion = JavaLanguageVersion.of(javaVersion)
        }.map { it.metadata.installationPath })
    }

    String getToolVersion() {
        ProguardMapping.VERSION
    }

    void targetJdk(Provider<Directory> targetHome) {
        jdkLibraries.from(JdkLibraries.select(project, targetHome,
                'exportReleaseJdkLibraries', 'intermediates/proguard/jdk-runtime.jar'))
    }
}
