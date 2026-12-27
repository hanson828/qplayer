-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,SourceFile,LineNumberTable

# Core Java DTOs, settings, storage, bridge, cache, and Rhino plugin host APIs (Gson & JS reflection)
-keep class dev.t1m3.qplayer.model.** { *; }
-keep class dev.t1m3.qplayer.media.** { *; }
-keep class dev.t1m3.qplayer.netease.** { *; }
-keep class dev.t1m3.qplayer.plugin.** { *; }
-keep class dev.t1m3.qplayer.playlist.** { *; }
-keep class dev.t1m3.qplayer.settings.** { *; }
-keep class dev.t1m3.qplayer.store.** { *; }
-keep class dev.t1m3.qplayer.bridge.** { *; }
-keep class dev.t1m3.qplayer.ai.** { *; }
-keep class dev.t1m3.qplayer.cache.** { <fields>; <init>(...); }
-keep class dev.t1m3.qplayer.library.** { *; }

# Rhino JS engine & Lyricon & Gson (ICU4J is excluded on Android in favor of android.icu.*)
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn com.ibm.icu.**
-dontwarn dev.t1m3.qplayer.lyric.Icu4jUnicodeBreaksBackend
-keep class io.github.proify.lyricon.** { *; }
-dontwarn io.github.proify.lyricon.**
-keep class com.google.gson.** { *; }
-dontwarn com.google.gson.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
