-include ../proguard-release.pro

# ProGuard misremaps the annotated Java 17 local variables in this class.
-keep,allowshrinking,allowobfuscation class com.qb20nh.cbbg.render.stbn.STBNGenerator { *; }

# Java 8's EnumMap and Enum.valueOf look up values() reflectively.
-keepclassmembers enum com.qb20nh.cbbg.config.CbbgConfig$PixelFormat {
    public static **[] values();
}
-keepclassmembers enum com.qb20nh.cbbg.config.CbbgConfig$Mode {
    public static **[] values();
}
