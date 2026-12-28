package com.qb20nh.cbbg.command;

import java.util.function.Consumer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.common.MinecraftForge;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class CommandPlatform {
  private CommandPlatform() {}

  public static void register(Runnable resetAfterToggle, Consumer<Boolean> reloadStbn) {
    MinecraftForge.EVENT_BUS.addListener(
        (RegisterClientCommandsEvent event) ->
            CbbgClientCommands.registerCommands(
                event.getDispatcher(),
                resetAfterToggle,
                reloadStbn,
                (source, message) -> source.sendSuccess(() -> message, false),
                CommandSourceStack::sendFailure));
  }
}
