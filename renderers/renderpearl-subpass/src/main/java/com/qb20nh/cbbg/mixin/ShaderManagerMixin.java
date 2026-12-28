package com.qb20nh.cbbg.mixin;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.qb20nh.cbbg.render.FloatPipelineWarmUp;
import net.minecraft.client.renderer.ShaderManager;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@NullMarked
@Mixin(ShaderManager.class)
abstract class ShaderManagerMixin {
  @ModifyArg(
      method = "apply",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Lcom/mojang/blaze3d/systems/RenderSystem;setCurrentPipelineCache(Lcom/mojang/blaze3d/pipeline/PipelineCache;)Lcom/mojang/blaze3d/pipeline/PipelineCache;"))
  // skipcq: JAVA-W0324
  private PipelineCache cbbg$prepareFloatVariants(PipelineCache cache) {
    FloatPipelineWarmUp.prepare(cache);
    return cache;
  }
}
