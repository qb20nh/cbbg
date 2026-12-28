package com.qb20nh.cbbg.mixin;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import java.util.Map;
import org.jspecify.annotations.NullMarked;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@NullMarked
@Mixin(PipelineCache.class)
public interface PipelineCacheAccessor {
  @Accessor("cache")
  Map<PipelineCache.Key, CompiledRenderPipeline> cbbg$entries();
}
