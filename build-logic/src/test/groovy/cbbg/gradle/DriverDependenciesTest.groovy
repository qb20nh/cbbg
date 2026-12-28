package cbbg.gradle

import groovy.json.JsonOutput
import org.gradle.api.GradleException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import javax.tools.ToolProvider
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.ZipFile

import static org.junit.jupiter.api.Assertions.*

class DriverDependenciesTest {
    @TempDir File directory

    @Test void tracksTransitiveHelpersButNotOtherSuites() {
        File driver = fixture('return 1;', 'return 2;')
        Map before = DriverDependencies.inventory(driver)
        assertTrue(before.files.keySet().containsAll(['Test.class', 'Helper.class', 'Leaf.class', 'fabric.mod.json']))
        assertFalse(before.files.containsKey('Other.class'))
        Map unrelated = DriverDependencies.inventory(fixture('return 1;', 'return 3;'))
        assertEquals(before.files, unrelated.files)
        assertNotEquals(before.driver_sha256, unrelated.driver_sha256)
        Map changed = DriverDependencies.inventory(fixture('return 4;', 'return 3;'))
        assertNotEquals(before.files, changed.files)
        assertNotEquals(before.files['Leaf.class'], changed.files['Leaf.class'])
    }

    @Test void reflectionRequiresEveryPackagedHelper() {
        Map dependencies = DriverDependencies.inventory(fixture('return 1;', 'return 2;', true))
        assertTrue(dependencies.files.containsKey('Reflective.class'))
        assertTrue(dependencies.files.containsKey('Other.class'))
    }

    @Test void aRemovedReferencedHelperRequiresTheFullArchive() {
        File original = fixture('return 1;', 'return 2;')
        File missing = new File(directory, 'missing.jar')
        new ZipFile(original).withCloseable { input ->
            new ZipOutputStream(new FileOutputStream(missing)).withCloseable { output ->
                input.entries().each { entry ->
                    if (entry.name != 'Leaf.class') {
                        output.putNextEntry(new ZipEntry(entry.name))
                        output.write(input.getInputStream(entry).withCloseable { it.bytes })
                        output.closeEntry()
                    }
                }
            }
        }
        assertTrue(DriverDependencies.inventory(missing).full_archive)
    }

    @Test void tracksMixinOnlyDriversWithoutEntrypoints() {
        Map inventory = DriverDependencies.inventory(fixture('return 1;', 'return 2;', false, true))
        assertTrue(inventory.complete)
        assertEquals(['probe/Test.class', 'probe/Helper.class', 'probe/Leaf.class',
                      'fabric.mod.json', 'probe.mixins.json'] as Set, inventory.files.keySet())
    }

    @Test void bindsNeoForgeMetadataAndInventoriesTheEntireDriver() {
        File metadata = new File(directory, 'neoforge.mods.toml')
        String packageVersion = '1.0.0-beta.2+mc26.3-neoforge'
        String template = '[[mods]]\nmodId = "cbbg_neoforge_parity"\n' +
                '[[dependencies.cbbg_neoforge_parity]]\nmodId = "cbbg_lib"\nversionRange = "[${libraryVersion}]"\n'
        metadata.text = template.replace('${libraryVersion}', packageVersion)
        File driver = new File(directory, 'neo-driver.jar')
        Map entries = ['META-INF/neoforge.mods.toml': metadata.text, 'Test.class': 'class bytes',
                       'cbbg-iris-fixture/final.fsh': 'shader bytes']
        new ZipOutputStream(new FileOutputStream(driver)).withCloseable { output ->
            entries.each { name, content ->
                output.putNextEntry(new ZipEntry(name))
                output.write(content.getBytes('UTF-8'))
                output.closeEntry()
            }
        }
        Map inventory = DriverDependencies.inventory(driver, metadata)
        assertTrue(inventory.complete)
        assertTrue(inventory.full_archive)
        assertEquals(entries.keySet(), inventory.files.keySet())
        assertEquals(CandidateFiles.sha256(driver), inventory.driver_sha256)
        assertThrows(GradleException) { DriverDependencies.inventory(fixture('return 1;', 'return 2;'), metadata) }
        assertThrows(GradleException) { DriverDependencies.inventory(driver, metadata, packageVersion) }
        metadata.text = template
        assertEquals(inventory, DriverDependencies.inventory(driver, metadata, packageVersion))
        assertThrows(GradleException) {
            DriverDependencies.inventory(driver, metadata, '1.0.0-beta.1+mc26.3-neoforge')
        }
        metadata.text = '[[mods]]\nmodId = "another_mod"\n'
        assertThrows(GradleException) { DriverDependencies.inventory(driver, metadata) }
    }


    private File fixture(String leaf, String other, boolean reflection = false, boolean mixinOnly = false) {
        Map sources = [Test: 'public class Test { public void run() throws Exception { Helper.run(); ' +
                           (reflection ? 'Class.forName("Reflective");' : '') + ' } }',
                       Helper: 'class Helper { static int run() { return Leaf.run(); } }',
                       Leaf: 'class Leaf { static int run() { ' + leaf + ' } }',
                       Reflective: 'class Reflective {}', Other: 'class Other { int run() { ' + other + ' } }']
        List<String> arguments = ['-g:none', '-d', directory.absolutePath]
        sources.each { name, text ->
            File source = new File(directory, name + '.java')
            source.text = mixinOnly ? 'package probe; ' + text : text
            arguments.add(source.absolutePath)
        }
        assertEquals(0, ToolProvider.systemJavaCompiler.run(null, null, null, arguments as String[]))
        File jar = new File(directory, 'driver.jar')
        new ZipOutputStream(new FileOutputStream(jar)).withCloseable { output ->
            sources.keySet().each { name ->
                String path = (mixinOnly ? 'probe/' : '') + name + '.class'
                output.putNextEntry(new ZipEntry(path))
                output.write(new File(directory, path).bytes)
                output.closeEntry()
            }
            output.putNextEntry(new ZipEntry('fabric.mod.json'))
            Map metadata = mixinOnly ? [mixins: ['probe.mixins.json']] : [entrypoints: ['fabric-client-gametest': ['Test']]]
            output.write(JsonOutput.toJson(metadata).getBytes('UTF-8'))
            output.closeEntry()
            if (mixinOnly) {
                output.putNextEntry(new ZipEntry('probe.mixins.json'))
                output.write(JsonOutput.toJson(['package': 'probe', client: ['Test']]).getBytes('UTF-8'))
                output.closeEntry()
            }
        }
        jar
    }
}
