package com.subaruflugle.mdown

import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale

/**
 * Reads a YouTube link inside the app instead of through the bundled yt-dlp.
 *
 * yt-dlp is Python: starting it costs seconds, and the sheet used to wait for it before it could
 * show a single quality. This runs in the app's own process, so the qualities and their sizes are
 * there in well under a second.
 *
 * It only *reads* the link. The download still runs through yt-dlp with the same format ids
 * (YouTube's itags), so the download path, the progress reporting and the merger are untouched.
 * Any failure here returns null and the caller falls back to yt-dlp.
 */
object YouTubeFast {

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/120.0.0.0 Mobile Safari/537.36"
    private const val MAX_VIDEO_QUALITIES = 6
    private const val MAX_AUDIO_QUALITIES = 4

    private val initLock = Any()
    private var initialized = false

    /** True when this is a link NewPipe Extractor can read for us. */
    fun handles(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "youtu.be" ||
            host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")
    }

    /** The link's qualities, or null when it cannot be read here. */
    fun analyze(url: String): MediaInfo? {
        if (!handles(url)) return null
        return try {
            ensureInitialized()
            fromInfo(url, StreamInfo.getInfo(ServiceList.YouTube, url))
        } catch (t: Throwable) {
            null
        }
    }

    private fun ensureInitialized() {
        synchronized(initLock) {
            if (initialized) return
            NewPipe.init(HttpDownloader)
            initialized = true
        }
    }

    private fun fromInfo(url: String, info: StreamInfo): MediaInfo? {
        val muxed = info.videoStreams.orEmpty().filter { it.isUrl }
        val videoOnly = info.videoOnlyStreams.orEmpty().filter { it.isUrl }
        val audio = info.audioStreams.orEmpty().filter { it.isUrl }

        val m4a = audio.filter { suffixOf(it) == "m4a" }
        val audioPool = if (m4a.isNotEmpty()) m4a else audio
        val bestAudio = audioPool.maxByOrNull { it.averageBitrate }
        val audioBytes = bestAudio?.let { sizeOf(it) } ?: 0L

        val videoOptions = mutableListOf<Pick>()
        val heights = sortedSetOf<Int>(compareByDescending { it })
        videoOnly.mapNotNullTo(heights) { heightOf(it)?.takeIf { h -> h > 0 } }
        if (heights.isEmpty()) {
            muxed.mapNotNullTo(heights) { heightOf(it)?.takeIf { h -> h > 0 } }
        }

        if (heights.isEmpty()) {
            val single = (muxed + videoOnly).maxByOrNull { videoRank(it) }
            if (single != null) {
                videoOptions.add(
                    Pick(
                        YtDlp.VIDEO,
                        "الأفضل",
                        suffixOf(single),
                        sizeOf(single),
                        single.itag.toString()
                    )
                )
            }
        } else {
            for (height in heights.take(MAX_VIDEO_QUALITIES)) {
                val mp4AtHeight = videoOnly
                    .filter { heightOf(it) == height && suffixOf(it) == "mp4" }
                    .maxByOrNull { it.bitrate }
                val anyAtHeight = videoOnly
                    .filter { heightOf(it) == height }
                    .maxByOrNull { it.bitrate }
                val muxedAtHeight = muxed
                    .filter { heightOf(it) == height }
                    .maxByOrNull { it.bitrate }

                val picture = mp4AtHeight ?: anyAtHeight
                val source = picture ?: muxedAtHeight ?: continue
                val bytes = if (picture != null) sizeOf(picture) + audioBytes else sizeOf(source)
                val ext = suffixOf(source)
                val selector = if (picture != null && bestAudio != null) {
                    "${picture.itag}+${bestAudio.itag}"
                } else {
                    source.itag.toString()
                }
                videoOptions.add(
                    Pick(YtDlp.VIDEO, "${height}p", "$ext · ${height}p", bytes, selector)
                )
            }
        }

        val audioOptions = mutableListOf<Pick>()
        val seenLabels = mutableSetOf<String>()
        audioPool.sortedByDescending { it.averageBitrate }.forEach { stream ->
            if (audioOptions.size >= MAX_AUDIO_QUALITIES) return@forEach
            val ext = suffixOf(stream)
            val abr = stream.averageBitrate
            val label = if (abr > 0) "$abr kbps" else ext
            if (!seenLabels.add(label)) return@forEach
            audioOptions.add(
                Pick(
                    YtDlp.AUDIO,
                    label,
                    if (abr > 0) "$ext · $abr kbps" else ext,
                    // The row produces an MP3, so show the size of the MP3 that will be written.
                    if (info.duration > 0) info.duration.toLong() * 24_000L else sizeOf(stream),
                    stream.itag.toString()
                )
            )
        }

        if (videoOptions.isEmpty() && audioOptions.isEmpty()) return null

        return MediaInfo(
            url,
            info.name?.takeIf { it.isNotBlank() } ?: "video",
            info.duration.toInt(),
            info.thumbnails?.maxByOrNull { it.height }?.url,
            info.uploaderName,
            videoOptions,
            audioOptions
        )
    }

    private fun suffixOf(stream: VideoStream): String =
        stream.format?.suffix ?: "mp4"

    private fun suffixOf(stream: AudioStream): String =
        stream.format?.suffix ?: "m4a"

    private fun heightOf(stream: VideoStream): Int? {
        val height = stream.height
        if (height > 0) return height
        return stream.resolution?.trimEnd('p', 'P')?.toIntOrNull()
    }

    private fun sizeOf(stream: VideoStream): Long = contentLength(stream)

    private fun sizeOf(stream: AudioStream): Long = contentLength(stream)

    private fun contentLength(stream: VideoStream): Long =
        runCatching { stream.itagItem?.contentLength ?: 0L }.getOrDefault(0L).coerceAtLeast(0L)

    private fun contentLength(stream: AudioStream): Long =
        runCatching { stream.itagItem?.contentLength ?: 0L }.getOrDefault(0L).coerceAtLeast(0L)

    private fun videoRank(stream: VideoStream): Int =
        (heightOf(stream) ?: 0) * 1000 + stream.bitrate

    private fun hostOf(url: String): String? {
        val host = try {
            URI(url).host
        } catch (_: Exception) {
            null
        } ?: return null
        return host.lowercase(Locale.ROOT).removePrefix("www.")
    }

    /**
     * The network side NewPipe Extractor asks for pages through. It only needs to be a plain GET
     * with a browser user agent; YouTube's consent wall is skipped with the same cookie NewPipe
     * itself sends.
     */
    private object HttpDownloader : Downloader() {
        override fun execute(request: Request): Response {
            val connection = URL(request.url()).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15000
                connection.readTimeout = 20000
                connection.instanceFollowRedirects = true
                connection.requestMethod = request.httpMethod()
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                connection.setRequestProperty("Cookie", "SOCS=CAI")
                for ((name, values) in request.headers()) {
                    if (name.equals("User-Agent", ignoreCase = true)) continue
                    connection.setRequestProperty(name, values.joinToString(","))
                }
                val payload = request.dataToSend()
                if (payload != null && payload.isNotEmpty()) {
                    connection.doOutput = true
                    connection.outputStream.use { it.write(payload) }
                }
                val code = connection.responseCode
                val stream = if (code >= 400) connection.errorStream else connection.inputStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val headers = HashMap<String, List<String>>()
                for ((name, values) in connection.headerFields) {
                    if (name != null) headers[name] = values ?: emptyList()
                }
                return Response(
                    code,
                    connection.responseMessage.orEmpty(),
                    headers,
                    body,
                    connection.url.toString()
                )
            } finally {
                connection.disconnect()
            }
        }
    }
}
