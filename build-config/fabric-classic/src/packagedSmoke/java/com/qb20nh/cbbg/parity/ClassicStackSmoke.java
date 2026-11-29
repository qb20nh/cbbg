package com.qb20nh.cbbg.parity;

import com.qb20nh.cbbg.parity.mixin.ClassicChatObservation;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

/** Checks settings, chat persistence and an ImmediatelyFast target in the combined profile. */
final class ClassicStackSmoke {
  private static final String CHAT_COMMAND = "/cbbg mode set demo";
  private static final String CHAT_MARKER = "CBBG combined-profile chat fixture";
  private final Screen settings;
  private boolean sentCommand;

  ClassicStackSmoke(Minecraft client) throws Exception {
    checkSignAtlas(client);
    settings =
        (Screen)
            Class.forName("com.terraformersmc.modmenu.ModMenu")
                .getMethod("getConfigScreen", String.class, Screen.class)
                .invoke(null, "cbbg", null);
    if (settings == null
        || !(settings.getTitle().getContents() instanceof TranslatableContents title)
        || !title.getKey().equals("cbbg.config.title")) {
      throw new AssertionError("Mod Menu did not expose CBBG settings");
    }
    client.setScreen(settings);
  }

  boolean tick(Minecraft client) throws Exception {
    if (!sentCommand) {
      if (client.screen != settings
          || settings.children().stream().noneMatch(AbstractWidget.class::isInstance)) {
        throw new AssertionError("Mod Menu's CBBG settings screen did not initialize its controls");
      }
      System.out.println("CBBG_CLASSIC_STACK_MODMENU_PASS");
      var chat = client.gui.getChat();
      chat.getRecentChat().clear();
      chat.addMessage(Component.literal(CHAT_MARKER));
      var screen = new ChatScreen("");
      client.setScreen(screen);
      screen.handleChatInput(CHAT_COMMAND, true);
      if (!Files.readString(client.gameDirectory.toPath().resolve("config/cbbg.json"))
          .contains("\"mode\": \"DEMO\"")) {
        throw new AssertionError("The chat command did not save CBBG demo mode");
      }
      sentCommand = true;
      return false;
    }
    verifyChatPersistence(client);
    client.setScreen(null);
    System.out.println("CBBG_CLASSIC_STACK_CHAT_PASS");
    return true;
  }

  private static void checkSignAtlas(Minecraft client) throws Exception {
    try (ClassicSignAtlasSmoke atlas = new ClassicSignAtlasSmoke(client)) {
      ClassicPackagedSmoke.command(client, "cbbg mode set enabled");
      ClassicPackagedSmoke.command(client, "cbbg format set rgba16f");
      atlas.resizeAndCheck(31, 19);
      ClassicPackagedSmoke.command(client, "cbbg mode set disabled");
      atlas.resizeAndCheck(47, 23);
    } finally {
      ClassicPackagedSmoke.command(client, "cbbg mode set enabled");
      client.getMainRenderTarget().bindWrite(true);
    }
    System.out.println("CBBG_CLASSIC_STACK_IMMEDIATELYFAST_PASS");
  }

  private static void verifyChatPersistence(Minecraft client) throws Exception {
    checkChat(client);
    Class<?> log = Class.forName("obro1961.chatpatches.chatlog.ChatLog");
    log.getMethod("serialize", boolean.class).invoke(null, false);
    var file = log.getDeclaredField("file");
    file.setAccessible(true);
    String saved = Files.readString((Path) file.get(null));
    if (!saved.contains(CHAT_COMMAND) || !saved.contains(CHAT_MARKER)) {
      throw new AssertionError("Chat Patches did not save the command and message");
    }
    var chat = client.gui.getChat();
    chat.clearMessages(false);
    chat.getRecentChat().clear();
    if (containsMarker(client) || !chat.getRecentChat().isEmpty()) {
      throw new AssertionError("Chat Patches fixture data did not clear");
    }
    log.getMethod("deserialize").invoke(null);
    log.getMethod("restore", Minecraft.class).invoke(null, client);
    checkChat(client);
  }

  private static void checkChat(Minecraft client) {
    if (!containsMarker(client) || !client.gui.getChat().getRecentChat().contains(CHAT_COMMAND)) {
      throw new AssertionError("Chat Patches lost the command or message");
    }
  }

  private static boolean containsMarker(Minecraft client) {
    return ((ClassicChatObservation) client.gui.getChat())
        .cbbg$messages().stream()
            .map(GuiMessage::content)
            .anyMatch(message -> message.getString().contains(CHAT_MARKER));
  }
}
