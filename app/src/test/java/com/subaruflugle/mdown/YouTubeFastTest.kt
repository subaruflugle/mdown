package com.subaruflugle.mdown

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The in-process reader must only claim the links it can actually read, so every other platform
 * keeps going through yt-dlp exactly as before.
 */
class YouTubeFastTest {

    @Test
    fun takesYouTubeLinks() {
        assertTrue(YouTubeFast.handles("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(YouTubeFast.handles("https://youtube.com/shorts/abc"))
        assertTrue(YouTubeFast.handles("https://m.youtube.com/watch?v=abc"))
        assertTrue(YouTubeFast.handles("https://youtu.be/dQw4w9WgXcQ"))
        assertTrue(YouTubeFast.handles("https://www.youtube-nocookie.com/embed/abc"))
    }

    @Test
    fun leavesEverythingElseToYtDlp() {
        assertFalse(YouTubeFast.handles("https://www.tiktok.com/@someone/video/1"))
        assertFalse(YouTubeFast.handles("https://soundcloud.com/someone/track"))
        assertFalse(YouTubeFast.handles("https://notyoutube.com/watch?v=1"))
        assertFalse(YouTubeFast.handles("https://youtube.com.example.org/watch?v=1"))
        assertFalse(YouTubeFast.handles(""))
    }
}
