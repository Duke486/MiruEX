# ProGuard / R8 rules for MiruEX (SpatialCinema VR)
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# General JNI safeguard
-keepclasseswithmembernames class * {
    native <methods>;
}

# kotlinx.serialization runtime & generated serializers
-keepattributes RuntimeVisibleAnnotations, AnnotationDefault
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.spatialmedia.**$$serializer { *; }
-keepclassmembers class com.spatialmedia.** {
    *** Companion;
}
-keepclasseswithmembers class com.spatialmedia.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class **
-keep class <1>$$serializer { *; }

# App domain & serialized data models
-keep class com.spatialmedia.domain.** { *; }
-keep class com.spatialmedia.data.emby.** { *; }
-keep class com.spatialmedia.data.HomePageSnapshot** { *; }
-keep class com.spatialmedia.data.scraper.** { *; }
-keep class com.spatialmedia.data.webdav.** { *; }
-keep class com.spatialmedia.data.security.LanConfigServer$LanConfigPayload** { *; }
-keep class com.spatialmedia.data.voice.DoubaoStreamingAsrProtocol$** { *; }

# Meta Spatial SDK (native / reflection / ECS components)
-keep class com.meta.spatial.** { *; }
-dontwarn com.meta.spatial.**

# libass-kt / libass-media JNI bindings
-keep class io.github.peerless2012.ass.** { *; }
-dontwarn io.github.peerless2012.ass.**

# Jellyfin Media3 FFmpeg audio decoder JNI bindings
-keep class org.jellyfin.media3.ffmpeg.** { *; }
-dontwarn org.jellyfin.media3.ffmpeg.**
