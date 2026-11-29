package com.qb20nh.cbbg.parity;

import com.qb20nh.cbbg.parity.mixin.ClassicChatObservation;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Observes Minecraft's native notification UI in the installed-client fixtures. */
@NullMarked
public final class ClassicNotificationObservation {
  private static final boolean FORGE = Boolean.getBoolean("cbbg.test.forge.notifications");
  private static final boolean ACTIVE = FORGE || Boolean.getBoolean("cbbg.test.vulkanSettings");
  private static final String PREFIX =
      FORGE ? "CBBG_FORGE_NOTIFICATION_TOAST" : "CBBG_CLASSIC_VULKAN_TOAST";
  private static final CompletableFuture<@Nullable Void> generatingToastRendered =
      new CompletableFuture<>();
  private static boolean started = false;
  private static boolean completed = false;

  private ClassicNotificationObservation() {}

  public static void observeToast(Component title, List<FormattedCharSequence> lines, long time) {
    if (!ACTIVE
        || !title.getString().equals(Component.translatable("cbbg.toast.stbn.title").getString())) {
      return;
    }
    var message = new StringBuilder();
    for (var line : lines) {
      if (!message.isEmpty()) message.append(' ');
      line.accept(
          (index, style, codePoint) -> {
            message.appendCodePoint(codePoint);
            return true;
          });
    }
    String text = message.toString();
    if (!started && text.equals(Component.translatable("cbbg.toast.stbn.generating").getString())) {
      started = true;
      generatingToastRendered.complete(null);
      System.out.println(PREFIX + " rendered=generating");
    }
    // Visible time begins after the show animation.
    if (!completed
        && time > 0
        && text.equals(Component.translatable("cbbg.toast.stbn.complete").getString())) {
      completed = true;
      System.out.println(PREFIX + " rendered=complete");
    }
  }

  static CompletableFuture<@Nullable Void> generatingToastRendered() {
    return generatingToastRendered;
  }

  static boolean started() {
    return started;
  }

  static boolean completed() {
    return completed;
  }

  static long chatCount(Minecraft client, String state, ChatFormatting formatting) {
    var color = TextColor.fromLegacyFormat(formatting);
    return matchingChat(client, state)
        .filter(message -> java.util.Objects.equals(color, message.getStyle().getColor()))
        .count();
  }

  static long chatCount(Minecraft client, String state) {
    return matchingChat(client, state).count();
  }

  private static Stream<Component> matchingChat(Minecraft client, String state) {
    var chat = (ClassicChatObservation) client.gui.getChat();
    String expected = Component.translatable("cbbg.chat.stbn." + state).getString();
    return chat.cbbg$messages().stream()
        .map(entry -> entry.content())
        .filter(message -> message.getString().equals(expected));
  }
}
