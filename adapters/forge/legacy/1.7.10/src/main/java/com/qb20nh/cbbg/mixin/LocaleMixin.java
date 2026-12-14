package com.qb20nh.cbbg.mixin;

import com.qb20nh.cbbg.LegacyLanguage;
import java.util.List;
import java.util.Map;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.Locale;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Locale.class)
public abstract class LocaleMixin {
  @Shadow private Map<String, String> field_135032_a;

  @Inject(method = "loadLocaleDataFiles", at = @At("RETURN"))
  private void cbbg$decode(IResourceManager resources, List<String> languages, CallbackInfo ci) {
    field_135032_a.replaceAll(
        (key, value) -> key.startsWith("cbbg.") ? LegacyLanguage.decode(value) : value);
  }
}
