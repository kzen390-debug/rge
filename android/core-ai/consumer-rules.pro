# Keep Kotlinx Serialization models for RGE AI provider DTOs
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class com.rge.ai.** {
    *** Companion;
}
-keepclasseswithmembers class com.rge.ai.** {
    kotlinx.serialization.KSerializer serializer(...);
}
