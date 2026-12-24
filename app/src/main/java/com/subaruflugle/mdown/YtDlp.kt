package com.subaruflugle.mdown

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject

/** One choice the user can pick: a video quality, or an audio format. */
data class Pick(
    val kind: String,
    val label: String,
    val detail: String,
    val sizeBytes: Long,
    val formatSelector: String,
    val audioFormat: String?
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
 * Thin wrapper over the bundled yt-dlp: read a link's qualities and sizes, then download the
 * one the user picked. Video always ends up as MP4, audio as MP3 or M4A. No server involved.
 */
object YtDlp {

    const val VIDEO = "video"
    const val AUDIO = "audio"
    private const val MAX_QUALITIES = 6

    fun analyze(url: String): MediaInfo {
        val request = YoutubeDLRequest(url)
        request.addOption("--dump-single-json")
        request.addOption("--no-playlist")
        request.addOption("--playlist-items", "1")
        request.addOption("--no-warnings")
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

        val bestAudio = audioOnly.maxByOrNull { audioRank(it) }
        val audioBytes = bestAudio?.let { sizeOf(it, duration) } ?: 0L

        val videoOptions = mutableListOf<Pick>()
        val heights = sortedSetOf<Int>(compareByDescending { it })
        videoOnly.mapNotNullTo(heights) { it.optInt("height", 0).takeIf { h -> h > 0 } }
        if (heights.isEmpty()) {
            combined.mapNotNullTo(heights) { it.optInt("height", 0).takeIf { h -> h > 0 } }
        }

        if (heights.isEmpty()) {
            val single = combined.maxByOrNull { videoRank(it) } ?: videoOnly.maxByOrNull { videoRank(it) }
            if (single != null) {
                videoOptions.add(
                    Pick(
                        VIDEO, "الأفضل", "mp4", sizeOf(single, duration),
                        "bv*+ba/b", null
                    )
                )
            }
        } else {
            for (height in heights.take(MAX_QUALITIES)) {
                val videoAtHeight = videoOnly.filter { it.optInt("height", 0) == height }
                    .maxByOrNull { videoRank(it) }
                val combinedAtHeight = combined.filter { it.optInt("height", 0) == height }
                    .maxByOrNull { videoRank(it) }
                val bytes = when {
                    videoAtHeight != null -> sizeOf(videoAtHeight, duration) + audioBytes
                    combinedAtHeight != null -> sizeOf(combinedAtHeight, duration)
                    else -> 0L
                }
                videoOptions.add(
                    Pick(
                        VIDEO, "${height}p", "mp4 · ${height}p", bytes,
                        "bv*[height<=$height]+ba/b[height<=$height]", null
                    )
                )
            }
        }

        val audioOptions = mutableListOf<Pick>()
        if (bestAudio != null || combined.isNotEmpty()) {
            val m4aBytes = if (bestAudio != null && bestAudio.optString("ext") == "m4a") {
                audioBytes
            } else if (duration > 0) {
                duration * 128_000L / 8L
            } else {
                0L
            }
            val mp3Bytes = if (duration > 0) duration * 256_000L / 8L else 0L
            audioOptions.add(
                Pick(AUDIO, "M4A", "m4a · أعلى جودة", m4aBytes, "ba[ext=m4a]/ba/b", "m4a")
            )
            audioOptions.add(
                Pick(AUDIO, "MP3", "mp3 · 256 kbps", mp3Bytes, "ba/b", "mp3")
            )
        }

        return MediaInfo(
            url, title, duration, thumbnail, uploader,
            videoOptions, audioOptions
        )
    }

    /** Runs yt-dlp for real, reporting progress as a percentage of the whole download. */
    fun download(
        url: String,
        pick: Pick,
        outputDir: java.io.File,
        processId: String,
        onProgress: (percent: Int, status: DownloadStatus) -> Unit
    ): java.io.File {
        val request = YoutubeDLRequest(url)
        request.addOption("--no-playlist")
        request.addOption("--playlist-items", "1")
        request.addOption("--no-warnings")
        request.addOption("--no-mtime")
        request.addOption("-o", java.io.File(outputDir, "%(title).90s.%(ext)s").absolutePath)
        request.addOption("-f", pick.formatSelector)

        val phases: Int
        if (pick.audioFormat != null) {
            request.addOption("-x")
            request.addOption("--audio-format", pick.audioFormat)
            request.addOption("--audio-quality", "0")
            phases = 1
        } else {
            request.addOption("--merge-output-format", "mp4")
            request.addOption("-S", "codec:h264,ext:mp4:m4a")
            phases = 2
        }

        var phase = 0
        var lastReported = -1

        YoutubeDL.getInstance().execute(request, processId) { progress, _, line ->
            if (line.contains("Destination:")) {
                phase = (phase + 1).coerceAtMost(phases)
                lastReported = -1
            }
            if (line.contains("[Merger]") || line.contains("[ExtractAudio]")) {
                onProgress(99, DownloadStatus.PROCESSING)
                return@execute
            }
            val within = progress.coerceIn(0f, 100f)
            val overall = (((phase.coerceAtLeast(1) - 1) * 100f) + within) / phases
            val percent = overall.toInt().coerceIn(0, 99)
            if (percent != lastReported) {
                lastReported = percent
                onProgress(percent, DownloadStatus.DOWNLOADING)
            }
        }

        val files = outputDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?: emptyList()
        return files.maxByOrNull { it.length() }
            ?: throw IllegalStateException("Downloaded file not found")
    }

    fun cancel(processId: String) {
        try {
            YoutubeDL.getInstance().destroyProcessById(processId)
        } catch (ignored: Throwable) {
        }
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
