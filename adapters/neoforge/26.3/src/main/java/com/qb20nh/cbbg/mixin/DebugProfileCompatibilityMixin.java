package com.qb20nh.cbbg.mixin;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.client.gui.components.debug.DebugScreenProfile;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@NullMarked
@Mixin(DebugScreenEntries.class)
abstract class DebugProfileCompatibilityMixin {
  @Shadow @Final
  private static Map<DebugScreenProfile, Map<Identifier, DebugScreenEntryStatus>> PROFILES_MUTABLE;

  @Inject(method = "registerModdedDebugEntries", at = @At("RETURN"))
  private static void cbbg$syncDebugProfiles(CallbackInfo ci) {
    // ImmediatelyFast copies the visible profiles before NeoForge posts its registration event.
    for (var profile : PROFILES_MUTABLE.entrySet()) {
      var visible = DebugScreenEntries.PROFILES.get(profile.getKey());
      if (visible instanceof HashMap<?, ?>) {
        profile.getValue().forEach(visible::putIfAbsent);
      }
    }
  }
}
