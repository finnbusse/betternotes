# JNI entry points are resolved by name from the Rust library.
-keep class de.finnbusse.betternotes.core.engine.NativeEngine { *; }
-keep class de.finnbusse.betternotes.core.engine.NativePdf { *; }

# Work that version 1.2.1 or an earlier one queued names these classes (EarlierWorkers.kt); nothing else does.
-keep class * extends de.finnbusse.betternotes.feature.settings.backup.UpkeepWorker { <init>(...); }

# kotlinx.serialization: keep generated serializers of our models.
-keepattributes *Annotation*, InnerClasses, Signature
-keepclassmembers class de.finnbusse.betternotes.** {
    *** Companion;
}
-keepclasseswithmembers class de.finnbusse.betternotes.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room entities and enums stored by name.
-keepclassmembers enum de.finnbusse.betternotes.** { *; }

# ML Kit is put together from the classes its manifest names, each made by reflection with the
# constructor without arguments. The rule its library brings along keeps these classes but not that
# constructor, and R8 takes it at its word (AGP 9). Without it ML Kit starts, knows no model and
# every download fails, in the release only. checkReleaseReflection looks at the outcome.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }

# ML Kit / Play services ship their own consumer rules; silence optional references.
-dontwarn com.google.android.gms.**
-dontwarn org.jspecify.annotations.**
