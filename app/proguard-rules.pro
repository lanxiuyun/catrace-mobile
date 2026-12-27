# Keep kotlinx.serialization generated serializers.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.catrace.mobile.core.**$$serializer { *; }
-keepclassmembers class com.catrace.mobile.core.** {
    *** Companion;
}
-keepclasseswithmembers class com.catrace.mobile.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}
