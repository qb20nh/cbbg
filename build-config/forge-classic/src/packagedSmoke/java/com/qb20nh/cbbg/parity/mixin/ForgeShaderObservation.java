package com.qb20nh.cbbg.parity.mixin;

import com.qb20nh.cbbg.parity.ForgeNoiseLifetime;
import com.qb20nh.cbbg.parity.ForgePackagedSmoke;
import net.minecraft.client.renderer.ShaderInstance;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL20;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@NullMarked
@Mixin(ShaderInstance.class)
abstract class ForgeShaderObservation {
  @Unique
  private static final boolean cbbg$observeRelease =
      Boolean.getBoolean("cbbg.test.forge.resourceLifetime");

  @Unique private static int cbbg$previousProgram = 0;

  @Inject(method = "setSampler", at = @At("HEAD"))
  private void cbbg$observeNoise(String name, @Nullable Object value, CallbackInfo ci) {
    if (ForgeNoiseLifetime.ACTIVE
        && name.equals("NoiseSampler")
        && ((ShaderInstance) (Object) this).getName().equals("cbbg:classic_dither")
        && value instanceof Integer texture) {
      ForgeNoiseLifetime.observe(texture);
    }
  }

  @Inject(method = "apply", at = @At("RETURN"))
  private void cbbg$observeAppliedShader(CallbackInfo ci) {
    var shader = (ShaderInstance) (Object) this;
    if (shader.getName().equals("cbbg:classic_dither")) {
      ForgePackagedSmoke.observeDither();
      if (cbbg$observeRelease) cbbg$observeProgram(shader.getId());
    }
  }

  @Unique
  private static void cbbg$observeProgram(int program) {
    int previous = cbbg$previousProgram;
    if (program == previous) return;
    if (!GL20.glIsProgram(program)) throw new AssertionError("Dither shader program is not live");
    if (previous != 0) {
      if (GL20.glIsProgram(previous)) {
        throw new AssertionError("Previous dither shader program survived reload");
      }
      System.out.println("CBBG_FORGE_PROGRAM_RELEASE old=" + previous + " next=" + program);
    }
    cbbg$previousProgram = program;
  }
}
