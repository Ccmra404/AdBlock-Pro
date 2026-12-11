# Manifest-declared entry points are kept by the Android Gradle plugin itself;
# this file only pins the two classes that the system instantiates by name.
-keep class com.ccmra.adblockpro.MainActivity { *; }
-keep class com.ccmra.adblockpro.tile.TakeoverTileService { *; }

# Compose ships optional annotations that R8 reports as missing.
-dontwarn org.jetbrains.annotations.**
