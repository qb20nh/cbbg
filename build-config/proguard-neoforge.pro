-include proguard-release.pro

-keep class com.qb20nh.cbbg.CbbgNeoForgeClient { *; }

# ProGuard fails to remap local-variable type annotations when it reuses or removes slots.
-optimizations !code/allocation/variable,!code/removal/variable

# Keep obfuscated mod packages distinct from those in the separately processed library.
-flattenpackagehierarchy com.qb20nh.cbbg.internal.mod
