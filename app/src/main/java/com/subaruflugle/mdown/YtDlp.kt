package com.subaruflugle.mdown

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject

/** One download choice: video or audio, with the size we expect to write. */
data class Pick(val kind: String, val sizeBytes: Long, val detail: String)

data class MediaInfo(
    val url: String,
    val title: String,
    val durationSec: Int,
    val thumbnail: String?,
    val uploader: String?,
    val video: Pick?,
    val audio: Pick?
)

/**
 * Thin wrapper over the bundled yt-dlp: read a link's formats and sizes, then download one of
 * them at the quality the site serves. Everything runs on the phone, no server involved.
 */
object YtDlp {

    const val VIDEO = "video"
    const val AUDIO = "audio"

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
        var bestVideoOnly: JSONObject? = null
        var bestAudioOnly: JSONObject? = null
        var bestCombined: JSONObject? = null

        for (i in 0 until formats.length()) {
            val format = formats.optJSONObject(i) ?: continue
            val hasVideo = codecPresent(format.optString("vcodec", "none"))
            val hasAudio = codecPresent(format.optString("acodec", "none"))
            when {
                hasVideo && !hasAudio -> if (betterVideo(format, bestVideoOnly)) bestVideoOnly = format
                hasAudio && !hasVideo -> if (betterAudio(format, bestAudioOnly)) bestAudioOnly = format
                hasVideo && hasAudio -> if (betterVideo(format, bestCombined)) bestCombined = format
            }
        }

        // Some sites return a single direct file and no format list.
        if (bestCombined == null && bestVideoOnly == null && bestAudioOnly == null && root.has("url")) {
            bestCombined = root
        }

        val video: Pick? = when {
            bestVideoOnly != null -> {
                val videoBytes = sizeOf(bestVideoOnly, duration)
                val audioBytes = bestAudioOnly?.let { sizeOf(it, duration) } ?: 0L
                val total = if (videoBytes > 0) videoBytes + audioBytes else 0L
                val height = bestVideoOnly.optInt("height", 0)
                val ext = bestVideoOnly.optString("ext", "mp4")
                Pick(VIDEO, total, buildVideoDetail(height, ext))
            }
            bestCombined != null -> {
                val height = bestCombined.optInt("height", 0)
                val ext = bestCombined.optString("ext", "mp4")
                Pick(VIDEO, sizeOf(bestCombined, duration), buildVideoDetail(height, ext))
            }
            else -> null
        }

        val audio: Pick? = bestAudioOnly?.let {
            val ext = it.optString("ext", "m4a")
            val abr = it.optInt("abr", 0)
            Pick(AUDIO, sizeOf(it, duration), buildAudioDetail(ext, abr))
        }

        return MediaInfo(url, title, duration, thumbnail, uploader, video, audio)
    }

    /** Runs yt-dlp for real, reporting progress as a percentage of the whole download. */
    fun download(
        url: String,
        kind: String,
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

        val phases: Int
        if (kind == AUDIO) {
            request.addOption("-f", "ba/b")
            request.addOption("-x")
            request.addOption("--audio-format", "best")
            phases = 1
        } else {
            request.addOption("-f", "bv*+ba/b")
            request.addOption("--merge-output-format", "mp4")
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

    private fun betterVideo(candidate: JSONObject, current: JSONObject?): Boolean {
        if (current == null) return true
        val a = candidate.optInt("height", 0) * 1000 + candidate.optDouble("tbr", 0.0).toInt()
        val b = current.optInt("height", 0) * 1000 + current.optDouble("tbr", 0.0).toInt()
        return a > b
    }

    private fun betterAudio(candidate: JSONObject, current: JSONObject?): Boolean {
        if (current == null) return true
        val a = candidate.optDouble("abr", 0.0) * 10 + candidate.optDouble("tbr", 0.0)
        val b = current.optDouble("abr", 0.0) * 10 + current.optDouble("tbr", 0.0)
        return a > b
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

    private fun buildVideoDetail(height: Int, ext: String): String {
        val quality = if (height > 0) "${height}p" else ext.uppercase()
        return if (height > 0) "$quality · $ext" else ext
    }

    private fun buildAudioDetail(ext: String, abr: Int): String {
        return if (abr > 0) "$ext · $abr kbps" else ext
    }
}
