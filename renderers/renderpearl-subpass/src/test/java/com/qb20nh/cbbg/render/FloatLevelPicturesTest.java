package com.qb20nh.cbbg.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.resource.RenderTargetDescriptor;
import com.mojang.blaze3d.resource.RenderTargetDescriptor.TextureProperties;
import com.mojang.renderpearl.api.GpuFormat;
import java.util.Objects;
import org.joml.Vector4f;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

@NullMarked
class FloatLevelPicturesTest {
  @Test
  void selectsOnlySkyAndClouds() {
    assertTrue(FloatLevelPictures.isLevelColor("sky"));
    assertTrue(FloatLevelPictures.isLevelColor("clouds"));
    assertFalse(FloatLevelPictures.isLevelColor("main"));
    assertFalse(FloatLevelPictures.isLevelColor("clouds_depth"));
    assertFalse(FloatLevelPictures.isLevelColor("accumulate"));
  }

  @Test
  void preservesDimensionsDepthAndClearColor() {
    var clear = new Vector4f(0.25f, 0.5f, 0.75f, 1);
    var color = new TextureProperties(clear, GpuFormat.RGBA8_UNORM);
    var target = new RenderTargetDescriptor(71, 37, color, TextureProperties.DEFAULT_DEPTH);
    var upgraded =
        assertInstanceOf(
            RenderTargetDescriptor.class,
            FloatLevelPictures.matchFormat(target, GpuFormat.RGBA16_FLOAT));
    assertEquals(71, upgraded.width());
    assertEquals(37, upgraded.height());
    assertSame(target.depth(), upgraded.depth());
    var result = Objects.requireNonNull(upgraded.color());
    assertEquals(GpuFormat.RGBA16_FLOAT, result.format());
    assertEquals(clear, result.clearColor());
    assertEquals(GpuFormat.RGBA8_UNORM, color.format());
    assertSame(target, FloatLevelPictures.matchFormat(target, GpuFormat.RGBA8_UNORM));
    assertSame(upgraded, FloatLevelPictures.matchFormat(upgraded, GpuFormat.RGBA16_FLOAT));
  }

  @Test
  void leavesDepthOnlyAndHigherPrecisionTargetsAlone() {
    var depth = new RenderTargetDescriptor(16, 16, null, TextureProperties.DEFAULT_DEPTH);
    assertSame(depth, FloatLevelPictures.matchFormat(depth, GpuFormat.RGBA16_FLOAT));
    var color = new TextureProperties(null, GpuFormat.RGBA32_FLOAT);
    var target = new RenderTargetDescriptor(16, 16, color, null);
    assertSame(target, FloatLevelPictures.matchFormat(target, GpuFormat.RGBA16_FLOAT));
  }
}
