package com.qb20nh.cbbg.mixin;

import com.qb20nh.cbbg.config.gui.CbbgConfigScreen;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.TranslatableText;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameMenuScreen.class)
public abstract class GameMenuScreenMixin extends Screen {
  @Unique private @Nullable ButtonWidget cbbg$settingsButton;

  @Inject(method = "init", at = @At("TAIL"))
  @SuppressWarnings("unchecked") // Minecraft 1.7.10 exposes Screen.buttons as a raw list.
  private void cbbg$addSettingsButton(CallbackInfo ci) {
    // Use the next row below the vanilla disconnect button.
    cbbg$settingsButton =
        new ButtonWidget(
            -1,
            width / 2 - 100,
            height / 4 + 128,
            200,
            20,
            new TranslatableText("cbbg.config.title").asFormattedString());
    buttons.add(cbbg$settingsButton);
  }

  @Inject(method = "buttonClicked", at = @At("HEAD"), cancellable = true)
  private void cbbg$openSettings(ButtonWidget button, CallbackInfo ci) {
    if (button == cbbg$settingsButton) {
      // Pass the active Screen so the release optimizer cannot specialize it to this Mixin.
      client.setScreen(new CbbgConfigScreen(client.currentScreen));
      ci.cancel();
    }
  }
}
