# smbj dispatches events to annotated methods (mbassador) and builds messages by reflection.
-keep class com.hierynomus.** { *; }
-keep class net.engio.mbassy.** { *; }
-keep class com.rapid7.client.dcerpc.** { *; }
-keepattributes RuntimeVisibleAnnotations,Signature,InnerClasses,EnclosingMethod

# Desktop-Java classes these libraries mention but never use on Android.
-dontwarn javax.**
-dontwarn java.beans.**
-dontwarn java.lang.management.**
-dontwarn org.ietf.jgss.**
-dontwarn org.slf4j.**
-dontwarn sun.misc.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.j2objc.annotations.**
-dontwarn org.checkerframework.**
-dontwarn org.bouncycastle.**
-dontwarn net.engio.mbassy.**
-dontwarn com.hierynomus.**
-dontwarn com.rapid7.client.dcerpc.**

# Media3 loads the FFmpeg audio renderer by name.
-keep class androidx.media3.decoder.ffmpeg.** { *; }
