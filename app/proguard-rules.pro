# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class io.redpotify.app.**$$serializer { *; }
-keepclassmembers class io.redpotify.app.** {
    *** Companion;
}
-keepclasseswithmembers class io.redpotify.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# NewPipeExtractor + Rhino JS engine + Jsoup
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn org.jsoup.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**

# Media3 / ExoPlayer
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Room
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# Glance AppWidget
-keep class io.redpotify.app.widget.** { *; }

# BotGuard WebView PoToken JavaScript bridge
-keepclassmembers class io.redpotify.app.data.youtube.potoken.PoTokenWebView {
    @android.webkit.JavascriptInterface <methods>;
}

# yt-dlp/ejs WebView solver bridge
-keepclassmembers class io.redpotify.app.data.youtube.WebViewEjsEngine {
    @android.webkit.JavascriptInterface <methods>;
}
