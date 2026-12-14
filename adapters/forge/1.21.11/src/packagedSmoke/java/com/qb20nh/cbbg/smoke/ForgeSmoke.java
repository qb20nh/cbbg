package com.qb20nh.cbbg.smoke;

import com.qb20nh.cbbg.parity.NativeWindowSmoke;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import org.jspecify.annotations.NullMarked;

@Mod("cbbg_smoke")
@NullMarked
public final class ForgeSmoke {
  public ForgeSmoke() {
    var smoke = new NativeWindowSmoke(ForgeSmoke::settings);
    TickEvent.ClientTickEvent.Post.BUS.addListener(event -> smoke.tick());
    TickEvent.RenderTickEvent.Post.BUS.addListener(event -> smoke.rendered());
  }

  private static Screen settings(Screen parent) {
    var mod = ModList.get().getModContainerById("cbbg").orElseThrow();
    var factory = ConfigScreenHandler.getScreenFactoryFor(mod.getModInfo()).orElseThrow();
    return factory.apply(Minecraft.getInstance(), parent);
  }
}
