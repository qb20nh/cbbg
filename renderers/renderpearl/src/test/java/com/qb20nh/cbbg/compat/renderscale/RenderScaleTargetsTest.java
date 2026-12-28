package com.qb20nh.cbbg.compat.renderscale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.GpuFormat;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

@NullMarked
final class RenderScaleTargetsTest {
  @Test
  void releasesRenderScale2TargetsOnce() throws ReflectiveOperationException {
    var renderer = new RenderScale2();
    var scaled = new Target();
    var intermediate = new Target();
    renderer.renderTarget = scaled;
    renderer.intermediateTarget = intermediate;

    RenderScaleTargets.closeTargets(RenderScale2.class, renderer);
    RenderScaleTargets.closeTargets(RenderScale2.class, renderer);

    assertEquals(1, scaled.destroys);
    assertEquals(1, intermediate.destroys);
    assertNull(renderer.renderTarget);
    assertNull(renderer.intermediateTarget);
    assertEquals(0, renderer.clientRenderTarget.destroys);
  }

  @Test
  void releasesRenderScale1FsrTargetButKeepsBorrowedClientTarget()
      throws ReflectiveOperationException {
    var renderer = new RenderScale1();
    var fsr = new Target();
    renderer.renderTarget = renderer.clientRenderTarget;
    renderer.fsrIntermediateTarget = fsr;

    RenderScaleTargets.closeTargets(RenderScale1.class, renderer);

    assertSame(renderer.clientRenderTarget, renderer.renderTarget);
    assertEquals(0, renderer.clientRenderTarget.destroys);
    assertEquals(1, fsr.destroys);
    assertNull(renderer.fsrIntermediateTarget);
  }

  static final class RenderScale1 {
    public final Target clientRenderTarget = new Target();
    private @Nullable Target renderTarget;
    private @Nullable Target fsrIntermediateTarget;
  }

  static final class RenderScale2 {
    public final Target clientRenderTarget = new Target();
    private @Nullable Target renderTarget;
    private @Nullable Target intermediateTarget;
  }

  private static final class Target extends RenderTarget {
    private int destroys;

    Target() {
      super("RenderScale test", GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
    }

    @Override
    public void destroyBuffers() {
      destroys++;
    }
  }
}
