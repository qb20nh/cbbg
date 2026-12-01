package com.qb20nh.cbbg.parity.neoforge;

import com.qb20nh.cbbg.parity.NativeWindowSmoke;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import org.jspecify.annotations.NullMarked;

@NullMarked
@Mod(value = "cbbg_neoforge_parity", dist = Dist.CLIENT)
public final class PackagedSmoke {
  public PackagedSmoke() {
    var smoke = new NativeWindowSmoke(PackagedSmoke::settings);
    NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> smoke.tick());
    NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Post event) -> smoke.rendered());
  }

  private static Screen settings(Screen parent) {
    var mods = ModList.get();
    var mod = mods.getModContainerById("cbbg").orElseThrow();
    if (mods.getModContainerById("cbbg_lib").isEmpty()) {
      throw new IllegalStateException("CBBG library is missing from the NeoForge mod list");
    }
    var factory = IConfigScreenFactory.getForMod(mod.getModInfo()).orElseThrow();
    return factory.createScreen(mod, parent);
  }
}
