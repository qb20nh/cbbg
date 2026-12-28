package com.qb20nh.cbbg.mixin;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.textures.GpuTexture;
import com.qb20nh.cbbg.Cbbg;
import com.qb20nh.cbbg.CbbgClient;
import com.qb20nh.cbbg.compat.renderscale.RenderScaleCompat;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.debug.CbbgGlNames;
import com.qb20nh.cbbg.render.GlFormatOverride;
import com.qb20nh.cbbg.render.MainTargetFormatSupport;
import com.qb20nh.cbbg.render.MenuBlurGuard;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(RenderTarget.class)
@NullMarked
public abstract class RenderTargetCreateBuffersMixin {

  @Unique private static final AtomicBoolean loggedMenuBlurAllocInfo = new AtomicBoolean(false);

  @Redirect(
      method = "createBuffers",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Lcom/mojang/blaze3d/systems/GpuDevice;createTexture(Ljava/util/function/Supplier;ILcom/mojang/blaze3d/GpuFormat;IIII)Lcom/mojang/blaze3d/textures/GpuTexture;"))
  // Mixin merges this receiver into RenderTarget, whose runtime instance may be MainTarget.
  @SuppressWarnings("IsInstanceIncompatibleType")
  private GpuTexture cbbg$createBuffers$createTexture(
      GpuDevice device,
      @Nullable Supplier<String> label,
      @GpuTexture.Usage int usage,
      GpuFormat format,
      int width,
      int height,
      int depthOrLayers,
      int mipLevels) {
    // cbbg only upgrades RGBA8 color targets, and only while active.
    if (format != GpuFormat.RGBA8_UNORM || !CbbgClient.isEnabled()) {
      return device.createTexture(label, usage, format, width, height, depthOrLayers, mipLevels);
    }

    // MainTarget can be resized via the base RenderTarget.resize() path, which calls
    // createBuffers(). Ensure the main color attachment stays float even after resizes.
    // This method is merged into RenderTarget at runtime. An instanceof here is folded to
    // false by release optimization before Mixin merges the class.
    boolean isMainTarget = MainTarget.class.isInstance(this);

    String menuBlurLabel = cbbg$menuBlurLabel(isMainTarget, label);
    if (!cbbg$needsFloatColor(isMainTarget, menuBlurLabel, label)) {
      return device.createTexture(label, usage, format, width, height, depthOrLayers, mipLevels);
    }

    CbbgConfig.PixelFormat requested = CbbgConfig.get().pixelFormat();
    CbbgConfig.PixelFormat blur = menuBlurLabel == null ? null : MenuBlurGuard.getActiveFormat();
    CbbgConfig.PixelFormat effective =
        blur != null ? blur : MainTargetFormatSupport.getEffective(requested);
    if (effective == CbbgConfig.PixelFormat.RGBA8) {
      return device.createTexture(label, usage, format, width, height, depthOrLayers, mipLevels);
    }

    GpuTexture texture;
    boolean isOpenGl = MainTargetFormatSupport.isOpenGl();

    if (isOpenGl) {
      if (isMainTarget) {
        GlFormatOverride.pushMainTargetColor();
      } else {
        GlFormatOverride.pushFormat(toGlInternalFormat(effective));
      }
    }
    try {
      texture =
          device.createTexture(
              label,
              usage,
              isOpenGl ? format : MainTargetFormatSupport.toGpuFormat(effective),
              width,
              height,
              depthOrLayers,
              mipLevels);
    } finally {
      if (isOpenGl) {
        if (isMainTarget) {
          GlFormatOverride.popMainTargetColor();
        } else {
          GlFormatOverride.popFormat();
        }
      }
    }

    if (menuBlurLabel != null) cbbg$logMenuBlur(menuBlurLabel, requested, effective, texture);
    return texture;
  }

  @Unique
  private static boolean cbbg$needsFloatColor(
      boolean isMainTarget, @Nullable String menuBlurLabel, @Nullable Supplier<String> label) {
    // RenderScale renders the world into its own intermediate TextureTarget labelled
    // "RenderScale", then blits into the true main target. If that intermediate target stays
    // RGBA8, skybox/lighting precision is lost before cbbg's final dither.
    return isMainTarget
        || RenderScaleCompat.isRenderScaleColorTextureLabel(label)
        || menuBlurLabel != null;
  }

  @Unique
  private static @Nullable String cbbg$menuBlurLabel(
      boolean isMainTarget, @Nullable Supplier<String> label) {
    // --- ImmediatelyFast compat: do not remove ---
    // Rationale: ImmediatelyFast (and many other mods) define their own custom RenderTargets
    // with explicit labels (e.g. "ImmediatelyFast Sign Atlas FBO"). Vanilla post-processing
    // chains allocate internal targets as TextureTarget(null, ...), which get labels like
    // "FBO N". We only upgrade those vanilla internal targets while the menu blur chain is
    // executing, to avoid accidentally changing mod-owned RenderTargets.
    if (isMainTarget || !MenuBlurGuard.isActive() || label == null) return null;
    String name = label.get();
    return name != null && name.startsWith("FBO ") ? name : null;
  }

  @Unique
  private static void cbbg$logMenuBlur(
      String menuBlurLabel,
      CbbgConfig.PixelFormat requested,
      CbbgConfig.PixelFormat effective,
      GpuTexture texture) {
    if (loggedMenuBlurAllocInfo.compareAndSet(false, true)) {
      // Diagnostic only: confirm the blur post-chain internal target is actually float.
      // This helps distinguish "blur re-quantizes to RGBA8" from "dither strength needs
      // adjustment for blurred gradients".
      Cbbg.LOGGER.info(
          "cbbg menu blur alloc: label=\"{}\" requested={} effective={} internal={}",
          menuBlurLabel,
          requested.getSerializedName(),
          effective.getSerializedName(),
          texture instanceof GlTexture
              ? CbbgGlNames.glInternalName(getTextureInternalFormat(texture))
              : texture.getFormat());
    }
  }

  private static int toGlInternalFormat(CbbgConfig.PixelFormat format) {
    return switch (format) {
      case RGBA16F -> GL30.GL_RGBA16F;
      case RGBA32F -> GL30.GL_RGBA32F;
      case RGBA8 -> throw new IllegalArgumentException("RGBA8 does not require override");
    };
  }

  private static int getTextureInternalFormat(GpuTexture texture) {
    int prev = GlStateManager._getInteger(GL11.GL_TEXTURE_BINDING_2D);
    try {
      int id = ((GlTexture) texture).glId();
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
      return GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
    } finally {
      GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
    }
  }
}
