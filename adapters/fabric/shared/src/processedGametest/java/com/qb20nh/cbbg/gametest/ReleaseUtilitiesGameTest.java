package com.qb20nh.cbbg.gametest;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import org.jspecify.annotations.NullMarked;

/** Uses only public API names from the optimized mod, with independently owned textures. */
@NullMarked
public final class ReleaseUtilitiesGameTest implements FabricClientGameTest {
  @Override
  public void runTest(ClientGameTestContext context) {
    ReleaseBackend.checkBackend(context);
    var probe = context.computeOnClient(client -> new ReleaseUtilityProbe());
    try {
      while (true) {
        var readback = context.computeOnClient(client -> probe.drawNext());
        if (readback == null) return;
        context.waitFor(client -> readback.isDone(), 200);
        readback.join();
      }
    } finally {
      context.runOnClient(client -> probe.close());
    }
  }
}
