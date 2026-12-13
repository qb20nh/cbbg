package com.qb20nh.cbbg.platform;

import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import org.jspecify.annotations.NullMarked;

/** Native text construction shared by commands, settings and notifications. */
@NullMarked
public final class Text {
  private Text() {}

  public static MutableComponent translatable(String key, Object... args) {
    return new TranslatableComponent(key, args);
  }

  public static MutableComponent empty() {
    return new TextComponent("");
  }

  public static MutableComponent literal(String text) {
    return new TextComponent(text);
  }
}
