package com.subaruflugle.mdown

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Opens when a link is shared into MDOWN from another app: a sheet at the bottom of the screen
 * asking video or song, with the size of each, then starts the download and closes.
 */
class ShareActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var info: MediaInfo? = null
    private var sheet: BottomSheetDialog? = null

    private lateinit var titleView: TextView
    private lateinit var statusView: TextView
    private lateinit var progressView: ProgressBar
    private lateinit var optionsGroup: LinearLayout
    private lateinit var videoOption: LinearLayout
    private lateinit var audioOption: LinearLayout
    private lateinit var videoSizeView: TextView
    private lateinit var audioSizeView: TextView
    private lateinit var cancelButton: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val dialog = BottomSheetDialog(this)
        val content = layoutInflater.inflate(R.layout.activity_share, null)
        dialog.setContentView(content)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener {
            sheet = null
            if (!isFinishing) finish()
        }
        sheet = dialog

        titleView = content.findViewById(R.id.shareTitle)
        statusView = content.findViewById(R.id.shareStatus)
        progressView = content.findViewById(R.id.shareProgress)
        optionsGroup = content.findViewById(R.id.shareOptions)
        videoOption = content.findViewById(R.id.shareVideo)
        audioOption = content.findViewById(R.id.shareAudio)
        videoSizeView = content.findViewById(R.id.shareVideoSize)
        audioSizeView = content.findViewById(R.id.shareAudioSize)
        cancelButton = content.findViewById(R.id.shareCancel)

        cancelButton.setOnClickListener { dialog.dismiss() }
        videoOption.setOnClickListener {
            info?.let { result ->
                choose(result, result.videoOptions, getString(R.string.choose_quality))
            }
        }
        audioOption.setOnClickListener {
            info?.let { result ->
                choose(result, result.audioOptions, getString(R.string.choose_format))
            }
        }

        // The two choices are on screen from the first moment; their sizes fill in when the link
        // has been read, so the sheet is never an empty bar waiting.
        optionsGroup.visibility = View.VISIBLE
        videoSizeView.text = "…"
        audioSizeView.text = "…"
        videoOption.isEnabled = false
        audioOption.isEnabled = false

        dialog.show()

        val shared = intent?.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        val url = MainActivity.extractUrl(shared)
        if (url.isEmpty()) {
            toast(getString(R.string.err_analyze))
            dialog.dismiss()
            return
        }
        analyze(url)
    }

    private fun analyze(url: String) {
        App.ensureEngineInitialized(this)
        if (!SupportedPlatforms.accepts(url)) {
            statusView.text = getString(R.string.err_unsupported_platform)
            progressView.visibility = View.GONE
            return
        }
        statusView.text = getString(R.string.share_waiting)
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                try {
                    var waited = 0
                    while (!App.ready && App.initError == null && waited < 60_000) {
                        delay(200)
                        waited += 200
                    }
                    App.initError?.let { throw IllegalStateException(it) }
                    Result.success(YtDlp.analyze(url))
                } catch (t: Throwable) {
                    Result.failure<MediaInfo>(t)
                }
            }
            outcome.onSuccess { show(it) }
            outcome.onFailure {
                statusView.text = getString(R.string.err_analyze)
                progressView.visibility = View.GONE
                optionsGroup.visibility = View.GONE
            }
        }
    }

    private fun show(result: MediaInfo) {
        info = result
        progressView.visibility = View.GONE
        titleView.text = result.title
        statusView.text = getString(R.string.share_question)
        videoSizeView.text = result.video?.let { labelFor(it) } ?: getString(R.string.opt_size_unknown)
        audioSizeView.text = result.audio?.let { labelFor(it) } ?: getString(R.string.opt_size_unknown)
        videoOption.isEnabled = result.video != null
        audioOption.isEnabled = result.audio != null
        videoOption.alpha = if (result.video != null) 1f else 0.4f
        audioOption.alpha = if (result.audio != null) 1f else 0.4f
        optionsGroup.visibility = View.VISIBLE
    }

    private fun labelFor(pick: Pick): String {
        val size = if (pick.sizeBytes > 0) MainActivity.formatBytes(pick.sizeBytes) else ""
        return if (size.isEmpty()) pick.label else pick.label + " · " + size
    }

    private fun start(result: MediaInfo, pick: Pick) {
        val item = DownloadItem(
            id = UUID.randomUUID().toString(),
            url = result.url,
            pick = pick,
            title = result.title
        )
        DownloadService.enqueue(this, item)
        toast(getString(R.string.status_queued))
        sheet?.dismiss()
        finish()
    }

    private fun choose(result: MediaInfo, options: List<Pick>, title: String) {
        if (SupportedPlatforms.autoSelectBestQuality(result.url)) {
            options.firstOrNull()?.let { start(result, it) }
            return
        }
        Choosers.show(this, title, options) { start(result, it) }
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }
}
