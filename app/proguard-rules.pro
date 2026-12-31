# ProGuard / R8 rules for GravityTube (Google Play Release)

# Keep Entire Application Codebase & Components
-keep class com.antigravity.media.** { *; }
-keepclassmembers class com.antigravity.media.** { *; }
-dontwarn com.antigravity.media.**

# Keep Domain and Model Data Classes
-keep class com.antigravity.media.domain.model.** { *; }
-keepclassmembers class com.antigravity.media.domain.model.** { *; }

# Keep Room Database Entities & DAOs
-keep class androidx.room.** { *; }
-dontwarn androidx.room.**
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Dao class * { *; }
-keep @androidx.room.Entity class * { *; }

# Keep Gson Serialized Models & Adapters
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keepattributes Signature
-keepattributes *Annotation*
-dontwarn sun.misc.**

# Keep OkHttp & Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class okhttp3.** { *; }
-keep interface okhttp3.** { *; }

# Keep NewPipe Extractor & Rhino Javascript Engine
-dontwarn org.schabi.newpipe.extractor.**
-keep class org.schabi.newpipe.extractor.** { *; }
-keep interface org.schabi.newpipe.extractor.** { *; }
-dontwarn org.mozilla.javascript.**
-keep class org.mozilla.javascript.** { *; }
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn org.jsoup.**
-keep class org.jsoup.** { *; }

# Keep SQLCipher
-dontwarn net.sqlcipher.**
-keep class net.sqlcipher.** { *; }

# Keep Compose Runtime
-keep class androidx.compose.** { *; }
-dontwarn androidx.compose.**

# Keep Coroutines
-keepclassmembers class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**
