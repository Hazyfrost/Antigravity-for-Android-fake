# Project-specific ProGuard / R8 rules.

# Keep methods exposed to WebView JavaScript via @JavascriptInterface.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
