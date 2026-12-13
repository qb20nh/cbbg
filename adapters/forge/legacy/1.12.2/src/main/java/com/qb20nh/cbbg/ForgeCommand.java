package com.qb20nh.cbbg;

import com.qb20nh.cbbg.render.ForgeDither;
import java.util.List;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.util.text.TextFormatting;

/** Registered only with Forge's client command handler. */
public final class ForgeCommand extends CommandBase {
  @Override
  public String getName() {
    return "cbbg";
  }

  @Override
  public String getUsage(ICommandSender sender) {
    return "/cbbg help";
  }

  @Override
  public int getRequiredPermissionLevel() {
    return 0;
  }

  @Override
  public boolean checkPermission(MinecraftServer server, ICommandSender sender) {
    return true;
  }

  @Override
  public void execute(MinecraftServer server, ICommandSender sender, String[] args) {
    LegacyCommandGrammar.execute(
        "/cbbg " + String.join(" ", args),
        true,
        new LegacyCommandGrammar.Feedback() {
          public Object translate(String key) {
            return new TextComponentTranslation(key);
          }

          public void send(boolean error, String key, Object... values) {
            TextComponentTranslation message = new TextComponentTranslation(key, values);
            if (error) message.getStyle().setColor(TextFormatting.RED);
            sender.sendMessage(message);
          }
        },
        () -> ForgeDither.renderer().regenerate(),
        () -> ForgeDither.renderer().reload());
  }

  @Override
  public List<String> getTabCompletions(
      MinecraftServer server, ICommandSender sender, String[] args, BlockPos position) {
    return LegacyCommandGrammar.suggest("/cbbg " + String.join(" ", args), true);
  }
}
