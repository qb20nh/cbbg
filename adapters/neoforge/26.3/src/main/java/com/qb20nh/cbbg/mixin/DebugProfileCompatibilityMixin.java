package com.qb20nh.cbbg.mixin;

import java.util.Collections;
import java.util.Map;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.client.gui.components.debug.DebugScreenProfile;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@NullMarked
@Mixin(DebugScreenEntries.class)
abstract class DebugProfileCompatibilityMixin {
  @Shadow @Final
  private static Map<DebugScreenProfile, Map<Identifier, DebugScreenEntryStatus>> PROFILES_MUTABLE;

  @Shadow @Final @Mutable
  private static Map<DebugScreenProfile, Map<Identifier, DebugScreenEntryStatus>> PROFILES;

  @Inject(method = "registerModdedDebugEntries", at = @At("HEAD"))
  private static void cbbg$syncDebugProfiles(CallbackInfo ci) {
    // ImmediatelyFast and RenderScale add entries to detached copies during class initialization.
    // Seed NeoForge's event with those entries and restore its live, read-only view.
    // Both shadow fields are initialized by DebugScreenEntries before this registration hook.
    // skipcq: JAVA-W1060
    if (!PROFILES.equals(PROFILES_MUTABLE)) {
      // skipcq: JAVA-W1060
      PROFILES_MUTABLE.putAll(PROFILES);
      // skipcq: JAVA-W1060
      PROFILES = Collections.unmodifiableMap(PROFILES_MUTABLE);
    }
  }
}
