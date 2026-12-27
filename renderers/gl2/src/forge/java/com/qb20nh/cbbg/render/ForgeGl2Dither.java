package com.qb20nh.cbbg.render;

import com.qb20nh.cbbg.config.CbbgConfig;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.jspecify.annotations.Nullable;

/** Use screen-space noise when the main target is fixed-point or only GLSL 1.10 is available. */
final class ForgeGl2Dither extends Gl2Dither {
  private @Nullable ForgeGl2Color fallback;

  ForgeGl2Dither(
      Path cache,
      IntConsumer activeTexture,
      IntConsumer bindTexture,
      Consumer<Boolean> generation) {
    super(cache, activeTexture, bindTexture, generation);
  }

  void mainFormat(ForgeGl2Color format, boolean enabled) {
    // Disabled mode still supports explicit STBN generation. Both fixed formats share one shader.
    boolean normal =
        !enabled || (format == ForgeGl2Color.RGBA16F && Gl2Platform.capabilities().OpenGL21);
    if (normal != (fallback == null)) close();
    fallback = normal ? null : format;
  }

  @Override
  public void tick() {
    if (fallback == null) super.tick();
  }

  @Override
  public void reload() {
    if (fallback == null) super.reload();
    else resourcesReloaded();
  }

  @Override
  public void regenerate() {
    if (fallback == null) super.regenerate();
  }

  @Override
  public boolean isReady() {
    return fallback == null ? super.isReady() : fallback != ForgeGl2Color.UNAVAILABLE;
  }

  @Override
  public boolean hasFailed() {
    return fallback == ForgeGl2Color.UNAVAILABLE || super.hasFailed();
  }

  @Override
  Gl2DitherProgram createProgram() {
    if (fallback == null) return super.createProgram();
    return new Gl2DitherProgram(
        Gl2DitherProgram.resource("core/gl2_ign.vsh"),
        Gl2DitherProgram.resource("core/gl2_ign.fsh"));
  }

  @Override
  void drawDithered(Gl2DitherProgram shader, int width, Runnable draw) {
    if (fallback == null) {
      super.drawDithered(shader, width, draw);
      return;
    }
    CbbgConfig config = CbbgConfig.get();
    float levels = fallback == ForgeGl2Color.RGB10_A2 ? 1023f : 255f;
    float step = Math.min(config.strength(), 1.0f) / levels;
    shader.bind(step, 0, 0, 1f, width, config.mode() == CbbgConfig.Mode.DEMO);
    draw.run();
  }
}
