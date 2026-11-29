package com.qb20nh.cbbg.parity;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.qb20nh.cbbg.parity.mixin.ClassicChatObservation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.ClientCommandHandler;
import org.jspecify.annotations.NullMarked;

/** Exercises the installed client's command dispatcher and visible feedback. */
@NullMarked
final class ForgeCommandSmoke {
  private static final Path CONFIG = Path.of("config/cbbg.json");
  private static final Path MANIFEST = Path.of(".cbbg/stbn_32x32x16.sha256");
  private long drawsAtCompletion = -1;

  ForgeCommandSmoke(Minecraft client) throws Exception {
    JsonObject initial = settings();
    command(client, "help", 1, "root.help.header");
    command(client, "mode", 1, "mode.current", Component.translatable("cbbg.mode.enabled"));
    command(client, "mode set unknown", 0, "mode.invalid", "unknown");
    command(client, "format set rgba8", 0, "format.rgba8_not_selectable");
    command(client, "format set unknown", 0, "format.invalid", "unknown");
    command(client, "stbn size 24", 0, "stbn.size.invalid_pow2");
    command(client, "stbn depth 12", 0, "stbn.depth.invalid_pow2");
    if (!initial.equals(settings())) {
      throw new AssertionError("Rejected commands modified the saved settings");
    }
    command(
        client,
        "format set rgba16f",
        1,
        "format.set",
        Component.translatable("cbbg.pixel_format.rgba16f"));
    command(client, "stbn size 32", 1, "stbn.size.set", 32);
    command(client, "stbn depth 16", 1, "stbn.depth.set", 16);
    command(client, "stbn seed -7", 1, "stbn.seed.set", -7);
    command(client, "notification chat true", 1, "notification.chat.current", true);
    JsonObject chatOnly = settings();
    if (!chatOnly.get("notifyChat").getAsBoolean() || chatOnly.get("notifyToast").getAsBoolean()) {
      throw new AssertionError("Chat command did not independently enable chat");
    }
    command(client, "notification toast true", 1, "notification.toast.current", true);
    JsonObject expected = initial.deepCopy();
    expected.addProperty("stbnSize", 32);
    expected.addProperty("stbnDepth", 16);
    expected.addProperty("stbnSeed", -7);
    expected.addProperty("notifyChat", true);
    expected.addProperty("notifyToast", true);
    if (!expected.equals(settings()) || Files.exists(MANIFEST)) {
      throw new AssertionError("Unexpected settings or cache before generation");
    }
    ForgeNoiseLifetime.beginReplacement();
    command(client, "stbn generate", 1, "stbn.generating");
  }

  boolean tick(Minecraft client) throws Exception {
    if (!Files.isRegularFile(MANIFEST)) return false;
    if (drawsAtCompletion < 0) drawsAtCompletion = ForgePackagedSmoke.ditherDraws();
    if (ForgePackagedSmoke.ditherDraws() - drawsAtCompletion < 6) return false;
    if (!ForgeNoiseLifetime.replacementReady()) return false;
    ClassicOpenGlLifecycle.checkTarget(client);
    Files.copy(MANIFEST, Path.of("commands-noise.sha256"));
    Files.copy(CONFIG, Path.of("final-cbbg.json"));
    return true;
  }

  private static JsonObject settings() throws IOException {
    return JsonParser.parseString(Files.readString(CONFIG)).getAsJsonObject();
  }

  private static void command(
      Minecraft client, String command, int expected, String feedbackKey, Object... args)
      throws Exception {
    var dispatcher = ClientCommandHandler.getDispatcher();
    var chat = (ClassicChatObservation) client.gui.getChat();
    String feedback = Component.translatable("cbbg.command." + feedbackKey, args).getString();
    long before = count(chat, feedback);
    if (dispatcher == null
        || dispatcher.execute("cbbg " + command, ClientCommandHandler.getSource()) != expected
        || count(chat, feedback) <= before) {
      throw new AssertionError("Unexpected command result or feedback: " + command);
    }
    System.out.println("CBBG_FORGE_COMMAND result=" + expected + " " + command);
  }

  private static long count(ClassicChatObservation chat, String message) {
    return chat.cbbg$messages().stream()
        .filter(entry -> entry.content().getString().equals(message))
        .count();
  }
}
