package com.mora.nora

/** Jembatan Rust core; fallback Kotlin bila .so belum termuat. */
object RustCore {
    private val loaded: Boolean = try {
        System.loadLibrary("mora_nora_core"); true
    } catch (_: Throwable) { false }

    private external fun nativeCleanUrl(url: String): String?
    private external fun nativeIsAdHost(host: String): Boolean
    private external fun nativeSnsCount(): Int

    fun cleanUrl(url: String): String =
        if (loaded) runCatching { nativeCleanUrl(url) }.getOrNull() ?: url else url

    fun isAdHost(host: String): Boolean =
        loaded && runCatching { nativeIsAdHost(host) }.getOrDefault(false)

    fun snsCount(): Int =
        if (loaded) runCatching { nativeSnsCount() }.getOrDefault(0) else 0
}
