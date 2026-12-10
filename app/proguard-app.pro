# Rules for the R8-optimised release build (phone and TV).
# Keep names so crash logs stay readable and nothing looked up by name breaks.
-dontobfuscate

# Referenced only by name from the manifest (Cast options provider meta-data).
-keep class dev.arrhub.jellyfin.CastOptionsProvider { <init>(); }

# Enums are stored in preferences by name and restored with valueOf().
-keepclassmembers enum dev.arrhub.** { *; }

# kotlinx.serialization: keep generated serializers for our @Serializable classes
# (the library ships its own rules; these cover companion lookups in our package).
-keepclassmembers @kotlinx.serialization.Serializable class dev.arrhub.** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class dev.arrhub.**$$serializer { *; }

# OkHttp optional platform classes.
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# SemanticsTrim sets this list by name (Compose's accessibility work only for screen-reading services).
-keepclassmembers class androidx.compose.ui.platform.AndroidComposeViewAccessibilityDelegateCompat { java.util.List enabledServices; }
