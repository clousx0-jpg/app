# kotlinx.serialization keeps its own rules through its consumer proguard file.
-keepattributes *Annotation*, InnerClasses, Signature

# Generated serializers and companions of the app's data models.
-keepclassmembers class com.brainrot.pigeon.** {
    *** Companion;
}
-keepclasseswithmembers class com.brainrot.pigeon.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
