package com.subaruflugle.mdown

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject

/** One choice the user can pick: a video quality, or an audio bitrate. */
data class Pick(
    val kind: String,
    val label: String,
    val detail: String,
    val sizeBytes: Long,
    val formatSelector: String
)

data class MediaInfo(
    val url: String,
    val title: String,
    val durationSec: Int,
    val thumbnail: String?,
    val uploader: String?,
    val videoOptions: List<Pick>,
    val audioOptions: List<Pick>
) {
    val video: Pick? get() = videoOptions.firstOrNull()
    val audio: Pick? get() = audioOptions.firstOrNull()
}

/**
 * Thin wrapper over the bundled yt-dlp. It reads the link's own streams and their sizes before
 * anything downloads, then fetches exactly the streams the user picked: the picture and sound are
 * copied as served, never re-encoded. ffmpeg is only used to put HD picture and its own audio in
 * one MP4 when the platform serves them separately.
 */
object YtDlp {

    const val VIDEO = "video"
    const val AUDIO = "audio"
    private const val MAX_VIDEO_QUALITIES = 6
    private const val MAX_AUDIO_QUALITIES = 4
    private const val ANALYSIS_TTL_MS = 10 * 60 * 1000L

    /** yt-dlp keeps its player and extractor cache here, which makes a second read much faster. */
    var cacheDir: java.io.File? = null

    /** The ffmpeg shipped with the app, so yt-dlp can merge a picture and its sound. */
    var ffmpegLocation: String? = null

    /** The last few link readings, so the same link is not extracted twice in a row. */
    private val recent = object : LinkedHashMap<String, Pair<Long, MediaInfo>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, MediaInfo>>) =
            size > 12
    }

    private val percentPattern = Regex("""\[download]\s+(\d+(?:\.\d+)?)%""")
    private val sizePattern = Regex("""\[download]\s+(\d+(?:\.\d+)?)\s*([KMGTP]?i?B)\s+at\s""")
    private val totalPattern = Regex("""\bof\s+~?\s*(\d+(?:\.\d+)?)\s*([KMGTP]?i?B)""")
    private val fragPattern = Regex("""\(frag (\d+)/(\d+)\)""")

    fun analyze(url: String): MediaInfo {
        val cached = synchronized(recent) {
            recent[url]?.takeIf { System.currentTimeMillis() - it.first < ANALYSIS_TTL_MS }?.second
        }
        if (cached != null) return cached
        val info = readInfo(url)
        synchronized(recent) { recent[url] = System.currentTimeMillis() to info }
        return info
    }

    private fun readInfo(url: String): MediaInfo {
        val request = YoutubeDLRequest(url)
        request.addOption("--dump-single-json")
        request.addOption("--no-playlist")
        request.addOption("--playlist-items", "1")
        request.addOption("--no-warnings")
        cacheDir?.let { request.addOption("--cache-dir", it.absolutePath) }
        val response = YoutubeDL.getInstance().execute(request, null, null)

        var root = JSONObject(extractJson(response.out))
        val entries = root.optJSONArray("entries")
        if (entries != null && entries.length() > 0) {
            entries.optJSONObject(0)?.let { root = it }
        }

        val title = root.optString("title").ifBlank {
            root.optString("id").ifBlank { "video" }
        }
        val duration = root.optInt("duration", 0)
        val thumbnail = root.optString("thumbnail").ifBlank { null }
        val uploader = root.optString("uploader").ifBlank {
            root.optString("channel").ifBlank { null }
        }

        val formats = root.optJSONArray("formats") ?: JSONArray()
        val videoOnly = mutableListOf<JSONObject>()
        val audioOnly = mutableListOf<JSONObject>()
        val combined = mutableListOf<JSONObject>()

        for (i in 0 until formats.length()) {
            val format = formats.optJSONObject(i) ?: continue
            val hasVideo = codecPresent(format.optString("vcodec", "none"))
            val hasAudio = codecPresent(format.optString("acodec", "none"))
            when {
                hasVideo && !hasAudio -> videoOnly.add(format)
                hasAudio && !hasVideo -> audioOnly.add(format)
                hasVideo && hasAudio -> combined.add(format)
            }
        }
        if (videoOnly.isEmpty() && combined.isEmpty() && audioOnly.isEmpty() && root.has("url")) {
            combined.add(root)
        }

        // Audio first: the best sound is paired with every video quality.
        val m4aAudio = audioOnly.filter { it.optString("ext") == "m4a" }
        val audioPool = if (m4aAudio.isNotEmpty()) m4aAudio else audioOnly
        val bestAudio = audioPool.maxByOrNull { audioRank(it) }
        val audioBytes = bestAudio?.let { sizeOf(it, duration) } ?: 0L

        val videoOptions = mutableListOf<Pick>()
        val heights = sortedSetOf<Int>(compareByDescending { it })
        videoOnly.mapNotNullTo(heights) { it.optInt("height", 0).takeIf { h -> h > 0 } }
        if (heights.isEmpty()) {
            combined.mapNotNullTo(heights) { it.optInt("height", 0).takeIf { h -> h > 0 } }
        }

        if (heights.isEmpty()) {
            val single = (combined + videoOnly).maxByOrNull { videoRank(it) }
            if (single != null) {
                videoOptions.add(
                    Pick(
                        VIDEO, "الأفضل", "mp4", sizeOf(single, duration),
                        selectorFor(single, bestAudio)
                    )
                )
            }
        } else {
            for (height in heights.take(MAX_VIDEO_QUALITIES)) {
                val mp4AtHeight = videoOnly
                    .filter { it.optInt("height", 0) == height && it.optString("ext") == "mp4" }
                    .maxByOrNull { videoRank(it) }
                val anyAtHeight = videoOnly
                    .filter { it.optInt("height", 0) == height }
                    .maxByOrNull { videoRank(it) }
                val combinedAtHeight = combined
                    .filter { it.optInt("height", 0) == height }
                    .maxByOrNull { videoRank(it) }

                val picture = mp4AtHeight ?: anyAtHeight
                val bytes = when {
                    picture != null -> sizeOf(picture, duration) + audioBytes
                    combinedAtHeight != null -> sizeOf(combinedAtHeight, duration)
                    else -> 0L
                }
                val source = picture ?: combinedAtHeight ?: continue
                val ext = if (picture != null) "mp4" else source.optString("ext", "mp4")
                videoOptions.add(
                    Pick(
                        VIDEO,
                        "${height}p",
                        "$ext · ${height}p",
                        bytes,
                        selectorFor(source, if (picture != null) bestAudio else null)
                    )
                )
            }
        }

        val audioOptions = mutableListOf<Pick>()
        val seenLabels = mutableSetOf<String>()
        audioPool.sortedByDescending { audioRank(it) }.forEach { format ->
            if (audioOptions.size >= MAX_AUDIO_QUALITIES) return@forEach
            val ext = format.optString("ext", "m4a")
            val abr = format.optInt("abr", 0)
            val label = if (abr > 0) "$abr kbps" else ext
            if (!seenLabels.add(label)) return@forEach
            audioOptions.add(
                Pick(
                    AUDIO,
                    label,
                    if (abr > 0) "$ext · $abr kbps" else ext,
                    // The row produces an MP3, so its size is the MP3 that will be written,
                    // not the size of the stream it is converted from.
                    estimatedMp3Bytes(duration).takeIf { it > 0 } ?: sizeOf(format, duration),
                    format.optString("format_id")
                )
            )
        }

        return MediaInfo(url, title, duration, thumbnail, uploader, videoOptions, audioOptions)
    }

    /** Runs yt-dlp for real, reporting progress as a percentage of the whole download. */
    fun download(
        url: String,
        pick: Pick,
        outputDir: java.io.File,
        processId: String,
        onProgress: (percent: Int, status: DownloadStatus, doneBytes: Long, totalBytes: Long) -> Unit
    ): java.io.File {
        val filesBefore = outputDir.listFiles().orEmpty().associate {
            it.absolutePath to (it.length() to it.lastModified())
        }
        val request = YoutubeDLRequest(url)
        request.addOption("--no-playlist")
        request.addOption("--playlist-items", "1")
        request.addOption("--no-warnings")
        request.addOption("--no-mtime")
        request.addOption("--concurrent-fragments", "4")
        request.addOption("--progress")
        request.addOption("--newline")
        cacheDir?.let { request.addOption("--cache-dir", it.absolutePath) }
        ffmpegLocation?.let { request.addOption("--ffmpeg-location", it) }
        request.addOption("-o", java.io.File(outputDir, "%(title).90s.%(ext)s").absolutePath)
        request.addOption("-f", pick.formatSelector)
        if (pick.kind == AUDIO) {
            // The song row is an MP3: yt-dlp takes the link's own audio and converts it with the
            // ffmpeg shipped in the app.
            request.addOption("-x")
            request.addOption("--audio-format", "mp3")
            request.addOption("--audio-quality", "0")
        }

        val merging = pick.formatSelector.contains("+")
        if (pick.kind == VIDEO) {
            // Copies the streams into one MP4; nothing is re-encoded.
            request.addOption("--merge-output-format", "mp4")
        }

        var phase = 0
        val phases = if (merging) 2 else 1
        var lastReported = -1
        var lastErrorLine: String? = null
        var doneBytes = 0L
        var totalBytes = 0L
        var within = 0f

        try {
            // yt-dlp writes progress to stderr by default. The Android wrapper only sends stdout
            // to its progress callback unless error output is explicitly merged into stdout.
            // Its own percentage is a float that stays where it was whenever a line does not match
            // its pattern (no ETA yet, unknown size), so the numbers are read from the line here.
            YoutubeDL.getInstance().execute(request, processId, true) { _, _, line ->
                if (line.contains("ERROR:")) lastErrorLine = line.trim()
                if (line.contains("Destination:")) {
                    phase = (phase + 1).coerceAtMost(phases)
                    lastReported = -1
                }
                if (line.contains("[Merger]") || line.contains("[ExtractAudio]")) {
                    onProgress(99, DownloadStatus.PROCESSING, doneBytes, totalBytes)
                    return@execute
                }
                percentPattern.find(line)?.groupValues?.get(1)?.toFloatOrNull()?.let {
                    within = it.coerceIn(0f, 100f)
                }
                totalPattern.find(line)?.let { match ->
                    bytes(match.groupValues[1], match.groupValues[2])?.let { totalBytes = it }
                }
                sizePattern.find(line)?.let { match ->
                    bytes(match.groupValues[1], match.groupValues[2])?.let { doneBytes = it }
                }
                // A fragmented stream reports the percentage of the fragment it is on, not of the
                // whole file, and prints which fragment that is: that counter is the real progress.
                fragPattern.find(line)?.let { match ->
                    val index = match.groupValues[1].toIntOrNull() ?: 0
                    val count = match.groupValues[2].toIntOrNull() ?: 0
                    if (count > 0) {
                        within = ((index + within / 100f) / count * 100f).coerceIn(0f, 100f)
                    }
                }
                if (percentPattern.find(line) == null) {
                    // No percentage on this line: work it out from the bytes yt-dlp printed,
                    // against the size the link's own metadata reported.
                    val expected = if (totalBytes > 0) totalBytes else pick.sizeBytes
                    if (doneBytes > 0 && expected > 0) {
                        within = (doneBytes * 100.0 / expected).toFloat().coerceIn(0f, 100f)
                    }
                }
                val overall = (((phase.coerceAtLeast(1) - 1) * 100f) + within) / phases
                val percent = overall.toInt().coerceIn(0, 99)
                if (percent != lastReported) {
                    lastReported = percent
                    onProgress(percent, DownloadStatus.DOWNLOADING, doneBytes, totalBytes)
                }
            }
        } catch (t: Throwable) {
            if (t is YoutubeDL.CanceledException) throw t
            val message = lastErrorLine
            if (!message.isNullOrBlank()) throw IllegalStateException(message, t)
            throw t
        }

        val files = outputDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?: emptyList()
        val currentFiles = files.filter { file ->
            filesBefore[file.absolutePath] != (file.length() to file.lastModified())
        }
        return currentFiles.maxByOrNull { it.length() }
            ?: throw IllegalStateException("Downloaded file not found")
    }

    /** 192 kbps: what the MP3 for a link of this length will weigh, near enough for the row. */
    private fun estimatedMp3Bytes(durationSec: Int): Long =
        if (durationSec > 0) durationSec.toLong() * 24_000L else 0L

    private fun bytes(value: String, unit: String): Long? {
        val number = value.toDoubleOrNull() ?: return null
        val factor = when (unit.uppercase()) {
            "B" -> 1.0
            "KB" -> 1e3
            "MB" -> 1e6
            "GB" -> 1e9
            "TB" -> 1e12
            "KIB" -> 1024.0
            "MIB" -> 1024.0 * 1024
            "GIB" -> 1024.0 * 1024 * 1024
            "TIB" -> 1024.0 * 1024 * 1024 * 1024
            else -> return null
        }
        return (number * factor).toLong()
    }

    fun cancel(processId: String) {
        try {
            YoutubeDL.getInstance().destroyProcessById(processId)
        } catch (ignored: Throwable) {
        }
    }

    private fun selectorFor(video: JSONObject, audio: JSONObject?): String {
        val videoId = video.optString("format_id")
        val hasAudio = codecPresent(video.optString("acodec", "none"))
        if (hasAudio || audio == null) return videoId
        val audioId = audio.optString("format_id")
        return if (audioId.isEmpty()) videoId else "$videoId+$audioId"
    }

    private fun codecPresent(value: String?): Boolean {
        val codec = value?.trim().orEmpty()
        return codec.isNotEmpty() && codec != "none" && codec != "null"
    }

    private fun extractJson(raw: String): String {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) throw IllegalStateException(raw.trim().takeLast(400))
        return raw.substring(start, end + 1)
    }

    private fun videoRank(format: JSONObject): Int {
        return format.optInt("height", 0) * 1000 + format.optDouble("tbr", 0.0).toInt()
    }

    private fun audioRank(format: JSONObject): Double {
        return format.optDouble("abr", 0.0) * 10 + format.optDouble("tbr", 0.0)
    }

    private fun sizeOf(format: JSONObject, durationSec: Int): Long {
        val exact = format.optLong("filesize", 0L)
        if (exact > 0) return exact
        val approx = format.optLong("filesize_approx", 0L)
        if (approx > 0) return approx
        val tbr = format.optDouble("tbr", 0.0)
        if (tbr > 0 && durationSec > 0) return (tbr * 1000.0 / 8.0 * durationSec).toLong()
        val abr = format.optDouble("abr", 0.0)
        if (abr > 0 && durationSec > 0) return (abr * 1000.0 / 8.0 * durationSec).toLong()
        return 0L
    }
}
