package com.qb20nh.cbbg.render;

import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.neoforged.neoforge.client.blaze3d.validation.ValidationGpuTexture;
import net.neoforged.neoforge.client.blaze3d.validation.ValidationGpuTextureView;
import org.jspecify.annotations.NullMarked;

/** Convert textures and views at calls into the native OpenGL backend. */
@NullMarked
final class TextureAccess {
  private TextureAccess() {}

  static GpuTexture nativeTexture(GpuTexture texture) {
    return texture instanceof ValidationGpuTexture wrapped ? wrapped.getRealTexture() : texture;
  }

  static GpuTextureView nativeView(GpuTextureView view) {
    return view instanceof ValidationGpuTextureView wrapped ? wrapped.getRealTextureView() : view;
  }
}
