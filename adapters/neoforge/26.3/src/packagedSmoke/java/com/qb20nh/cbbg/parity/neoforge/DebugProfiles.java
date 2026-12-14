package com.qb20nh.cbbg.parity.neoforge;

import net.minecraft.client.gui.components.debug.DebugEntryNoop;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.client.gui.components.debug.DebugScreenProfile;
import net.minecraft.resources.Identifier;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.RegisterDebugEntriesEvent;
import org.jspecify.annotations.NullMarked;

@NullMarked
final class DebugProfiles {
  private DebugProfiles() {}

  private static final Identifier ID = Identifier.fromNamespaceAndPath("cbbg", "cbbg");
  private static final Identifier PROBE =
      Identifier.fromNamespaceAndPath("cbbg_neoforge_parity", "probe");

  static void register(IEventBus bus) {
    bus.addListener(DebugProfiles::registerProbe);
  }

  static void registerProbe(RegisterDebugEntriesEvent event) {
    event.register(PROBE, new DebugEntryNoop());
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
    checkModEntry("immediatelyfast", "immediatelyfast");
    checkModEntry("renderscale", "render_scale");
  }

  private static void checkModEntry(String mod, String path) {
    if (ModList.get().isLoaded(mod)) {
      var entry = Identifier.fromNamespaceAndPath(mod, path);
      if (DebugScreenEntries.PROFILES.values().stream()
          .anyMatch(profile -> profile.get(entry) != DebugScreenEntryStatus.IN_OVERLAY)) {
        throw new AssertionError(entry + " is absent from a default debug profile");
      }
    }
  }
}
