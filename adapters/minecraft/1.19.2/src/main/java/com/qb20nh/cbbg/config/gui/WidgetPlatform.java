package com.qb20nh.cbbg.config.gui;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Function;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
final class WidgetPlatform {
  private static final Map<AbstractWidget, Component> TOOLTIPS = new WeakHashMap<>();

  private WidgetPlatform() {}

  static @Nullable Component tooltipFor(AbstractWidget widget) {
    return TOOLTIPS.get(widget);
  }

  static void tooltip(AbstractWidget widget, Component text) {
    TOOLTIPS.put(widget, text);
  }

  static <T> CycleButton.Builder<T> cycleTooltip(
      CycleButton.Builder<T> builder, Function<T, Component> text) {
    return builder.withTooltip(value -> Minecraft.getInstance().font.split(text.apply(value), 200));
  }

  static Button button(
      Component label,
      Button.OnPress action,
      int x,
      int y,
      int width,
      int height,
      @Nullable Component tooltip) {
    Button button = new Button(x, y, width, height, label, action);
    if (tooltip != null) tooltip(button, tooltip);
    return button;
  }

  @SafeVarargs
  static <T> CycleButton.Builder<T> cycle(Function<T, Component> label, T initial, T... values) {
    return CycleButton.builder(label).withValues(values).withInitialValue(initial);
  }

  static String filterText(String text) {
    return SharedConstants.filterText(text);
  }
}
