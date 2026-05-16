# Add project specific ProGuard rules here.
# Keep ADB protocol classes since they use reflection
-keep class io.github.muntashirakon.adb.** { *; }
-keep class com.github.muntashirAkon.spake2.** { *; }
-keep class org.bouncycastle.** { *; }
# Keep our public API
-keep class me.rerere.adbagent.** { public *; }
