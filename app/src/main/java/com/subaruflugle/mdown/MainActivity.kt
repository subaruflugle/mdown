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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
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
    private lateinit var pasteButton: MaterialButton
    private lateinit var downloadsCount: TextView
    private lateinit var progressRow: View
    private lateinit var progressLabel: TextView
    private lateinit var progressPercent: TextView
    private lateinit var progressBar: ProgressBar

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var current: MediaInfo? = null
    private var lastError: String? = null
    private var analysisToken = 0L
    private var analysisJob: Job? = null
    private var requiredUpdateVersion: String? = null
    private var updateDialog: AlertDialog? = null
    private var updatePostponed = false
    private var analyzing = false
    private var lastDoneId: String? = null
    private var firstRender = true
    private val storeListener: () -> Unit = { runOnUiThread { renderDownloads() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()
        askForNotifications()
        renderDownloads()
        checkForUpdate()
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
        DownloadService.resumePending(this)
    }

    override fun onResume() {
        super.onResume()
        requiredUpdateVersion?.let(::showRequiredUpdate)
    }

    override fun onStop() {
        DownloadStore.stopListening(storeListener)
        super.onStop()
    }

    override fun onDestroy() {
        analysisToken++
        analysisJob?.cancel()
        scope.cancel()
        super.onDestroy()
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
        pasteButton = findViewById(R.id.pasteButton)
        downloadsCount = findViewById(R.id.downloadsCount)
        progressRow = findViewById(R.id.progressRow)
        progressLabel = findViewById(R.id.progressLabel)
        progressPercent = findViewById(R.id.progressPercent)
        progressBar = findViewById(R.id.progressBar)

        pasteButton.setOnClickListener {
            val clipboard = getSystemService(android.content.ClipboardManager::class.java)
            val copied = clipboard?.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(this)
                ?.toString()
                ?.trim()
                .orEmpty()
            if (copied.isEmpty()) {
                toast(getString(R.string.err_url_empty))
                return@setOnClickListener
            }
            val link = extractUrl(copied)
            if (link.isNotEmpty()) urlInput.setText(link)
            analyze(if (link.isNotEmpty()) link else copied)
        }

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
        val token = ++analysisToken
        analysisJob?.cancel()
        current = null
        optionsCard.visibility = View.GONE
        analyzing = true
        showBusy()
        if (!SupportedPlatforms.accepts(url)) {
            analyzing = false
            hideProgress()
            lastError = getString(R.string.err_unsupported_platform)
            showStatus(lastError.orEmpty())
            downloadButton.isEnabled = true
            return
        }
        showStatus(getString(R.string.state_analyzing))
        downloadButton.isEnabled = false

        analysisJob = scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                try {
                    Result.success(waitAndAnalyze(url))
                } catch (t: Throwable) {
                    Result.failure<MediaInfo>(t)
                }
            }
            if (token != analysisToken || isFinishing || isDestroyed) return@launch
            analyzing = false
            renderDownloads()
            downloadButton.isEnabled = true
            outcome.onSuccess { showOptions(it) }
            outcome.onFailure { showError(it) }
        }
    }

    private fun copyWhatsappStatuses(treeUri: android.net.Uri) {
        statusText.text = getString(R.string.whatsapp_status_copying)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val selected = DocumentFile.fromTreeUri(this@MainActivity, treeUri)
                        ?: throw IllegalArgumentException("Invalid folder")
                    val statusFolder = if (selected.name.equals(".Statuses", ignoreCase = true)) {
                        selected
                    } else {
                        selected.findFile(".Statuses")
                            ?: throw IllegalArgumentException("Select .Statuses or WhatsApp Media")
                    }
                    val mediaFiles = statusFolder.listFiles().filter { file ->
                        file.isFile && (file.type?.startsWith("image/") == true ||
                            file.type?.startsWith("video/") == true)
                    }
                    var copied = 0
                    mediaFiles.forEach { file ->
                        val name = file.name ?: "whatsapp-status-${copied + 1}"
                        Storage.saveUriToDownloads(this@MainActivity, file.uri, name)
                        copied++
                    }
                    copied
                }
            }
            result.onSuccess { count ->
                val message = if (count == 0) getString(R.string.whatsapp_status_none)
                    else getString(R.string.whatsapp_status_saved, count)
                statusText.text = message
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            }.onFailure { error ->
                val message = if (error is IllegalArgumentException) {
                    getString(R.string.whatsapp_status_wrong_folder)
                } else {
                    getString(R.string.whatsapp_status_error)
                }
                statusText.text = message
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private suspend fun waitAndAnalyze(url: String): MediaInfo {
        // A YouTube link is read here, in the app's own process, so the sheet does not wait for
        // the Python engine to start. The engine is only started when a download needs it.
        YouTubeFast.analyze(url)?.let { return it }
        App.ensureEngineInitialized(this@MainActivity)
        var waited = 0
        while (!App.ready && App.initError == null && waited < 60_000) {
            delay(200)
            waited += 200
        }
        App.initError?.let { throw IllegalStateException(it) }
        if (!App.ready) throw IllegalStateException("محرك التنزيل لم يصبح جاهزًا خلال دقيقة")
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
            if (bitmap != null && current?.thumbnail == url) thumbImage.setImageBitmap(bitmap)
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
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.err_generic)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun checkForUpdate() {
        scope.launch {
            val latest = withContext(Dispatchers.IO) {
                runCatching {
                    val connection = URL("https://api.github.com/repos/subaruflugle/mdown/releases/latest")
                        .openConnection() as HttpURLConnection
                    try {
                        connection.connectTimeout = 5_000
                        connection.readTimeout = 5_000
                        connection.setRequestProperty("Accept", "application/vnd.github+json")
                        val body = connection.inputStream.bufferedReader().use { it.readText() }
                        JSONObject(body).optString("tag_name").removePrefix("v").trim()
                    } finally {
                        connection.disconnect()
                    }
                }.getOrNull()
            }
            if (isFinishing || isDestroyed || latest.isNullOrBlank()) return@launch
            if (isNewerVersion(latest, BuildConfig.VERSION_NAME)) {
                requiredUpdateVersion = latest
                showRequiredUpdate(latest)
            }
        }
    }

    private fun isNewerVersion(latest: String, installed: String): Boolean {
        fun parts(value: String): List<Int> {
            val clean = value.removePrefix("v").substringBefore('-').substringBefore('+')
            return clean.split('.').map { it.toIntOrNull() ?: 0 }
        }
        val remote = parts(latest)
        val local = parts(installed)
        for (index in 0 until maxOf(remote.size, local.size)) {
            val a = remote.getOrElse(index) { 0 }
            val b = local.getOrElse(index) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    private fun showRequiredUpdate(version: String) {
        if (isFinishing || isDestroyed || updatePostponed || updateDialog?.isShowing == true) return
        updateDialog = MaterialAlertDialogBuilder(this)
            .setIcon(R.mipmap.ic_launcher)
            .setTitle(R.string.update_required_title)
            .setMessage(getString(R.string.update_required_message) + "\n\n" + version)
            .setPositiveButton(R.string.update_now) { _, _ ->
                startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://github.com/subaruflugle/mdown/releases/latest")
                    )
                )
            }
            .setNegativeButton(R.string.update_later) { _, _ -> updatePostponed = true }
            .create()
            .also { dialog ->
                // Dismissing the screen (later, back, or tapping outside) lets him keep using the
                // app; the reminder comes back the next time he opens it.
                dialog.setOnDismissListener { updatePostponed = true }
                dialog.show()
            }
    }

    private fun choose(options: List<Pick>, title: String, info: MediaInfo) {
        if (SupportedPlatforms.autoSelectBestQuality(info.url)) {
            options.firstOrNull()?.let { startDownload(info, it) }
            return
        }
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
        downloadsCount.text = if (items.isEmpty()) {
            getString(R.string.downloads_count_zero)
        } else {
            getString(R.string.downloads_count, items.size)
        }
        val active = items.firstOrNull {
            it.status == DownloadStatus.QUEUED ||
                it.status == DownloadStatus.DOWNLOADING ||
                it.status == DownloadStatus.PROCESSING
        }
        if (active != null) {
            showProgressFor(active)
        } else if (!analyzing) {
            hideProgress()
        }
        val finished = items.firstOrNull { it.status == DownloadStatus.DONE }
        if (firstRender) {
            lastDoneId = finished?.id
            firstRender = false
        } else if (finished != null && finished.id != lastDoneId) {
            lastDoneId = finished.id
            toast(getString(R.string.toast_success))
        }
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

    private fun showBusy() {
        progressRow.visibility = View.VISIBLE
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        progressLabel.text = getString(R.string.state_processing_link)
        progressPercent.text = "…"
    }

    private fun showProgressFor(item: DownloadItem) {
        progressRow.visibility = View.VISIBLE
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = false
        progressBar.progress = item.progress
        progressLabel.text = describe(item)
        progressPercent.text = item.progress.toString() + "%"
    }

    private fun hideProgress() {
        progressRow.visibility = View.GONE
        progressBar.visibility = View.GONE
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
