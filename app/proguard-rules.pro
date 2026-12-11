# Manifest-declared entry points are kept by the Android Gradle plugin itself;
# this file only pins the classes the system or WebView calls by name.
-keep class com.ccmra.adblockpro.MainActivity { *; }
-keep class com.ccmra.adblockpro.shortcut.ShortcutActionActivity { *; }
-keep class com.ccmra.adblockpro.tile.TakeoverTileService { *; }

# window.ksu is called from JavaScript, so its methods are never referenced
# from Java/Kotlin code that R8 can see.
-keepclassmembers class com.ccmra.adblockpro.web.KsuBridge {
    @android.webkit.JavascriptInterface <methods>;
}
