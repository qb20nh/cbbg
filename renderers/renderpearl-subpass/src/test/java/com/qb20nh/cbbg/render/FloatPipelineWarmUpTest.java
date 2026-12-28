package com.qb20nh.cbbg.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.renderer.RenderPassLayouts;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

@NullMarked
class FloatPipelineWarmUpTest {
  @Test
  void reusesTheDrawLayoutAndKeepsDepth() {
    for (var layout : List.of(RenderPassLayouts.COLOR_ONLY, RenderPassLayouts.COLOR_DEPTH)) {
      var pass = layout.subpass(0);
      var prepared = Objects.requireNonNull(FloatPipelineWarmUp.variant(pass));
      var expected = new ArrayList<>(layout.attachmentFormats());
      int color = pass.colorAttachments().getByte(0);
      expected.set(color, GpuFormat.RGBA16_FLOAT);
      assertEquals(GpuFormat.RGBA8_UNORM, layout.attachmentFormats().get(color));
      assertEquals(expected, prepared.renderPassLayout().attachmentFormats());
      assertEquals(pass.depthStencilAttachment(), prepared.depthStencilAttachment());
      assertSame(FloatRenderPasses.variant(layout, expected), prepared.renderPassLayout());
      assertSame(prepared, FloatPipelineWarmUp.variant(pass));
    }
  }

  @Test
  void skipsOtherLayoutsEvenWhenTheyHaveAnEightBitColor() {
    var external = RenderPassLayout.simple("External", GpuFormat.RGBA8_UNORM);
    assertNull(FloatPipelineWarmUp.variant(external.subpass(0)));
    assertNull(FloatPipelineWarmUp.variant(RenderPassLayouts.DEPTH_ONLY.subpass(0)));
    assertNull(FloatPipelineWarmUp.variant(RenderPassLayouts.WATER_MASK.subpass(0)));
    for (var pass : RenderPassLayouts.OIT.subpasses()) {
      assertNull(FloatPipelineWarmUp.variant(pass));
    }
  }
}
