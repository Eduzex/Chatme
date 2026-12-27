# ChatMe ProGuard/R8 rules.
# Release minify is currently OFF (isMinifyEnabled = false in
# app/build.gradle.kts); this file exists so the referenced rules file is
# present and so enabling minify later does not silently break Firestore
# reflection mapping. Smoke-test a release APK before turning minify on.

# Firestore models are (de)serialised reflectively by field name.
-keep class com.example.data.model.** { *; }
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes EnclosingMethod
-keepattributes InnerClasses

# Firebase / Google Play services keep rules ship with those libraries;
# keep the app entry points that are referenced from the manifest.
-keep class com.example.MainActivity { *; }
-keep class com.example.data.util.ChatMeMessagingService { *; }

# ZXing QR generation.
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**

# Biometric prompt callbacks.
-keep class androidx.biometric.** { *; }

# Coil image loading (GIF decoder is registered by class reference).
-keep class coil.** { *; }
-dontwarn coil.**

# Kotlin coroutines / metadata.
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.**
