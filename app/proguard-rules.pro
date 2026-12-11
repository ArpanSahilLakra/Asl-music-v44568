# Fast R8 reachability tree-shaking + resource shrinking without slow whole-program optimization or obfuscation
-dontobfuscate
-dontoptimize
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations

# Standard Android entry points
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}
-keepclassmembers class * extends android.app.Activity {
    public void *(android.view.View);
}
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# kotlinx.serialization (Supabase, remote config, Innertube, API models, nav routes)
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.mochyy.mochymusic.**$$serializer { *; }
-keep,includedescriptorclasses class com.music.**$$serializer { *; }
-keepclassmembers class com.mochyy.mochymusic.** {
    *** Companion;
}
-keepclassmembers class com.music.** {
    *** Companion;
}
-keepclasseswithmembers class com.mochyy.mochymusic.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.music.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1>$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room & Hilt generated classes
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keep @androidx.room.Dao class *
-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }
-keep class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}

# Remote config & API models
-keep class com.mochyy.mochymusic.remote.** { *; }
-keep class com.mochyy.mochymusic.api.** { *; }

# Google Mobile Ads
-keep class com.google.android.gms.ads.** { *; }

# WEB_REMIX Streaming - WebView JavaScript interfaces
-keepclassmembers class com.mochyy.mochymusic.utils.sabr.EjsNTransformSolver$SolverWebView {
    @android.webkit.JavascriptInterface public *;
}
-keepclassmembers class com.mochyy.mochymusic.utils.cipher.CipherWebView {
    @android.webkit.JavascriptInterface public *;
}
-keepclassmembers class com.mochyy.mochymusic.utils.potoken.PoTokenWebView {
    @android.webkit.JavascriptInterface public *;
}

# Keep Java Serialization classes used for queue persistence
-keep class com.mochyy.mochymusic.models.PersistQueue { *; }
-keep class com.mochyy.mochymusic.models.PersistPlayerState { *; }
-keep class com.mochyy.mochymusic.models.QueueData { *; }
-keep class com.mochyy.mochymusic.models.QueueType { *; }
-keepclassmembers class * implements java.io.Serializable {
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# Keep JNI native method bridges
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep FfmpegFallbackRenderer & Media3 reflection entry points
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keep class androidx.media3.exoplayer.** { *; }

# Suppress optional transitive warnings
-dontwarn javax.servlet.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.slf4j.**
-dontwarn java.beans.**
-dontwarn com.google.re2j.**
-dontwarn com.atilika.kuromoji.**
-dontwarn org.schabi.newpipe.**
-dontwarn org.mozilla.javascript.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
-dontwarn kotlin.reflect.**
-dontwarn io.ktor.**
-dontwarn androidx.window.extensions.**
-dontwarn androidx.window.sidecar.**
-keep class com.mochyy.mochymusic.ai.** { *; }
-keep class com.mochyy.mochymusic.account.** { *; }
-keep class com.mochyy.mochymusic.backup.** { *; }
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keep class com.google.android.gms.auth.api.identity.** { *; }
-dontwarn com.google.firebase.**
-dontwarn com.google.android.recaptcha.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn retrofit2.**
