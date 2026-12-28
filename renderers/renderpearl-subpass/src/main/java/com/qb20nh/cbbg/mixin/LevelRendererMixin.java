package com.qb20nh.cbbg.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.resource.ResourceDescriptor;
import com.mojang.blaze3d.resource.ResourceHandle;
import com.qb20nh.cbbg.render.FloatLevelPictures;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@NullMarked
@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
  @Shadow @Final private GameRenderer gameRenderer;

  @WrapOperation(
      method = "render",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;createInternal(Ljava/lang/String;Lcom/mojang/blaze3d/resource/ResourceDescriptor;)Lcom/mojang/blaze3d/resource/ResourceHandle;"))
  // skipcq: JAVA-W0324
  private ResourceHandle<?> cbbg$matchLevelColor(
      FrameGraphBuilder frame,
      String name,
      ResourceDescriptor<?> descriptor,
      Operation<ResourceHandle<?>> original) {
    var target = FloatLevelPictures.describe(name, descriptor, gameRenderer.mainRenderTarget());
    return original.call(frame, name, target);
  }
}
