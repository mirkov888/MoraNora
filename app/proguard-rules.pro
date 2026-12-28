# JNI Rust core + JavascriptInterface blob: nama tidak boleh di-obfuscate.
-keep class com.mora.nora.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
