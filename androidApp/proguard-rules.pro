# kotlinx.serialization: keep generated serializers for @Serializable classes (navigation routes,
# JSON columns). The library ships its own consumer rules; these cover the app's classes.
-keepclassmembers @kotlinx.serialization.Serializable class com.ghostnotes.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.ghostnotes.**$$serializer { *; }
