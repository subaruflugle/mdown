package com.subaruflugle.mdown

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private val selectWhatsappStatuses = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri -> uri?.let(::copyWhatsappStatuses) }

    private lateinit var urlInput: TextInputEditText
    private lateinit var downloadButton: MaterialButton
    private lateinit var statusText: TextView
    private lateinit var optionsCard: MaterialCardView
    private lateinit var mediaTitle: TextView
    private lateinit var mediaMeta: TextView
    private lateinit var thumbImage: ImageView
    private lateinit var videoSize: TextView
    private lateinit var audioSize: TextView
    private lateinit var optionVideo: View
    private lateinit var optionAudio: View
    private lateinit var downloadsContainer: LinearLayout
    private lateinit var downloadsEmpty: TextView

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var current: MediaInfo? = null
    private var lastError: String? = null
    private val storeListener: () -> Unit = { runOnUiThread { renderDownloads() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()
        askForNotifications()
        DownloadStore.listen(storeListener)
        renderDownloads()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.let { handleIntent(it) }
    }

    override fun onStart() {
        super.onStart()
        DownloadStore.listen(storeListener)
        renderDownloads()
    }

    override fun onStop() {
        DownloadStore.stopListening(storeListener)
        super.onStop()
    }

    private fun bindViews() {
        urlInput = findViewById(R.id.urlInput)
        downloadButton = findViewById(R.id.downloadButton)
        statusText = findViewById(R.id.statusText)
        optionsCard = findViewById(R.id.optionsCard)
        mediaTitle = findViewById(R.id.mediaTitle)
        mediaMeta = findViewById(R.id.mediaMeta)
        thumbImage = findViewById(R.id.thumbImage)
        videoSize = findViewById(R.id.videoSize)
        audioSize = findViewById(R.id.audioSize)
        optionVideo = findViewById(R.id.optionVideo)
        optionAudio = findViewById(R.id.optionAudio)
        downloadsContainer = findViewById(R.id.downloadsContainer)
        downloadsEmpty = findViewById(R.id.downloadsEmpty)

        downloadButton.setOnClickListener {
            val url = urlInput.text?.toString()?.trim().orEmpty()
            if (url.isEmpty()) {
                toast(getString(R.string.err_url_empty))
                return@setOnClickListener
            }
            analyze(url)
        }
        findViewById<MaterialButton>(R.id.whatsappStatusButton).setOnClickListener {
            selectWhatsappStatuses.launch(null)
        }

        optionVideo.setOnClickListener {
            current?.let { info -> choose(info.videoOptions, getString(R.string.choose_quality), info) }
        }
        optionAudio.setOnClickListener {
            current?.let { info -> choose(info.audioOptions, getString(R.string.choose_format), info) }
        }
        statusText.setOnLongClickListener { showLastError(); true }

        if (App.initError == null && !App.ready) showStatus(getString(R.string.state_preparing))
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            val url = extractUrl(shared)
            if (url.isNotEmpty()) {
                urlInput.setText(url)
                analyze(url)
            }
        }
    }

    private fun askForNotifications() {
        val wanted = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                wanted.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                wanted.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        if (wanted.isNotEmpty()) {
            requestPermissions(wanted.toTypedArray(), 1001)
        }
    }

    private fun analyze(url: String) {
        if (!SupportedPlatforms.accepts(url)) {
            lastError = getString(R.string.err_unsupported_platform)
            showStatus(lastError.orEmpty())
            return
        }
        current = null
        optionsCard.visibility = View.GONE
        showStatus(getString(R.string.state_analyzing))
        downloadButton.isEnabled = false

        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                try {
                    Result.success(waitAndAnalyze(url))
                } catch (t: Throwable) {
                    Result.failure<MediaInfo>(t)
                }
            }
            downloadButton.isEnabled = true
            outcome.onSuccess { showOptions(it) }
            outcome.onFailure { showError(it) }
        }
    }

    private fun copyWhatsappStatuses(treeUri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (ignored: SecurityException) {
        }
        val selected = DocumentFile.fromTreeUri(this, treeUri)
        val folder = selected?.let { chosen ->
            if (chosen.name.orEmpty().endsWith(".Statuses", ignoreCase = true)) chosen
            else chosen.listFiles().firstOrNull {
                it.isDirectory && it.name.orEmpty().endsWith(".Statuses", ignoreCase = true)
            }
        }
        if (folder == null) {
            toast(getString(R.string.whatsapp_status_wrong_folder))
            return
        }

        showStatus(getString(R.string.whatsapp_status_copying))
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val files = folder.listFiles().filter { doc ->
                        doc.isFile && isWhatsappStatusMedia(doc.name.orEmpty())
                    }
                    var saved = 0
                    files.forEach { doc ->
                        try {
                            Storage.saveUriToDownloads(
                                this@MainActivity,
                                doc.uri,
                                doc.name ?: "whatsapp-status",
                                doc.type
                            )
                            saved++
                        } catch (ignored: Exception) {
                        }
                    }
                    Result.success(saved)
                } catch (t: Throwable) {
                    Result.failure<Int>(t)
                }
            }
            result.onSuccess { count ->
                if (count == 0) {
                    showStatus(getString(R.string.whatsapp_status_none))
                } else {
                    showStatus(getString(R.string.whatsapp_status_saved, count))
                }
            }.onFailure {
                showStatus(getString(R.string.whatsapp_status_error))
            }
        }
    }

    private fun isWhatsappStatusMedia(name: String): Boolean {
        return name.substringAfterLast('.', "").lowercase() in setOf(
            "mp4", "mkv", "webm", "mov", "3gp", "jpg", "jpeg", "png", "webp", "gif",
            "m4a", "mp3", "opus", "ogg", "wav", "flac"
        )
    }

    private suspend fun waitAndAnalyze(url: String): MediaInfo {
        var waited = 0
        while (!App.ready && App.initError == null && waited < 60_000) {
            delay(200)
            waited += 200
        }
        App.initError?.let { throw IllegalStateException(it) }
        return YtDlp.analyze(url)
    }

    private fun showOptions(info: MediaInfo) {
        current = info
        mediaTitle.text = info.title
        mediaMeta.text = buildMeta(info)
        videoSize.text = info.video?.let { labelFor(it) } ?: getString(R.string.opt_size_unknown)
        audioSize.text = info.audio?.let { labelFor(it) } ?: getString(R.string.opt_size_unknown)
        optionVideo.isEnabled = info.video != null
        optionAudio.isEnabled = info.audio != null
        optionVideo.alpha = if (info.video != null) 1f else 0.4f
        optionAudio.alpha = if (info.audio != null) 1f else 0.4f
        optionsCard.visibility = View.VISIBLE
        showStatus(getString(R.string.state_ready))
        loadThumbnail(info.thumbnail)
    }

    private fun labelFor(pick: Pick): String {
        val size = if (pick.sizeBytes > 0) formatBytes(pick.sizeBytes) else getString(R.string.opt_size_unknown)
        return pick.label + " · " + size
    }

    private fun buildMeta(info: MediaInfo): String {
        val parts = mutableListOf<String>()
        info.uploader?.let { parts.add(it) }
        if (info.durationSec > 0) parts.add(formatDuration(info.durationSec))
        return parts.joinToString(" · ")
    }

    private fun loadThumbnail(url: String?) {
        thumbImage.setImageDrawable(null)
        if (url.isNullOrBlank()) return
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                try {
                    val connection = URL(url).openConnection() as HttpURLConnection
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 10_000
                    connection.instanceFollowRedirects = true
                    connection.inputStream.use { BitmapFactory.decodeStream(it) }
                } catch (t: Throwable) {
                    null
                }
            }
            if (bitmap != null) thumbImage.setImageBitmap(bitmap)
        }
    }

    private fun showError(t: Throwable) {
        lastError = (t.message ?: t.toString()).trim()
        val brief = lastError.orEmpty()
            .lineSequence()
            .map { it.trim() }
            .lastOrNull { it.isNotEmpty() && !it.startsWith("ERROR:") }
            ?: ""
        showStatus(if (brief.isEmpty()) getString(R.string.err_analyze) else brief.take(200))
        toast(getString(R.string.err_analyze))
    }

    private fun showLastError() {
        val text = lastError ?: return
        AlertDialog.Builder(this)
            .setTitle(R.string.err_generic)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun choose(options: List<Pick>, title: String, info: MediaInfo) {
        Choosers.show(this, title, options) { picked -> startDownload(info, picked) }
    }

    private fun startDownload(info: MediaInfo, pick: Pick) {
        val item = DownloadItem(
            id = UUID.randomUUID().toString(),
            url = info.url,
            pick = pick,
            title = info.title
        )
        DownloadService.enqueue(this, item)
        showStatus(getString(R.string.status_queued))
        renderDownloads()
    }

    private fun renderDownloads() {
        val items = DownloadStore.snapshot()
        downloadsContainer.removeAllViews()
        downloadsEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        items.forEach { item ->
            val row = layoutInflater.inflate(R.layout.item_download, downloadsContainer, false)
            val name = row.findViewById<TextView>(R.id.dlName)
            val status = row.findViewById<TextView>(R.id.dlStatus)
            val progress = row.findViewById<ProgressBar>(R.id.dlProgress)
            val action = row.findViewById<ImageButton>(R.id.dlAction)

            name.text = item.fileName ?: item.title
            status.text = describe(item)
            progress.progress = item.progress
            progress.visibility = if (item.status == DownloadStatus.DOWNLOADING ||
                item.status == DownloadStatus.PROCESSING ||
                item.status == DownloadStatus.QUEUED
            ) View.VISIBLE else View.GONE

            val cancellable = item.status == DownloadStatus.QUEUED ||
                item.status == DownloadStatus.DOWNLOADING ||
                item.status == DownloadStatus.PROCESSING
            action.visibility = if (cancellable) View.VISIBLE else View.GONE
            action.setOnClickListener { cancel(item) }

            downloadsContainer.addView(row)
        }
    }

    private fun describe(item: DownloadItem): String {
        return when (item.status) {
            DownloadStatus.QUEUED -> getString(R.string.status_queued)
            DownloadStatus.DOWNLOADING -> getString(R.string.status_downloading) + " " + item.progress + "%"
            DownloadStatus.PROCESSING -> getString(R.string.status_processing)
            DownloadStatus.DONE -> getString(R.string.status_done)
            DownloadStatus.CANCELED -> getString(R.string.status_canceled)
            DownloadStatus.FAILED -> getString(R.string.status_failed) + ": " +
                (item.message?.take(160) ?: "")
        }
    }

    private fun cancel(item: DownloadItem) {
        if (item.status == DownloadStatus.QUEUED) {
            DownloadStore.update(item.id) { it.status = DownloadStatus.CANCELED }
            return
        }
        val intent = Intent(this, DownloadService::class.java)
            .setAction(DownloadService.ACTION_CANCEL)
            .putExtra(DownloadService.EXTRA_ID, item.id)
        try {
            startService(intent)
        } catch (ignored: Throwable) {
        }
    }

    private fun showStatus(text: String) {
        statusText.text = text
        statusText.visibility = View.VISIBLE
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    companion object {
        fun extractUrl(text: String): String {
            val match = Regex("https?://\\S+").find(text)
            return match?.value?.trimEnd('.', ',', ')', ']') ?: ""
        }

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0) return ""
            val kb = bytes / 1024.0
            val mb = kb / 1024.0
            val gb = mb / 1024.0
            return when {
                gb >= 1.0 -> String.format("%.2f جيجا", gb)
                mb >= 1.0 -> String.format("%.1f ميجا", mb)
                else -> String.format("%.0f كيلو", kb)
            }
        }

        fun formatDuration(seconds: Int): String {
            val h = seconds / 3600
            val m = (seconds % 3600) / 60
            val s = seconds % 60
            return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
        }
    }
}
