package com.qb20nh.cbbg.parity;

import com.qb20nh.cbbg.gametest.ReleaseMapping;
import com.qb20nh.cbbg.parity.mixin.ClassicChatObservation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.util.FormattedCharSequence;

public final class ClassicVulkanSettings {
  private static final String GENERATE = "cbbg.config.button.generate_stbn";
  private static final String CONFIRM = "cbbg.config.confirm.regenerate_stbn.title";
  private static final String TOAST_TITLE = "cbbg.toast.stbn.title";
  private static final boolean CHECK_SETTINGS = Boolean.getBoolean("cbbg.test.vulkanSettings");
  private static boolean startToast = false;
  private static boolean completeToast = false;
  private static CompletableFuture<Void> generatingToastRendered =
      CompletableFuture.completedFuture(null);

  private enum Phase {
    OPEN,
    CONFIRM_CANCEL,
    CANCELLED,
    CONFIRM_GENERATE,
    GENERATING,
    RETURNED
  }

  private final Screen settings;
  private final Path manifest;
  private final String warmManifest;
  private Phase phase = Phase.OPEN;
  private long nextPresent;

  ClassicVulkanSettings(Minecraft client) throws Exception {
    settings = open(client);
    manifest = client.gameDirectory.toPath().resolve(".cbbg/stbn_64x64x8.sha256");
    warmManifest = Files.readString(manifest);
    Files.writeString(
        client.gameDirectory.toPath().resolve("vulkan-settings-warm.sha256"), warmManifest);
  }

  static Screen open(Minecraft client) throws ReflectiveOperationException {
    Screen screen;
    if (FabricLoader.getInstance().isModLoaded("modmenu")) {
      screen =
          (Screen)
              Class.forName("com.terraformersmc.modmenu.ModMenu")
                  .getMethod("getConfigScreen", String.class, Screen.class)
                  .invoke(null, "cbbg", null);
    } else {
      String mapped = ReleaseMapping.className("com.qb20nh.cbbg.config.gui.CbbgConfigScreen");
      screen =
          Class.forName(mapped)
              .asSubclass(Screen.class)
              .getConstructor(Screen.class)
              .newInstance((Screen) null);
    }
    if (screen == null || !titleIs(screen, "cbbg.config.title")) {
      throw new AssertionError("Could not open the packaged CBBG settings");
    }
    client.setScreen(screen);
    return screen;
  }

  public static void observeToast(Component title, List<FormattedCharSequence> lines, long time) {
    if (!CHECK_SETTINGS
        || !title.getString().equals(Component.translatable(TOAST_TITLE).getString())) return;
    StringBuilder message = new StringBuilder();
    for (var line : lines) {
      if (!message.isEmpty()) message.append(' ');
      line.accept(
          (index, style, codePoint) -> {
            message.appendCodePoint(codePoint);
            return true;
          });
    }
    String text = message.toString();
    if (!startToast
        && text.equals(Component.translatable("cbbg.toast.stbn.generating").getString())) {
      startToast = true;
      generatingToastRendered.complete(null);
      System.out.println("CBBG_CLASSIC_VULKAN_TOAST rendered=generating");
    }
    // ToastComponent reports zero visible time while the toast is sliding onto the screen.
    if (!completeToast
        && time > 0
        && text.equals(Component.translatable("cbbg.toast.stbn.complete").getString())) {
      completeToast = true;
      System.out.println("CBBG_CLASSIC_VULKAN_TOAST rendered=complete");
    }
  }

  boolean tick(Minecraft client, long presents) throws Exception {
    if (presents < nextPresent) return false;
    switch (phase) {
      case OPEN -> {
        requireScreen(client, settings);
        screenshot(client, "vulkan-settings.png");
        click(settings, GENERATE);
        phase = Phase.CONFIRM_CANCEL;
      }
      case CONFIRM_CANCEL -> {
        Screen confirm = requireConfirmation(client);
        screenshot(client, "vulkan-confirmation.png");
        click(confirm, "gui.no");
        phase = Phase.CANCELLED;
      }
      case CANCELLED -> {
        requireScreen(client, settings);
        checkCancelledGeneration(client);
        System.out.println("CBBG_CLASSIC_VULKAN_CONFIRMATION cancelled=unchanged");
        click(settings, GENERATE);
        phase = Phase.CONFIRM_GENERATE;
      }
      case CONFIRM_GENERATE -> {
        click(requireConfirmation(client), "gui.yes");
        requireScreen(client, settings);
        if (Files.exists(manifest)) {
          throw new AssertionError("Confirmed regeneration did not invalidate the warm cache");
        }
        holdCompletionForGeneratingToast();
        phase = Phase.GENERATING;
      }
      case GENERATING -> {
        if (!completeToast) return false;
        checkCompletedGeneration(client);
        screenshot(client, "vulkan-generation-complete.png");
        click(settings, "cbbg.config.button.done");
        phase = Phase.RETURNED;
      }
      case RETURNED -> {
        requireScreen(client, null);
        ClassicVulkanSmoke.checkSceneFormat(97);
        ClassicVulkanSmoke.capture(client, "vulkan-world.png", true);
        System.out.println("CBBG_CLASSIC_VULKAN_SETTINGS confirmations=2 chat=2 toasts=2");
        return true;
      }
    }
    nextPresent = presents + 12;
    return false;
  }

  private static void holdCompletionForGeneratingToast() throws ReflectiveOperationException {
    String owner = "com.qb20nh.cbbg.render.GenerationNotifications";
    var type = Class.forName(ReleaseMapping.className(owner));
    var pending =
        type.getDeclaredField(
            ReleaseMapping.memberName(owner, "java.util.concurrent.CompletableFuture pending"));
    if (!pending.trySetAccessible()) {
      throw new IllegalAccessException("Could not observe the CBBG generation notification");
    }
    if (!(pending.get(null) instanceof CompletableFuture<?> notification)) {
      throw new AssertionError("Confirmed regeneration did not start a CBBG notification");
    }
    // Keep the real generation result pending in the UI until the first toast has drawn.
    generatingToastRendered = new CompletableFuture<>();
    pending.set(null, CompletableFuture.allOf(notification, generatingToastRendered));
  }

  private void checkCancelledGeneration(Minecraft client) throws IOException {
    if (startToast
        || completeToast
        || chatCount(client, "generating", ChatFormatting.YELLOW) != 0
        || !Files.readString(manifest).equals(warmManifest)) {
      throw new AssertionError("Cancelling regeneration changed the warm Vulkan noise cache");
    }
  }

  private void checkCompletedGeneration(Minecraft client) throws IOException {
    if (!startToast
        || chatCount(client, "generating", ChatFormatting.YELLOW) != 1
        || chatCount(client, "complete", ChatFormatting.GREEN) != 1) {
      throw new AssertionError(
          "Expected one of each styled chat notification and both rendered toasts");
    }
    if (!Files.readString(manifest).equals(warmManifest) || ClassicVulkanSmoke.noiseWidth != 64) {
      throw new AssertionError("Regeneration changed deterministic noise or failed to upload it");
    }
  }

  private static void requireScreen(Minecraft client, Screen expected) {
    if (client.screen != expected) throw new AssertionError("Unexpected screen after click");
  }

  private static Screen requireConfirmation(Minecraft client) {
    if (client.screen instanceof ConfirmScreen confirm && titleIs(confirm, CONFIRM)) return confirm;
    throw new AssertionError("CBBG did not show its regeneration confirmation");
  }

  private static boolean titleIs(Screen screen, String key) {
    return screen.getTitle().getString().equals(Component.translatable(key).getString());
  }

  static void click(Screen screen, String translation) {
    String label = Component.translatable(translation).getString();
    var widget =
        screen.children().stream()
            .filter(AbstractWidget.class::isInstance)
            .map(AbstractWidget.class::cast)
            .filter(candidate -> candidate.getMessage().getString().equals(label))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No control with label " + label));
    if (!screen.mouseClicked(
        widget.getX() + widget.getWidth() / 2.0, widget.getY() + widget.getHeight() / 2.0, 0)) {
      throw new AssertionError("Control did not accept mouse input: " + label);
    }
  }

  private static long chatCount(Minecraft client, String state, ChatFormatting formatting) {
    var chat = (ClassicChatObservation) client.gui.getChat();
    String expected = Component.translatable("cbbg.chat.stbn." + state).getString();
    return chat.cbbg$messages().stream()
        .map(entry -> entry.content())
        .filter(message -> message.getString().equals(expected))
        .filter(
            message -> TextColor.fromLegacyFormat(formatting).equals(message.getStyle().getColor()))
        .count();
  }

  static void screenshot(Minecraft client, String file) throws Exception {
    try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
      if (image.getWidth() != client.getWindow().getWidth()
          || image.getHeight() != client.getWindow().getHeight()) {
        throw new AssertionError("Settings screenshot does not match the window size");
      }
      image.writeToFile(client.gameDirectory.toPath().resolve(file));
    }
  }
}
