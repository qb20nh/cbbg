package com.qb20nh.cbbg.command;

import java.util.function.Consumer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.suggestions.SuggestLiteralString;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class CommandPlatform {
  private CommandPlatform() {}

  public static void register(Runnable resetAfterToggle, Consumer<Boolean> reloadStbn) {
    NeoForge.EVENT_BUS.addListener(
        (RegisterClientCommandsEvent event) ->
            CbbgClientCommands.registerCommands(
                event.getDispatcher(),
                resetAfterToggle,
                reloadStbn,
                (source, message) -> source.sendSuccess(() -> message, false),
                CommandSourceStack::sendFailure,
                SuggestLiteralString::suggestLiteral));
  }
}
