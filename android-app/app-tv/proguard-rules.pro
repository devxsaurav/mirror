# Keep OkHttp / Media3 / Kotlin Coroutines essentials for lean TV R8 release builds
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

-keepclassmembers class * extends android.database.sqlite.SQLiteOpenHelper {
    public <init>(android.content.Context);
}
