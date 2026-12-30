package cbbg.gradle;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.gradle.api.Project;
import org.gradle.api.artifacts.transform.CacheableTransform;
import org.gradle.api.artifacts.transform.InputArtifact;
import org.gradle.api.artifacts.transform.TransformAction;
import org.gradle.api.artifacts.transform.TransformOutputs;
import org.gradle.api.artifacts.transform.TransformParameters;
import org.gradle.api.artifacts.type.ArtifactTypeDefinition;
import org.gradle.api.attributes.Attribute;
import org.gradle.api.file.FileSystemLocation;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Adapts the historical Mojang callers in Gradle's development copies only. */
@CacheableTransform
public abstract class LegacyGameTransform implements TransformAction<TransformParameters.None> {
  private static final String BUFFER = "io/netty/buffer/ByteBuf";
  private static final String BRIDGE = "com/qb20nh/cbbg/dev/LegacyPacketBuffer";
  private static final String KEY = "io/netty/util/AttributeKey";
  private static final String CONCURRENT = "com/google/common/util/concurrent/";
  private static final String OBJECTS = "com/google/common/base/Objects";
  private static final String MORE_OBJECTS = "com/google/common/base/MoreObjects";

  public static void configure(Project project) {
    var compatible = Attribute.of("com.qb20nh.cbbg.current-libraries", Boolean.class);
    var type = ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE;
    var dependencies = project.getDependencies();
    dependencies.getArtifactTypes().getByName("jar").getAttributes().attribute(compatible, false);
    dependencies.registerTransform(
        LegacyGameTransform.class,
        spec -> {
          spec.getFrom().attribute(type, "jar").attribute(compatible, false);
          spec.getTo().attribute(type, "jar").attribute(compatible, true);
        });
    // RFG prepends the SDK to the ordinary client classpath.
    var paths =
        Set.of("compileClasspath", "runtimeClasspath", "vanilla_minecraft", "patchedMinecraft");
    project
        .getConfigurations()
        .configureEach(
            config -> {
              if (paths.contains(config.getName())) {
                config.getAttributes().attribute(compatible, true);
              }
            });
  }

  @InputArtifact
  @PathSensitive(PathSensitivity.NAME_ONLY)
  public abstract Provider<FileSystemLocation> getInputArtifact();

  @Override
  public void transform(TransformOutputs outputs) {
    Path original = getInputArtifact().get().getAsFile().toPath();
    String name = original.getFileName().toString();
    boolean oldAuth = name.equals("authlib-1.5.21.jar");
    boolean oldRealms = name.equals("realms-1.10.22.jar");
    boolean legacyGame =
        name.startsWith("minecraft-merged-")
            && (name.contains("-1.7.10-net.legacyfabric.yarn.")
                || name.contains("-1.12.2-net.legacyfabric.yarn."));
    if (!oldAuth && !oldRealms && !legacyGame) {
      outputs.file(original.toFile());
      return;
    }
    Path copy = outputs.file(name).toPath();
    try {
      Files.copy(original, copy);
      try (FileSystem jar = FileSystems.newFileSystem(copy, Map.of())) {
        if (oldAuth) {
          update(jar, "com/mojang/util/QueueLogAppender");
        } else if (oldRealms) {
          update(jar, "com/mojang/realmsclient/gui/screens/RealmsResourcePackScreen");
        } else {
          update(jar, "net/minecraft/client/MinecraftClient");
          if (name.contains("-1.7.10-")) {
            update(jar, "net/minecraft/util/PacketByteBuf");
            update(jar, "net/minecraft/network/ClientConnection");
            update(jar, "net/minecraft/client/twitch/StreamMetadata");
            update(jar, "net/minecraft/client/twitch/TwitchAuth");
          } else {
            update(jar, "net/minecraft/server/MinecraftServer");
            update(jar, "net/minecraft/client/world/ChunkRenderThread");
            update(jar, "net/minecraft/client/network/ClientPlayNetworkHandler");
            update(jar, "net/minecraft/client/network/ClientPlayNetworkHandler$1$1");
            update(jar, "net/minecraft/client/resource/ResourcePackLoader");
          }
        }
      }
    } catch (IOException error) {
      throw new java.io.UncheckedIOException("Could not adapt " + original, error);
    }
  }

  private static void update(FileSystem jar, String name) throws IOException {
    Path entry = jar.getPath(name + ".class");
    ClassReader reader = new ClassReader(Files.readAllBytes(entry));
    ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
    reader.accept(
        new ClassVisitor(Opcodes.ASM9, writer) {
          @Override
          public void visit(
              int version,
              int access,
              String owner,
              String signature,
              String parent,
              String[] interfaces) {
            super.visit(
                version,
                access,
                owner,
                signature,
                BUFFER.equals(parent) ? BRIDGE : parent,
                interfaces);
          }

          @Override
          public MethodVisitor visitMethod(
              int access, String method, String desc, String signature, String[] exceptions) {
            return new Calls(super.visitMethod(access, method, desc, signature, exceptions));
          }
        },
        0);
    Files.write(entry, writer.toByteArray());
  }

  private static final class Calls extends MethodVisitor {
    private boolean allocatingKey;

    Calls(MethodVisitor visitor) {
      super(Opcodes.ASM9, visitor);
    }

    // Netty 4.1 creates keys with a factory. Remove NEW and its matching DUP.
    @Override
    public void visitTypeInsn(int opcode, String type) {
      if (opcode == Opcodes.NEW && KEY.equals(type)) {
        allocatingKey = true;
      } else {
        super.visitTypeInsn(opcode, type);
      }
    }

    @Override
    public void visitInsn(int opcode) {
      if (allocatingKey && opcode == Opcodes.DUP) {
        allocatingKey = false;
      } else {
        super.visitInsn(opcode);
      }
    }

    @Override
    public void visitMethodInsn(
        int opcode, String owner, String method, String desc, boolean isInterface) {
      if (owner.equals(CONCURRENT + "Futures")) {
        if (method.equals("immediateFailedCheckedFuture")) {
          method = "immediateFailedFuture";
          desc = "(Ljava/lang/Throwable;)L" + CONCURRENT + "ListenableFuture;";
        } else if (method.equals("addCallback") && desc.endsWith("/FutureCallback;)V")) {
          // The former two-argument overload ran on the completing thread.
          super.visitMethodInsn(
              Opcodes.INVOKESTATIC,
              CONCURRENT + "MoreExecutors",
              "directExecutor",
              "()Ljava/util/concurrent/Executor;",
              false);
          desc = desc.replace(")V", "Ljava/util/concurrent/Executor;)V");
        }
      } else if ((owner.equals(OBJECTS) && method.equals("toStringHelper"))
          || owner.equals(OBJECTS + "$ToStringHelper")) {
        owner = owner.replace(OBJECTS, MORE_OBJECTS);
        desc = desc.replace(OBJECTS, MORE_OBJECTS);
      } else if (owner.equals(KEY) && method.equals("<init>")) {
        opcode = Opcodes.INVOKESTATIC;
        method = "newInstance";
        desc = "(Ljava/lang/String;)L" + KEY + ";";
      } else if (owner.equals(BUFFER) && method.equals("<init>")) {
        super.visitVarInsn(Opcodes.ALOAD, 1);
        owner = BRIDGE;
        desc = "(L" + BUFFER + ";)V";
      } else if (owner.equals(BUFFER) && method.startsWith("forEachByte")) {
        desc = desc.replace(BUFFER + "Processor", "io/netty/util/ByteProcessor");
      } else if (owner.equals("org/apache/logging/log4j/core/helpers/Strings")) {
        owner = "org/apache/logging/log4j/util/Strings";
      } else if (owner.equals("org/apache/logging/log4j/core/layout/PatternLayout")
          && method.equals("createLayout")) {
        // Authlib 1.5.21's fallback passes five nulls for the default layout.
        for (int index = 0; index < 5; index++) {
          super.visitInsn(Opcodes.POP);
        }
        method = "createDefaultLayout";
        desc = "()L" + owner + ";";
      }
      super.visitMethodInsn(opcode, owner, method, desc, isInterface);
    }
  }
}
