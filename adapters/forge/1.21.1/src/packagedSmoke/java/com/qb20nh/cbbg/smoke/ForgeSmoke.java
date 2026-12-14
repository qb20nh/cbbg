package com.qb20nh.cbbg.smoke;

import com.qb20nh.cbbg.parity.NativeWindowSmoke;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import org.jspecify.annotations.NullMarked;

@Mod("cbbg_smoke")
@NullMarked
public final class ForgeSmoke {
  public ForgeSmoke() {
    var smoke = new NativeWindowSmoke(ForgeSmoke::settings);
    MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent.Post event) -> smoke.tick());
    MinecraftForge.EVENT_BUS.addListener(
        (TickEvent.RenderTickEvent.Post event) -> smoke.rendered());
  }

  private static Screen settings(Screen parent) {
    var mod = ModList.get().getModContainerById("cbbg").orElseThrow();
    var factory = ConfigScreenHandler.getScreenFactoryFor(mod.getModInfo()).orElseThrow();
    return factory.apply(Minecraft.getInstance(), parent);
  }
}
