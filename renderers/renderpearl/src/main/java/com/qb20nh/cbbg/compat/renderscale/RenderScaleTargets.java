package com.qb20nh.cbbg.compat.renderscale;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.qb20nh.cbbg.Cbbg;
import java.lang.reflect.Field;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** Closes RenderScale's owned targets before RenderPearl destroys the device. */
@NullMarked
public final class RenderScaleTargets {
  private RenderScaleTargets() {}

  public static void close() {
    if (!RenderScaleCompat.isLoaded()) {
      return;
    }
    RenderSystem.assertOnRenderThread();
    try {
      Class<?> type = Class.forName("dev.zelo.renderscale.RenderScale");
      Object renderer = type.getMethod("getInstance").invoke(null);
      if (renderer == null) {
        return;
      }
      closeTargets(type, renderer);
    } catch (ReflectiveOperationException failure) {
      Cbbg.LOGGER.warn("Could not release RenderScale targets at shutdown", failure);
    }
  }

  static void closeTargets(Class<?> type, Object renderer) throws ReflectiveOperationException {
    Object borrowed = type.getField("clientRenderTarget").get(renderer);
    destroyOwned(type.getDeclaredField("renderTarget"), renderer, borrowed);
    try {
      destroyOwned(type.getDeclaredField("fsrIntermediateTarget"), renderer, borrowed);
    } catch (NoSuchFieldException renamed) {
      // RenderScale 2.0 renamed the former FSR target.
      destroyOwned(type.getDeclaredField("intermediateTarget"), renderer, borrowed);
    }
  }

  // Only owned targets may be destroyed; the borrowed client target is identified by identity.
  @SuppressWarnings("ReferenceEquality")
  private static void destroyOwned(Field field, Object renderer, @Nullable Object borrowed)
      throws IllegalAccessException {
    field.setAccessible(true);
    Object value = field.get(renderer);
    if (value instanceof RenderTarget target && value != borrowed) {
      target.destroyBuffers();
      field.set(renderer, null);
    }
  }
}
