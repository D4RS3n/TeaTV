-dontwarn okhttp3.**
-dontwarn coil.**
-keep class com.teatv.app.data.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.teatv.app.auth.WebLoginActivity$KeyBridge { *; }