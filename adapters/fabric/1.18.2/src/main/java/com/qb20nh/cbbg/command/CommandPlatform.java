package com.qb20nh.cbbg.command;

import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.command.v1.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v1.FabricClientCommandSource;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class CommandPlatform {
  private CommandPlatform() {}

  public static void register(Runnable resetAfterToggle, Consumer<Boolean> reloadStbn) {
    CbbgClientCommands.registerCommands(
        ClientCommandManager.DISPATCHER,
        resetAfterToggle,
        reloadStbn,
        FabricClientCommandSource::sendFeedback,
        FabricClientCommandSource::sendError);
  }
}
