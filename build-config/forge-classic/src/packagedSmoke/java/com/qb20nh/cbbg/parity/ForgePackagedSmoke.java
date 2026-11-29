package com.qb20nh.cbbg.parity;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.qb20nh.cbbg.gametest.IrisFixture;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

@NullMarked
@Mod("cbbg_installed_smoke")
public final class ForgePackagedSmoke {
  private enum Phase {
    TITLE,
    ENABLED,
    DEMO,
    DISABLED,
    RESTORED,
    SHADER_ACTIVE,
    SHADER_RELOADED,
    SHADER_RESTORED,
    SCALE_HALF,
    SCALE_ONE,
    SCALE_DOUBLE,
    RESTART_ACTIVE,
    RESTART_RESTORED,
    LIFECYCLE,
    SHADER_RECOVERY,
    NOTIFICATIONS,
    LOCALES,
    COMMANDS,
    PIXELS,
    GAMEPLAY,
    DONE
  }

  private enum Restart {
    NONE,
    WRITE,
    READ
  }

  private static final String WORLD = "cbbg-forge-smoke";
  private static final String PROFILE =
      Objects.requireNonNullElse(System.getProperty("cbbg.test.forge.profile"), "none");
  private static final Set<String> COMPATIBILITY = Set.of(PROFILE.split("\\+"));
  private static final boolean SIGN_ATLAS = COMPATIBILITY.contains("immediatelyfast");
  private static final boolean SHADERS = COMPATIBILITY.contains("oculus");
  private static final boolean RENDER_SCALE = COMPATIBILITY.contains("renderscale");
  private static final boolean CONTEXT_CHANGER =
      COMPATIBILITY.contains("forcegl2") || COMPATIBILITY.contains("threatengl");
  private static final boolean LIFECYCLE_CHECK = Boolean.getBoolean("cbbg.test.forge.lifecycle");
  private static final boolean PIXEL_CHECK = Boolean.getBoolean("cbbg.test.forge.pixels");
  private static final boolean ALLOCATION_CHECK =
      "half".equals(System.getProperty("cbbg.test.openGlAllocation"));
  private static final boolean SHADER_CHECK = Boolean.getBoolean("cbbg.test.forge.shaderRecovery");
  private static final boolean NOTIFICATION_CHECK =
      Boolean.getBoolean("cbbg.test.forge.notifications");
  private static final boolean LOCALE_CHECK = Boolean.getBoolean("cbbg.test.forge.locales");
  private static final boolean COMMAND_CHECK = Boolean.getBoolean("cbbg.test.forge.commands");
  private static final Restart RESTART =
      Restart.valueOf(
          Objects.requireNonNullElse(System.getProperty("cbbg.test.forge.restart"), "none")
              .toUpperCase(Locale.ROOT));
  private Phase phase = Phase.TITLE;
  private int totalTicks;
  private int phaseTicks;
  private @Nullable ClassicOpenGlLifecycle lifecycle;
  private @Nullable ClassicOpenGlShaderSmoke shaderSmoke;
  private @Nullable ForgeNotificationSmoke notificationSmoke;
  private @Nullable ClassicLocalesSmoke localesSmoke;
  private @Nullable ForgeCommandSmoke commandSmoke;
  private static long ditherDraws;
  private static int hudFrames;

  public ForgePackagedSmoke() {
    MinecraftForge.EVENT_BUS.addListener(this::tick);
    if (ForgeNoiseLifetime.ACTIVE) {
      MinecraftForge.EVENT_BUS.addListener(
          EventPriority.LOWEST,
          (GameShuttingDownEvent event) -> ForgeNoiseLifetime.afterShutdown());
    }
  }

  public static void observeDither() {
    ditherDraws++;
  }

  public static long ditherDraws() {
    return ditherDraws;
  }

  public static void observeHudBatching() {
    if (!SIGN_ATLAS) return;
    try {
      if (Boolean.TRUE.equals(HudBatching.IS_BATCHING.invoke(null))) hudFrames++;
    } catch (ReflectiveOperationException failure) {
      throw new LinkageError("Could not observe ImmediatelyFast HUD batching", failure);
    }
  }

  private static final class HudBatching {
    private static final Method IS_BATCHING = findMethod();

    private static Method findMethod() {
      try {
        return Class.forName("net.raphimc.immediatelyfast.feature.batching.BatchingBuffers")
            .getMethod("isHudBatching");
      } catch (ReflectiveOperationException failure) {
        throw new LinkageError("Could not find ImmediatelyFast HUD batching", failure);
      }
    }
  }

  private void tick(TickEvent.ClientTickEvent event) {
    if (event.phase != TickEvent.Phase.END || phase == Phase.DONE) return;
    var client = Minecraft.getInstance();
    try {
      if (++totalTicks > (ForgeGameplayCapture.requested() ? 2400 : 1200)) {
        throw new AssertionError("Timed out in phase " + phase);
      }
      tickPhase(client);
    } catch (Exception | AssertionError failure) {
      System.err.println("CBBG_FORGE_SMOKE_FAIL phase=" + phase);
      failure.printStackTrace();
      phase = Phase.DONE;
      client.stop();
    }
  }

  private void tickPhase(Minecraft client) throws Exception {
    switch (phase) {
      case TITLE -> tickTitle(client);
      case GAMEPLAY -> tickGameplay(client);
      case LIFECYCLE -> tickLifecycle(client);
      case SHADER_RECOVERY -> tickShaderRecovery(client);
      case NOTIFICATIONS -> tickNotifications(client);
      case LOCALES -> tickLocales(client);
      case COMMANDS -> tickCommands(client);
      case PIXELS -> tickPixels(client);
      default -> tickWorldTransition(client);
    }
  }

  private void tickGameplay(Minecraft client) throws IOException {
    if (ForgeGameplayCapture.tick(client)) phase = finish(client, "gameplay");
  }

  private void tickTitle(Minecraft client) {
    if (totalTicks % 120 == 0) {
      System.out.println(
          "CBBG_FORGE_WAIT screen="
              + (client.screen == null ? "none" : client.screen.getClass().getName())
              + " overlay="
              + (client.getOverlay() == null ? "none" : client.getOverlay().getClass().getName()));
    }
    if (client.getOverlay() == null && client.screen instanceof TitleScreen title) {
      phase = openWorld(client, title);
    }
  }

  private void tickLifecycle(Minecraft client) throws Exception {
    if (Objects.requireNonNull(lifecycle).tick(client)) {
      Files.copy(Path.of("config/cbbg.json"), Path.of("lifecycle-finish-cbbg.json"));
      phase = finish(client, "lifecycle");
    }
  }

  private void tickShaderRecovery(Minecraft client) throws Exception {
    if (shaderSmoke == null) {
      shaderSmoke = new ClassicOpenGlShaderSmoke(client, ForgePackagedSmoke::ditherDraws);
      logContext(client);
      System.out.println("CBBG_FORGE_SHADER_RENDERER " + GL11.glGetString(GL11.GL_RENDERER));
    }
    if (Objects.requireNonNull(shaderSmoke).tick(client)) {
      Files.copy(Path.of("config/cbbg.json"), Path.of("final-cbbg.json"));
      phase = finish(client, "opengl-shader-recovery");
    }
  }

  private void tickNotifications(Minecraft client) throws Exception {
    if (notificationSmoke == null) {
      if (!worldReady(client)
          || ditherDraws == 0
          || !Files.isRegularFile(ForgeNotificationSmoke.MANIFEST)) return;
      logContext(client);
      System.out.println("CBBG_FORGE_NOTIFICATIONS_RENDERER " + GL11.glGetString(GL11.GL_RENDERER));
      var parent = new Screen(Component.empty()) {};
      notificationSmoke = new ForgeNotificationSmoke(client, configScreen(client, parent), parent);
    }
    if (Objects.requireNonNull(notificationSmoke).tick(client)) {
      Files.copy(Path.of("config/cbbg.json"), Path.of("final-cbbg.json"));
      phase = finish(client, "notifications");
    }
  }

  private void tickLocales(Minecraft client) throws Exception {
    if (localesSmoke == null) {
      if (!worldReady(client) || ditherDraws == 0) return;
      logContext(client);
      System.out.println("CBBG_FORGE_LOCALES_RENDERER " + GL11.glGetString(GL11.GL_RENDERER));
      var parent = new Screen(Component.empty()) {};
      localesSmoke =
          new ClassicLocalesSmoke(
              client,
              minecraft -> openLocaleSettings(minecraft, parent),
              ForgePackagedSmoke::ditherDraws,
              parent);
    }
    if (Objects.requireNonNull(localesSmoke).tick(client)) {
      ClassicOpenGlLifecycle.checkTarget(client);
      Files.copy(Path.of("config/cbbg.json"), Path.of("final-cbbg.json"));
      phase = finish(client, "locales");
    }
  }

  private void tickCommands(Minecraft client) throws Exception {
    if (commandSmoke == null) {
      if (!worldReady(client)
          || ditherDraws == 0
          || !ForgeNoiseLifetime.canStart()
          || ClientCommandHandler.getDispatcher() == null) return;
      commandSmoke = new ForgeCommandSmoke(client);
    }
    if (Objects.requireNonNull(commandSmoke).tick(client)) {
      logContext(client);
      verifyFormatAndCapture(client, GL30.GL_RGBA16F, "commands-world.png");
      phase = finish(client, "commands");
    }
  }

  private void tickPixels(Minecraft client) throws Exception {
    if (!worldReady(client)) return;
    if (ClassicOpenGlPixels.tick(client, totalTicks, ForgePackagedSmoke::setMode)) {
      if (ALLOCATION_CHECK) {
        Files.copy(Path.of("config/cbbg.json"), Path.of("final-cbbg.json"));
      }
      phase = finish(client, ALLOCATION_CHECK ? "opengl-allocation-fallback" : "pixels");
    }
  }

  private static boolean worldReady(Minecraft client) {
    return client.player != null && client.level != null && client.screen == null;
  }

  private void tickWorldTransition(Minecraft client) throws Exception {
    if (client.player != null && client.screen == null && ++phaseTicks >= 30) {
      phase = advance(client);
      phaseTicks = 0;
    }
  }

  private static Phase openWorld(Minecraft client, TitleScreen title) {
    verifyLoadedMods();
    if (CONTEXT_CHANGER) logContext(client);
    if (ForgeGameplayCapture.requested()) {
      ForgeGameplayCapture.verifyMods();
      createWorld(client, WorldPresets.NORMAL);
      return Phase.GAMEPLAY;
    }
    var mod = ModList.get().getModContainerById("cbbg").orElseThrow().getModInfo();
    var config = configScreen(client, title);
    client.setScreen(config);
    if (config.children().isEmpty()) throw new AssertionError("Config screen has no controls");
    config.onClose();
    if (!(client.screen instanceof TitleScreen))
      throw new AssertionError("Config screen did not close");
    System.out.println("CBBG_FORGE_CONFIG_PASS version=" + mod.getVersion());
    if (RESTART == Restart.READ) {
      client.createWorldOpenFlows().loadLevel(title, WORLD);
      return Phase.RESTART_ACTIVE;
    }
    createWorld(client, WorldPresets.FLAT);
    if (ALLOCATION_CHECK) {
      logContext(client);
      System.out.println("CBBG_FORGE_ALLOCATION_RENDERER " + GL11.glGetString(GL11.GL_RENDERER));
      return Phase.PIXELS;
    }
    if (NOTIFICATION_CHECK) return Phase.NOTIFICATIONS;
    if (LOCALE_CHECK) return Phase.LOCALES;
    if (COMMAND_CHECK) return Phase.COMMANDS;
    return SHADER_CHECK ? Phase.SHADER_RECOVERY : Phase.ENABLED;
  }

  private static Screen openLocaleSettings(Minecraft client, Screen parent) {
    Screen settings = configScreen(client, parent);
    client.setScreen(settings);
    return settings;
  }

  private static Screen configScreen(Minecraft client, Screen parent) {
    var mod = ModList.get().getModContainerById("cbbg").orElseThrow().getModInfo();
    return ConfigScreenHandler.getScreenFactoryFor(mod).orElseThrow().apply(client, parent);
  }

  private static void createWorld(Minecraft client, ResourceKey<WorldPreset> preset) {
    var rules = new GameRules();
    if (ForgeGameplayCapture.requested()) rules.getRule(GameRules.RULE_SPAWN_RADIUS).set(0, null);
    client
        .createWorldOpenFlows()
        .createFreshLevel(
            WORLD,
            new LevelSettings(
                "CBBG Forge smoke",
                GameType.CREATIVE,
                false,
                Difficulty.PEACEFUL,
                true,
                rules,
                WorldDataConfiguration.DEFAULT),
            new WorldOptions(1234L, false, false),
            access ->
                access
                    .registryOrThrow(Registries.WORLD_PRESET)
                    .getHolderOrThrow(preset)
                    .value()
                    .createWorldDimensions());
  }

  private static void verifyLoadedMods() {
    ModList mods = ModList.get();
    for (String name : COMPATIBILITY) {
      String modId = name.equals("forcegl2") ? "forcegl20" : name;
      if (!name.equals("none") && !mods.isLoaded(modId)) {
        throw new AssertionError("Compatibility mod did not load: " + name);
      }
    }
    if ((SHADERS && !mods.isLoaded("embeddium"))
        || (RENDER_SCALE && !mods.isLoaded("cloth_config"))) {
      throw new AssertionError("Compatibility mod dependency did not load");
    }
    System.out.println("CBBG_FORGE_PROFILE_PASS " + PROFILE);
  }

  private Phase advance(Minecraft client) throws Exception {
    return switch (phase) {
      case ENABLED -> {
        verifyFormatAndCapture(client, GL30.GL_RGBA16F, "enabled.png");
        setMode("demo");
        yield Phase.DEMO;
      }
      case DEMO -> {
        verifyFormatAndCapture(client, GL30.GL_RGBA16F, "demo.png");
        setMode("disabled");
        yield Phase.DISABLED;
      }
      case DISABLED -> {
        verifyFormatAndCapture(client, GL11.GL_RGBA8, "disabled.png");
        setMode("enabled");
        yield Phase.RESTORED;
      }
      case RESTORED -> restored(client);
      case SHADER_ACTIVE, SHADER_RELOADED, SHADER_RESTORED -> advanceShader(client);
      case SCALE_HALF, SCALE_ONE, SCALE_DOUBLE -> advanceScale(client);
      case RESTART_ACTIVE -> {
        verifyShader(client, "restart-active");
        setShaders(false);
        yield Phase.RESTART_RESTORED;
      }
      case RESTART_RESTORED -> {
        verifySavedMode();
        verifyFormatAndCapture(client, GL30.GL_RGBA16F, "restart-restored.png");
        yield finish(client, "restart-read");
      }
      default -> throw new AssertionError("Unexpected world phase " + phase);
    };
  }

  private Phase restored(Minecraft client) throws Exception {
    verifyFormatAndCapture(client, GL30.GL_RGBA16F, "restored.png");
    if (PIXEL_CHECK) {
      logContext(client);
      setMode("demo");
      return Phase.PIXELS;
    }
    if (LIFECYCLE_CHECK) {
      Files.copy(Path.of("config/cbbg.json"), Path.of("lifecycle-start-cbbg.json"));
      logContext(client);
      lifecycle = new ClassicOpenGlLifecycle(client, WORLD, () -> ditherDraws);
      return Phase.LIFECYCLE;
    }
    if (SIGN_ATLAS) verifySignAtlas(client);
    if (!SHADERS) return beginScaleOrFinish(client);
    // Command feedback would cover the shader pixels sampled by the fixture.
    client.gui.getChat().clearMessages(false);
    IrisFixture.installPack();
    setShaders(true);
    return Phase.SHADER_ACTIVE;
  }

  private Phase advanceShader(Minecraft client) throws Exception {
    return switch (phase) {
      case SHADER_ACTIVE -> {
        verifyShader(client, "active");
        if (RESTART == Restart.WRITE) yield finish(client, "restart-write");
        IrisFixture.saveAndReload();
        yield Phase.SHADER_RELOADED;
      }
      case SHADER_RELOADED -> {
        verifyShader(client, "reloaded");
        setShaders(false);
        yield Phase.SHADER_RESTORED;
      }
      case SHADER_RESTORED -> {
        requireFormat(client.getMainRenderTarget(), GL30.GL_RGBA16F);
        verifySavedMode();
        System.out.println("CBBG_FORGE_SHADER_PASS restored format=34842");
        yield beginScaleOrFinish(client);
      }
      default -> throw new AssertionError("Unexpected shader phase " + phase);
    };
  }

  private Phase advanceScale(Minecraft client) throws Exception {
    return switch (phase) {
      case SCALE_HALF -> {
        verifyScale(client, 0.5f);
        setScale(1f);
        yield Phase.SCALE_ONE;
      }
      case SCALE_ONE -> {
        verifyScale(client, 1f);
        setScale(2f);
        yield Phase.SCALE_DOUBLE;
      }
      case SCALE_DOUBLE -> {
        verifyScale(client, 2f);
        yield finish(client, "smoke");
      }
      default -> throw new AssertionError("Unexpected scale phase " + phase);
    };
  }

  private static void logContext(Minecraft client) {
    var capabilities = GL.getCapabilities();
    System.out.println(
        "CBBG_FORGE_GL_CONTEXT "
            + Objects.requireNonNull(GL11.glGetString(GL11.GL_VERSION))
            + " | "
            + Objects.requireNonNull(GL11.glGetString(GL20.GL_SHADING_LANGUAGE_VERSION))
            + " | "
            + GLFW.glfwGetWindowAttrib(client.getWindow().getWindow(), GLFW.GLFW_OPENGL_PROFILE)
            + " | "
            + capabilities.OpenGL30
            + " | "
            + capabilities.OpenGL32);
  }

  private static Phase beginScaleOrFinish(Minecraft client)
      throws IOException, ReflectiveOperationException {
    if (!RENDER_SCALE) return finish(client, "smoke");
    setScale(0.5f);
    return Phase.SCALE_HALF;
  }

  private static Phase finish(Minecraft client, String scenario) throws IOException {
    String marker = "CBBG_FORGE_" + scenario.replace('-', '_').toUpperCase(Locale.ROOT) + "_PASS";
    Files.writeString(Path.of(scenario + "-pass.txt"), marker + "\n");
    System.out.println(marker);
    client.stop();
    return Phase.DONE;
  }

  private static void setShaders(boolean enabled) {
    Object config = Objects.requireNonNull(IrisFixture.iris("getIrisConfig"));
    IrisFixture.invoke(config, "setShaderPackName", String.class, "cbbg-parity");
    IrisFixture.invoke(config, "setShadersEnabled", boolean.class, enabled);
    IrisFixture.saveAndReload();
  }

  private static void verifySavedMode() throws IOException {
    String mode =
        JsonParser.parseString(Files.readString(Path.of("config/cbbg.json")))
            .getAsJsonObject()
            .get("mode")
            .getAsString();
    if (!mode.equalsIgnoreCase("enabled"))
      throw new AssertionError("Saved CBBG mode changed: " + mode);
  }

  private static void verifyShader(Minecraft client, String state) throws Exception {
    var target = client.getMainRenderTarget();
    requireFormat(target, GL11.GL_RGBA8);
    verifySavedMode();
    try (var image = Screenshot.takeScreenshot(target)) {
      image.writeToFile(Path.of("shader-" + state + ".png"));
      IrisFixture.assertFinalShader(image, "Oculus did not draw the deterministic shader fixture");
    }
    System.out.println("CBBG_FORGE_SHADER_PASS " + state + " format=32856");
  }

  private static void setScale(float scale) throws ReflectiveOperationException {
    Class<?> renderer = Class.forName("dev.zelo.renderscale.RenderScale");
    Object instance = renderer.getMethod("getInstance").invoke(null);
    Object config = Objects.requireNonNull(renderer.getMethod("getConfig").invoke(null));
    config.getClass().getField("scale").setFloat(config, scale);
    config.getClass().getField("forceLinear").setBoolean(config, scale == 1f);
    renderer.getMethod("onResolutionChanged").invoke(instance);
  }

  @SuppressWarnings("ReferenceEquality") // The scaled world target must be a separate instance.
  private static void verifyScale(Minecraft client, float scale) throws Exception {
    Class<?> renderer = Class.forName("dev.zelo.renderscale.RenderScale");
    Object instance = renderer.getMethod("getInstance").invoke(null);
    var world =
        (RenderTarget) Objects.requireNonNull(renderer.getField("renderTarget").get(instance));
    var main = client.getMainRenderTarget();
    if (world == main
        || world.width != (int) (main.width * scale)
        || world.height != (int) (main.height * scale)) {
      throw new AssertionError(
          "Wrong RenderScale target at " + scale + "x: " + world.width + "x" + world.height);
    }
    requireFormat(world, GL30.GL_RGBA16F);
    int expectedFilter = scale >= 1f ? GL11.GL_LINEAR : GL11.GL_NEAREST;
    int binding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    GlStateManager._bindTexture(world.getColorTextureId());
    try {
      if (GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER) != expectedFilter
          || GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER)
              != expectedFilter) {
        throw new AssertionError("Wrong RenderScale filter at " + scale + "x");
      }
    } finally {
      GlStateManager._bindTexture(binding);
    }
    System.out.println(
        "CBBG_FORGE_SCALE_PASS "
            + scale
            + "x "
            + world.width
            + "x"
            + world.height
            + " format=34842 filter="
            + expectedFilter);
  }

  private static void setMode(String mode) throws CommandSyntaxException {
    command("cbbg mode set " + mode);
  }

  private static void command(String command) throws CommandSyntaxException {
    var dispatcher = ClientCommandHandler.getDispatcher();
    if (dispatcher == null || dispatcher.execute(command, ClientCommandHandler.getSource()) != 1) {
      throw new AssertionError("Client command failed: " + command);
    }
  }

  private void verifySignAtlas(Minecraft client) throws Exception {
    var modes = List.of("enabled", "demo", "disabled");
    try (ClassicSignAtlasSmoke atlas = new ClassicSignAtlasSmoke(client)) {
      atlas.check();
      for (String mode : modes) {
        setMode(mode);
        requireFormat(
            client.getMainRenderTarget(),
            mode.equals("disabled") ? GL11.GL_RGBA8 : GL30.GL_RGBA16F);
        atlas.resizeAndCheck(31, 19);
        atlas.resizeAndCheck(47, 23);
      }
    } finally {
      setMode("enabled");
      client.getMainRenderTarget().bindWrite(true);
    }
    if (hudFrames == 0) throw new AssertionError("ImmediatelyFast HUD batching was not observed");
    System.out.println(
        "CBBG_FORGE_ATLAS_PASS checks=" + (1 + 2 * modes.size()) + " hudFrames=" + hudFrames);
  }

  private static void verifyFormatAndCapture(Minecraft client, int expected, String file)
      throws Exception {
    var target = client.getMainRenderTarget();
    requireFormat(target, expected);
    try (var screenshot = Screenshot.takeScreenshot(target)) {
      screenshot.writeToFile(Path.of(file));
    }
    System.out.println(
        "CBBG_FORGE_FORMAT_PASS "
            + file
            + " format="
            + expected
            + " renderer="
            + GL11.glGetString(GL11.GL_RENDERER));
  }

  static void requireFormat(RenderTarget target, int expected) {
    int binding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
    GlStateManager._bindTexture(target.getColorTextureId());
    int actual;
    try {
      actual = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
    } finally {
      GlStateManager._bindTexture(binding);
    }
    if (actual != expected) throw new AssertionError("Expected " + expected + ", got " + actual);
  }
}
