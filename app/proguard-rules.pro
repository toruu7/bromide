-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep class com.toruu7.openfilm.camera.NativeHdrPlusBridge { *; }
-keep class com.toruu7.openfilm.contract.** { *; }
-keep class com.toruu7.openfilm.filmpack.** { *; }
-keep class com.toruu7.openfilm.session.** { *; }
-keep,includedescriptorclasses class com.toruu7.openfilm.**$$serializer { *; }
-keepclassmembers class com.toruu7.openfilm.** {
    *** Companion;
}
-keepclasseswithmembers class com.toruu7.openfilm.** {
    kotlinx.serialization.KSerializer serializer(...);
}
