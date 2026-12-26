# ScreenLingua ProGuard / R8 Rules
-keepattributes *Annotation*

# Keep ML Kit classes
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
