package com.qb20nh.cbbg.parity.neoforge;

import net.minecraft.client.core.registries.ClientRegistries;
import net.minecraft.client.gui.components.debug.DebugEntryNoop;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.client.gui.components.debug.DebugScreenProfile;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.AppendDebugScreenProfilesEvent;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class DebugProfiles {
  private DebugProfiles() {}

  private static final ResourceKey<DebugScreenEntry> ID =
      ResourceKey.create(
          ClientRegistries.DEBUG_SCREEN_ENTRY, Identifier.fromNamespaceAndPath("cbbg", "cbbg"));
  private static final ResourceKey<DebugScreenEntry> PROBE =
      ResourceKey.create(
          ClientRegistries.DEBUG_SCREEN_ENTRY,
          Identifier.fromNamespaceAndPath("cbbg_neoforge_parity", "probe"));

  static void register(IEventBus bus) {
    var entries =
        DeferredRegister.create(ClientRegistries.DEBUG_SCREEN_ENTRY, "cbbg_neoforge_parity");
    entries.register("probe", () -> new DebugEntryNoop());
    entries.register(bus);
    bus.addListener(DebugProfiles::registerProbe);
  }

  static void registerProbe(AppendDebugScreenProfilesEvent event) {
    event.includeInProfile(PROBE, DebugScreenProfile.DEFAULT, DebugScreenEntryStatus.IN_OVERLAY);
    event.includeInProfile(
        PROBE, DebugScreenProfile.PERFORMANCE, DebugScreenEntryStatus.IN_OVERLAY);
  }

  static void checkProfiles() {
    if (DebugScreenEntries.PROFILES.isEmpty()
        || DebugScreenEntries.PROFILES.values().stream()
            .anyMatch(profile -> profile.get(ID) != DebugScreenEntryStatus.IN_OVERLAY)) {
      throw new AssertionError("CBBG is absent from a default debug profile");
    }
    if (DebugScreenEntries.PROFILES.values().stream()
        .anyMatch(profile -> profile.get(PROBE) != DebugScreenEntryStatus.IN_OVERLAY)) {
      throw new AssertionError("CBBG prevented another mod from updating the debug profiles");
    }
  }
}
