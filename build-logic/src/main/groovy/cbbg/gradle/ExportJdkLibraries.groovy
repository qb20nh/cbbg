package cbbg.gradle

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.util.zip.CRC32

/** Exports target runtime-image classes solely for ProGuard library analysis. */
abstract class ExportJdkLibraries extends DefaultTask {
    @Internal abstract DirectoryProperty getRuntimeHome()
    @InputFile @PathSensitive(PathSensitivity.NONE) abstract RegularFileProperty getModulesFile()
    @InputFile @PathSensitive(PathSensitivity.NONE) abstract RegularFileProperty getFileSystemJar()
    @OutputFile abstract RegularFileProperty getOutputJar()

    @TaskAction void exportClasses() {
        File output = outputJar.get().asFile
        output.parentFile.mkdirs()
        File temporary = new File(output.parentFile, output.name + '.tmp')
        try {
            FileSystems.newFileSystem(URI.create('jrt:/'),
                    ['java.home': runtimeHome.get().asFile.absolutePath]).withCloseable { image ->
                def root = image.getPath('/modules')
                Map<String, Path> classes = new TreeMap<>()
                Files.walk(root).withCloseable { paths ->
                    paths.filter { Files.isRegularFile(it) && it.toString().endsWith('.class') &&
                            it.fileName.toString() != 'module-info.class' }.forEach { path ->
                        def relative = root.relativize(path)
                        String name = relative.subpath(1, relative.nameCount).toString().replace('\\', '/')
                        if (classes.put(name, path) != null) {
                            throw new GradleException('Duplicate runtime class: ' + name)
                        }
                    }
                }
                if (classes.isEmpty()) {
                    throw new GradleException('Target runtime image contains no classes')
                }
                // This local ProGuard input never ships. Store sorted classes once, without recompression.
                def timestamp = LocalDateTime.of(1980, 1, 1, 0, 0)
                new ZipArchiveOutputStream(new BufferedOutputStream(new FileOutputStream(temporary))).withCloseable { jar ->
                    classes.each { name, path ->
                        byte[] bytes = Files.readAllBytes(path)
                        def crc = new CRC32()
                        crc.update(bytes)
                        def entry = new ZipArchiveEntry(name)
                        entry.setTimeLocal(timestamp)
                        entry.setUnixMode(0100644)
                        entry.method = ZipArchiveEntry.STORED
                        entry.size = bytes.length
                        entry.crc = crc.value
                        jar.putArchiveEntry(entry)
                        jar.write(bytes)
                        jar.closeArchiveEntry()
                    }
                }
            }
            Files.move(temporary.toPath(), output.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }
}
