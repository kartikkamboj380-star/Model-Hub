# Model Hub ProGuard/R8 rules.
# Minification is currently disabled in app/build.gradle.kts (release APK stays
# debuggable while the pure-Kotlin inference engine is performance-tuned), but
# these rules are ready for when it is enabled.

# Keep Kotlin metadata and coroutines internals.
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepattributes AnnotationDefault

# WorkManager workers are instantiated reflectively.
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# ObjectBox/SQLiteOpenHelper not used; keep Room-generated code if added later.
-dontwarn androidx.room.paging.**

# Enum values are accessed reflectively by DataStore keys in some paths.
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
