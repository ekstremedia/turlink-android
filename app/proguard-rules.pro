# MapLibre Native JNI & reflection keep rules
-keep class org.maplibre.android.** { *; }
-dontwarn org.maplibre.android.**

# JNA rules for UniFFI bindings (turlink-core)
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-dontwarn java.awt.**
