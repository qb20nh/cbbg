package com.qb20nh.cbbg;

import com.qb20nh.cbbg.render.ForgeDither;
import java.util.List;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.EnumChatFormatting;

/** Registered only with Forge's client command handler. */
public final class ForgeCommand extends CommandBase {
  @Override
  public String getCommandName() {
    return "cbbg";
  }

  @Override
  public String getCommandUsage(ICommandSender sender) {
    return "/cbbg help";
  }

  @Override
  public int getRequiredPermissionLevel() {
    return 0;
  }

  @Override
  public boolean canCommandSenderUseCommand(ICommandSender sender) {
    return true;
  }

  @Override
  public void processCommand(ICommandSender sender, String[] args) {
    LegacyCommandGrammar.execute(
        "/cbbg " + String.join(" ", args),
        false,
        new LegacyCommandGrammar.Feedback() {
          @Override
          public Object translate(String key) {
            return new ChatComponentTranslation(key);
          }

          @Override
          public void send(boolean error, String key, Object... values) {
            ChatComponentTranslation text = new ChatComponentTranslation(key, values);
            if (error) text.getChatStyle().setColor(EnumChatFormatting.RED);
            sender.addChatMessage(text);
          }
        },
        () -> ForgeDither.renderer().regenerate(),
        () -> ForgeDither.renderer().reload());
  }

  @Override
  public List<String> addTabCompletionOptions(ICommandSender sender, String[] args) {
    return LegacyCommandGrammar.suggest("/cbbg " + String.join(" ", args), false);
  }
}
