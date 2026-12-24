package com.subaruflugle.mdown

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject

/** One of the two things the user can get: the video file or the audio file, as served. */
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
    val video: Pick?,
    val audio: Pick?
)

/**
 * Thin wrapper over the bundled yt-dlp. It reads a link's streams and their sizes, then downloads
 * the original stream untouched: no re-encode, no quality choice. Video is MP4 with sound, audio is
 * M4A, wherever the platform serves them.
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

        val mp4Video = videoOnly.filter { it.optString("ext") == "mp4" }
        val mp4Audio = audioOnly.filter { it.optString("ext") == "m4a" }
        val mp4Combined = combined.filter { it.optString("ext") == "mp4" }

        // Audio: the platform's own M4A stream when there is one.
        val audioSource = mp4Audio.maxByOrNull { audioRank(it) }
            ?: audioOnly.maxByOrNull { audioRank(it) }
        val audio: Pick? = audioSource?.let {
            val ext = it.optString("ext", "m4a")
            Pick(
                AUDIO,
                "صوت",
                if (ext == "m4a") "m4a" else ext,
                sizeOf(it, duration),
                "ba[ext=m4a]/ba/b"
            )
        }
        val audioBytes = audioSource?.let { sizeOf(it, duration) } ?: 0L

        // Video: the best MP4 picture, with its own audio track when the platform splits them.
        var video: Pick? = null
        val bestMp4Video = mp4Video.maxByOrNull { videoRank(it) }
        if (bestMp4Video != null) {
            val height = bestMp4Video.optInt("height", 0)
            video = Pick(
                VIDEO,
                "فيديو",
                if (height > 0) "mp4 · ${height}p" else "mp4",
                sizeOf(bestMp4Video, duration) + audioBytes,
                "bv*[ext=mp4]+ba[ext=m4a]/bv*[ext=mp4]+ba/b[ext=m4a]"
            )
        } else {
            val progressive = mp4Combined.maxByOrNull { videoRank(it) }
            if (progressive != null) {
                val height = progressive.optInt("height", 0)
                video = Pick(
                    VIDEO,
                    "فيديو",
                    if (height > 0) "mp4 · ${height}p" else "mp4",
                    sizeOf(progressive, duration),
                    "b[ext=mp4]"
                )
            } else {
                // No MP4 anywhere: take the original file the platform serves rather than convert it.
                val fallback = (combined + videoOnly).maxByOrNull { videoRank(it) }
                if (fallback != null) {
                    val ext = fallback.optString("ext", "mp4")
                    val height = fallback.optInt("height", 0)
                    video = Pick(
                        VIDEO,
                        "فيديو",
                        if (height > 0) "$ext · ${height}p" else ext,
                        sizeOf(fallback, duration) + if (videoOnly.contains(fallback)) audioBytes else 0L,
                        "bv*+ba/b"
                    )
                }
            }
        }

        return MediaInfo(url, title, duration, thumbnail, uploader, video, audio)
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
        if (pick.kind == AUDIO) {
            phases = 1
        } else {
            // Streams are copied, never re-encoded: ffmpeg only puts picture and sound in one MP4.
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
            if (line.contains("[Merger]")) {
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
