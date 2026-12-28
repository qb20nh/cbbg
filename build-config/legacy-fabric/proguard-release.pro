-include ../proguard-release.pro

# Java 8's EnumMap and Enum.valueOf look up values() reflectively.
-keepclassmembers enum com.qb20nh.cbbg.config.CbbgConfig$PixelFormat {
    public static **[] values();
}
-keepclassmembers enum com.qb20nh.cbbg.config.CbbgConfig$Mode {
    public static **[] values();
}
