package com.qb20nh.cbbg.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Matrix4f;

final class ProjectionState {
  private ProjectionState() {}

  static Runnable capture() {
    Matrix4f projection = RenderSystem.getProjectionMatrix().copy();
    return () -> RenderSystem.setProjectionMatrix(projection);
  }
}
