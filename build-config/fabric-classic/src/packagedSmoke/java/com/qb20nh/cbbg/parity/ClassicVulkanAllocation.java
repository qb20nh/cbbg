package com.qb20nh.cbbg.parity;

import java.lang.reflect.Method;
import java.net.URI;
import java.nio.LongBuffer;
import org.lwjgl.PointerBuffer;

/** Uses a test-only agent to substitute a VMA result before an allocation takes place. */
public final class ClassicVulkanAllocation {
  private static final int RGBA8 = 37;
  private static final int RGBA16F = 97;
  private static final int RGBA32F = 109;
  private static final int OUT_OF_DEVICE_MEMORY = -2;
  private static final String PROFILE = System.getProperty("cbbg.test.vulkanAllocation", "");
  private static final String CANDIDATE = System.getProperty("cbbg.test.jar");
  private static final StackWalker STACK =
      StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
  private static ImageMethods imageMethods;
  private static long partialColor;
  private static int partialFrees;
  private static boolean depthRejected = false;

  private ClassicVulkanAllocation() {}

  public static int createImage(
      long allocator,
      Object info,
      Object options,
      LongBuffer image,
      PointerBuffer allocation,
      Object details)
      throws ReflectiveOperationException {
    ImageMethods methods = resolveImageMethods(info, options);
    int colorFormat = (int) methods.format().invoke(info);
    int flags = (int) methods.usage().invoke(info);
    boolean isColor = isColorAttachment(flags, colorFormat);
    boolean isDepth = flags == 0x24;
    boolean scene = (isColor || isDepth) && hasCbbgCaller();
    if (scene && isColor && rejectsColor(colorFormat)) {
      return reject(colorFormat, "color");
    }
    if (scene && isDepth && partialColor != 0 && !depthRejected) {
      depthRejected = true;
      return reject(colorFormat, "depth");
    }
    int result =
        (int) methods.allocate().invoke(null, allocator, info, options, image, allocation, details);
    if (result == 0 && (scene || depthRejected)) {
      observeCreatedImage(image.get(0), info, colorFormat, scene, isColor);
    }
    return result;
  }

  private static boolean isColorAttachment(int flags, int colorFormat) {
    return flags == 0x14
        && (colorFormat == RGBA8 || colorFormat == RGBA16F || colorFormat == RGBA32F);
  }

  private static boolean rejectsColor(int colorFormat) {
    return PROFILE.equals("all") || (PROFILE.equals("float") && colorFormat != RGBA8);
  }

  private static void observeCreatedImage(
      long image, Object info, int colorFormat, boolean scene, boolean isColor)
      throws ReflectiveOperationException {
    if (scene) ClassicVulkanNativeAllocation.observeImage(image);
    if (depthRejected && image == partialColor) partialColor = 0;
    if (scene && isColor && !depthRejected && isPartialColor(colorFormat, info)) {
      partialColor = image;
    }
  }

  private static synchronized ImageMethods resolveImageMethods(Object info, Object options)
      throws ReflectiveOperationException {
    if (imageMethods == null) {
      Class<?> infoType = info.getClass();
      Method allocate =
          Class.forName("org.lwjgl.util.vma.Vma")
              .getMethod(
                  "vmaCreateImage",
                  long.class,
                  infoType,
                  options.getClass(),
                  LongBuffer.class,
                  PointerBuffer.class,
                  Class.forName("org.lwjgl.util.vma.VmaAllocationInfo"));
      imageMethods =
          new ImageMethods(allocate, infoType.getMethod("format"), infoType.getMethod("usage"));
    }
    return imageMethods;
  }

  private record ImageMethods(Method allocate, Method format, Method usage) {}

  static boolean hasCbbgCaller() {
    return STACK.walk(
        stack ->
            stack
                .map(StackWalker.StackFrame::getDeclaringClass)
                .map(type -> type.getProtectionDomain().getCodeSource())
                .anyMatch(
                    source ->
                        source != null
                            && CANDIDATE != null
                            && CANDIDATE.equals(
                                URI.create(source.getLocation().toExternalForm()).getPath())));
  }

  private static boolean isPartialColor(int colorFormat, Object info)
      throws ReflectiveOperationException {
    if (PROFILE.equals("depth")) return colorFormat == RGBA32F;
    if (!PROFILE.equals("resize") || colorFormat != RGBA16F) return false;
    Object extent = info.getClass().getMethod("extent").invoke(info);
    Class<?> type = extent.getClass();
    return (int) type.getMethod("width").invoke(extent) == 736
        && (int) type.getMethod("height").invoke(extent) == 552;
  }

  private static int reject(int format, String attachment) {
    System.out.println("CBBG_CLASSIC_VULKAN_REJECT " + attachment + " format=" + format);
    return OUT_OF_DEVICE_MEMORY;
  }

  public static void observeFree(long image) {
    ClassicVulkanNativeAllocation.observeImageFree(image);
    if (image != 0 && image == partialColor && depthRejected) {
      partialFrees++;
      System.out.println("CBBG_CLASSIC_VULKAN_PARTIAL_FREE count=" + partialFrees);
    }
  }
}
