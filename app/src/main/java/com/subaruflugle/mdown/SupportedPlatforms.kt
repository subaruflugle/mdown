package com.subaruflugle.mdown

import java.net.URI
import java.util.Locale

/** Link-based platforms intentionally supported by MDOWN. */
object SupportedPlatforms {
    private val domains = listOf(
        "youtube.com",
        "youtu.be",
        "youtube-nocookie.com",
        "tiktok.com",
        "instagram.com",
        "instagr.am",
        "facebook.com",
        "fb.watch",
        "fb.me",
        "fb.com"
    )

    fun accepts(url: String): Boolean {
        val host = try {
            URI(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.")
        } catch (_: Exception) {
            null
        } ?: return false
        return domains.any { host == it || host.endsWith(".$it") }
    }
}
