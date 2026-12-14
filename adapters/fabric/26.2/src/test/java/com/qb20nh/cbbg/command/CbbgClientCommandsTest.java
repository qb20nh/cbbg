package com.qb20nh.cbbg.command;

import com.mojang.brigadier.CommandDispatcher;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@NullMarked
class CbbgClientCommandsTest {

  @Test
  void commandTree_canBeRegisteredWithoutExecutingHandlers() {
    CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();
    CbbgClientCommands.registerCommands(dispatcher, () -> {}, _ -> {}, (_, _) -> {}, (_, _) -> {});

    Assertions.assertNotNull(
        dispatcher.getRoot().getChild("cbbg"), "Expected /cbbg root command to be registered");
  }
}
