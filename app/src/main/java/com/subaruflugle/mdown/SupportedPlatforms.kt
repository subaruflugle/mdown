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
        "fb.com",
        "pinterest.com",
        "pinterest.co.uk",
        "pinterest.de",
        "pinterest.fr",
        "pinterest.ca",
        "pinterest.com.au",
        "pinterest.jp",
        "pinterest.es",
        "x.com",
        "twitter.com",
        "kwai.com",
        "kw.ai",
        "threads.com",
        "threads.net",
        "snapchat.com",
        "dailymotion.com",
        "dai.ly",
        "soundcloud.com",
        "snd.sc",
        "bsky.app",
        "bsky.social",
        "spotify.com",
        "spotify.link",
        "spoti.fi"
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
