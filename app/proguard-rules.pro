# Keep Kotlin JNI bridge untouched by R8
-keep class org.librecut.nativecore.NativeCore { *; }
-keep class org.librecut.nativecore.** { *; }

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class org.librecut.**$$serializer { *; }
-keepclassmembers class org.librecut.** {
    *** Companion;
}
-keepclasseswithmembers class org.librecut.** {
    kotlinx.serialization.KSerializer serializer(...);
}
