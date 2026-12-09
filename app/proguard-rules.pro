# Gson maps the Stash GraphQL replies reflectively onto the DTOs in StashClient.kt, so their
# fields must survive shrinking even though nothing in the code references them by name.
-keepattributes Signature
-keepattributes *Annotation*
-keep class com.stash.screensaver.** { *; }

# Glide's generated registry and its annotation-processed modules.
-keep public class * implements com.bumptech.glide.module.GlideModule
-keep class * extends com.bumptech.glide.module.AppGlideModule { <init>(...); }
-keep public enum com.bumptech.glide.load.ImageHeaderParser$** { **[] $VALUES; public *; }

# OkHttp's optional platform hooks.
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
