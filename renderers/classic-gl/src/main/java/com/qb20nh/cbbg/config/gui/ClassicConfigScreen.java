package com.qb20nh.cbbg.config.gui;

import com.qb20nh.cbbg.compat.iris.IrisCompat;
import com.qb20nh.cbbg.config.CbbgConfig;
import com.qb20nh.cbbg.platform.Text;
import com.qb20nh.cbbg.render.ClassicDither;
import com.qb20nh.cbbg.render.ClassicFramebuffers;
import com.qb20nh.cbbg.render.ClassicNoise;
import java.util.Objects;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
abstract class ClassicConfigScreen extends Screen {
  private final @Nullable Screen parent;

  ClassicConfigScreen(@Nullable Screen parent) {
    super(Text.translatable("cbbg.config.title"));
    this.parent = parent;
  }

  @Override
  protected void init() {
    new CbbgConfigWidgets(
            this::addRenderableWidget,
            font,
            width,
            height,
            ClassicDither.hasFailed(),
            this::confirmGeneration,
            this::onClose)
        .init();
  }

  private void confirmGeneration() {
    CbbgConfig config = CbbgConfig.get();
    var client = Objects.requireNonNull(minecraft);
    client.setScreen(
        new ConfirmScreen(
            confirmed -> {
              if (confirmed) ClassicNoise.reload(true);
              client.setScreen(this);
            },
            Text.translatable("cbbg.config.confirm.regenerate_stbn.title"),
            Text.translatable(
                "cbbg.config.confirm.regenerate_stbn.message",
                config.stbnSize(),
                config.stbnDepth(),
                config.stbnSeed())));
  }

  @Override
  public void onClose() {
    Objects.requireNonNull(minecraft).setScreen(parent);
  }

  final @Nullable Status status() {
    if (IrisCompat.isShaderPackActive()) return Status.IRIS;
    if (ClassicDither.hasFailed()) return Status.ERROR;
    if (ClassicFramebuffers.hasDetectedNoFloatFormats()) return Status.NO_FLOAT;
    return CbbgConfig.get().mode() == CbbgConfig.Mode.DISABLED ? Status.DISABLED : null;
  }

  enum Status {
    IRIS("cbbg.config.status.iris_active", 0xFFFFAA00),
    ERROR("cbbg.config.status.disabled_render_error", 0xFFFF5555),
    NO_FLOAT("cbbg.config.status.no_float_formats", 0xFFFFAA00),
    DISABLED("cbbg.config.status.mode_disabled", 0xFFAAAAAA);

    final String key;
    final int color;

    Status(String key, int color) {
      this.key = key;
      this.color = color;
    }
  }
}
