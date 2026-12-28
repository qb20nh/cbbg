package com.qb20nh.cbbg.gametest;

import com.google.gson.JsonObject;
import com.mojang.renderpearl.api.GpuFormat;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import org.jspecify.annotations.NullMarked;

/** Exercises allocation through Minecraft's targets with the optimized mod installed. */
@NullMarked
public final class ReleaseAllocationGameTest implements FabricClientGameTest {
  @Override
  public void runTest(ClientGameTestContext context) {
    JsonObject original = ReleaseClient.settings();
    try (var world = context.worldBuilder().create()) {
      world.getConnection().waitForChunksRender();
      try {
        ReleaseClient.command(context, "mode set enabled");
        for (String precision : new String[] {"rgba32f", "rgba16f"}) {
          ReleaseClient.command(context, "format set " + precision);
          context.waitTicks(3);
          List<GpuFormat> order =
              precision.equals("rgba32f")
                  ? List.of(GpuFormat.RGBA32_FLOAT, GpuFormat.RGBA16_FLOAT, GpuFormat.RGBA8_UNORM)
                  : List.of(GpuFormat.RGBA16_FLOAT, GpuFormat.RGBA8_UNORM);
          context.runOnClient(client -> PackagedTargetAllocation.verify(order));
        }
      } finally {
        ReleaseClient.command(
            context,
            "format set " + original.get("pixelFormat").getAsString().toLowerCase(Locale.ROOT));
        ReleaseClient.command(
            context, "mode set " + original.get("mode").getAsString().toLowerCase(Locale.ROOT));
        context.waitTicks(3);
      }
    }
  }
}
