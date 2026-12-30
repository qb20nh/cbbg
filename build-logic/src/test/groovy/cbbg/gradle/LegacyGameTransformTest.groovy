package cbbg.gradle

import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class LegacyGameTransformTest {
    @TempDir File directory

    @Test
    void adaptsOnlyTheDevelopmentCopyAndRunsTheCallbackOnTheCompletingThread() {
        String owner = 'com/mojang/realmsclient/gui/screens/RealmsResourcePackScreen'
        byte[] original = oldCallback(owner)
        ['realms-1.10.22.jar', 'other.jar'].each { name ->
            new JarOutputStream(new FileOutputStream(new File(directory, name))).withCloseable { jar ->
                jar.putNextEntry(new JarEntry(owner + '.class'))
                jar.write(original)
            }
        }

        new File(directory, 'settings.gradle').text = "rootProject.name = 'legacy-launch'\n"
        new File(directory, 'build.gradle').text = '''
plugins {
    id 'java'
    id 'cbbg.packaging' apply false
}
configurations { vanilla_minecraft; patchedMinecraft; untouched }
cbbg.gradle.LegacyGameTransform.configure(project)
dependencies {
    implementation files('realms-1.10.22.jar', 'other.jar')
    vanilla_minecraft files('realms-1.10.22.jar')
    patchedMinecraft files('realms-1.10.22.jar')
    untouched files('realms-1.10.22.jar')
}
tasks.register('verifyInputs') {
    doLast {
        File copy = configurations.runtimeClasspath.files.find { it.name == 'realms-1.10.22.jar' }
        assert copy != file('realms-1.10.22.jar')
        assert configurations.runtimeClasspath.files == [copy, file('other.jar')] as Set
        assert configurations.compileClasspath.files.contains(copy)
        assert configurations.vanilla_minecraft.singleFile == copy
        assert configurations.patchedMinecraft.singleFile == copy
        assert configurations.untouched.singleFile == file('realms-1.10.22.jar')
        file('copy.txt').text = copy.absolutePath
    }
}
'''
        File input = new File(directory, 'realms-1.10.22.jar')
        byte[] bytes = input.bytes
        GradleRunner.create().withProjectDir(directory).withPluginClasspath()
                .withArguments('verifyInputs', '--offline').build()
        assert input.bytes == bytes

        File copy = new File(new File(directory, 'copy.txt').text)
        new URLClassLoader([copy.toURI().toURL()] as URL[], getClass().classLoader).withCloseable { loader ->
            def caller = loader.loadClass(owner.replace('/', '.'))
            def calls = []
            caller.register(Futures.immediateFuture(42), [
                    onSuccess: { value -> calls << [value, Thread.currentThread()] },
                    onFailure: { error -> throw error }
            ] as FutureCallback)
            assert calls == [[42, Thread.currentThread()]]
        }
    }

    // Generate just the old two-argument call. The vulnerable Guava JAR isn't needed.
    private static byte[] oldCallback(String owner) {
        String pkg = 'com/google/common/util/concurrent/'
        String descriptor = "(L${pkg}ListenableFuture;L${pkg}FutureCallback;)V"
        def writer = new ClassWriter(0)
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, owner, null, 'java/lang/Object', null)
        def method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, 'register', descriptor, null, null)
        method.visitCode()
        method.visitVarInsn(Opcodes.ALOAD, 0)
        method.visitVarInsn(Opcodes.ALOAD, 1)
        method.visitMethodInsn(Opcodes.INVOKESTATIC, pkg + 'Futures', 'addCallback', descriptor, false)
        method.visitInsn(Opcodes.RETURN)
        method.visitMaxs(2, 2)
        method.visitEnd()
        writer.visitEnd()
        writer.toByteArray()
    }
}
