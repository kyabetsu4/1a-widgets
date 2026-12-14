# Keep kotlinx.serialization generated serializers for GlanceCanvas schema
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.glancecanvas.schema.**$$serializer { *; }
-keepclassmembers class com.glancecanvas.schema.** {
    *** Companion;
}
-keepclasseswithmembers class com.glancecanvas.schema.** {
    kotlinx.serialization.KSerializer serializer(...);
}
