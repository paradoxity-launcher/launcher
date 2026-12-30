# Keep JNI bridge methods called from native-host
-keep class com.paradox.launcher.runner.NativePortBridge { *; }
# native-host registers natives with RegisterNatives on this class (and its pre-rename name) and
# calls NativePortBridge.onAchievementUnlocked(String, String, int) by name.
-keep class com.auroraport.launcher.runner.NativePortBridge { *; }
-keepclasseswithmembernames class * { native <methods>; }
# LaunchConfig and the stored profiles are plain JSON (org.json); enums are read with valueOf.
-keepclassmembers enum com.paradox.launcher.** { public static **[] values(); public static ** valueOf(java.lang.String); }
