package com.qb20nh.cbbg.parity;

import com.qb20nh.cbbg.parity.mixin.ClassicChatObservation;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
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
    if (!ACTIVE || !title.getString().equals(I18n.get("cbbg.toast.stbn.title"))) {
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
    if (!started && text.equals(I18n.get("cbbg.toast.stbn.generating"))) {
      started = true;
      generatingToastRendered.complete(null);
      System.out.println(PREFIX + " rendered=generating");
    }
    // Visible time begins after the show animation.
    if (!completed && time > 0 && text.equals(I18n.get("cbbg.toast.stbn.complete"))) {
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
    String expected = I18n.get("cbbg.chat.stbn." + state);
    return chat.cbbg$messages().stream()
        .map(entry -> ClassicSmokeApi.message(entry))
        .filter(message -> message.getString().equals(expected));
  }
}
