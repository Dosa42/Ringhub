# RingHub R8 / ProGuard optimization rules

# Preserve line numbers for crash diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve Kotlin metadata & annotations used by Compose, Room, and kotlinx.serialization
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations
-keep class kotlin.Metadata { *; }

# RingHub Room entities, enums, and serializable models
-keep class com.example.data.model.** { *; }
-keep enum com.example.data.model.** { *; }
-keepclassmembers class * extends androidx.room.RoomDatabase {
    <init>();
}
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Android ForegroundService & Activities referenced from manifest
-keep class com.example.RingHubApp { *; }
-keep class com.example.MainActivity { *; }
-keep class com.example.ShareReceiverActivity { *; }
-keep class com.example.data.transfer.TransferForegroundService { *; }

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Firebase AI Logic / App Check & kotlinx.serialization
-keep class com.google.firebase.ai.** { *; }
-keep class com.google.firebase.appcheck.** { *; }
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.google.firebase.ai.**$$serializer { *; }

# org.json
-keep class org.json.** { *; }
