package com.qb20nh.cbbg.parity;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class ClassicSmokeApi {
  private ClassicSmokeApi() {}

  static Component message(GuiMessage message) {
    return (Component) message.getMessage();
  }

  static void load(Minecraft client, TitleScreen title, String world) {
    client.loadLevel(world);
  }

  static Collection<ResourceLocation> locales(Minecraft client) {
    return client
        .getResourceManager()
        .listResources("lang", path -> path.endsWith(".json"))
        .stream()
        .filter(id -> id.getNamespace().equals("cbbg"))
        .toList();
  }

  static InputStream open(Minecraft client, ResourceLocation id) throws IOException {
    return client.getResourceManager().getResource(id).getInputStream();
  }
}
