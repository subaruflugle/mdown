package com.subaruflugle.mdown

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.Window
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Opens when a link is shared into MDOWN from another app: a small floating dialog that asks
 * video or music, with the size of each, then starts the download and closes.
 */
class ShareActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var info: MediaInfo? = null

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
        supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(R.layout.activity_share)
        window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.94f).toInt(),
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        )

        titleView = findViewById(R.id.shareTitle)
        statusView = findViewById(R.id.shareStatus)
        progressView = findViewById(R.id.shareProgress)
        optionsGroup = findViewById(R.id.shareOptions)
        videoOption = findViewById(R.id.shareVideo)
        audioOption = findViewById(R.id.shareAudio)
        videoSizeView = findViewById(R.id.shareVideoSize)
        audioSizeView = findViewById(R.id.shareAudioSize)
        cancelButton = findViewById(R.id.shareCancel)

        cancelButton.setOnClickListener { finish() }
        videoOption.setOnClickListener { chooseVideo() }
        audioOption.setOnClickListener { chooseAudio() }

        val shared = intent?.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        val url = MainActivity.extractUrl(shared)
        if (url.isEmpty()) {
            toast(getString(R.string.err_analyze))
            finish()
            return
        }
        analyze(url)
    }

    private fun analyze(url: String) {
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

    private fun chooseVideo() {
        val result = info ?: return
        Choosers.show(this, getString(R.string.choose_quality), result.videoOptions) { start(result, it) }
    }

    private fun chooseAudio() {
        val result = info ?: return
        Choosers.show(this, getString(R.string.choose_format), result.audioOptions) { start(result, it) }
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
        finish()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }
}
