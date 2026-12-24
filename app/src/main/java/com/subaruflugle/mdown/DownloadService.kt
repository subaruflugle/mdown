package com.subaruflugle.mdown

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Runs downloads one at a time in the foreground so they keep going when the app is left,
 * with a notification that shows the percentage and a progress bar.
 */
class DownloadService : Service() {

    companion object {
        private const val ACTION_START = "com.subaruflugle.mdown.action.START"
        const val ACTION_CANCEL = "com.subaruflugle.mdown.action.CANCEL"
        const val EXTRA_ID = "id"
        private const val PROGRESS_NOTIFICATION_ID = 4321
        private const val DONE_NOTIFICATION_ID = 4322

        fun enqueue(context: Context, item: DownloadItem) {
            DownloadStore.add(item)
            val intent = Intent(context, DownloadService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_ID, item.id)
            startSafely(context, intent)
        }

        fun resumePending(context: Context) {
            if (DownloadStore.activeCount() == 0) return
            val intent = Intent(context, DownloadService::class.java).setAction(ACTION_START)
            startSafely(context, intent)
        }

        /**
         * Android 12 and newer can refuse a foreground-service start (the app is not in a state
         * that allows one). That must not take the app down: the queue is persisted, so an item
         * that could not start now runs the next time the app is opened.
         */
        private fun startSafely(context: Context, intent: Intent) {
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (ignored: Throwable) {
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val progressLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val progressDetail = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var running = false
    private var lastNotifiedPercent = -1
    private var lastNotifiedAt = 0L
    @Volatile private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                val id = intent.getStringExtra(EXTRA_ID)
                if (id != null) {
                    YtDlp.cancel(processId(id))
                    DownloadStore.update(id) { it.status = DownloadStatus.CANCELED }
                }
            }
            else -> {
                startInForeground(buildWaitingNotification())
                synchronized(lock) {
                    if (!running) {
                        running = true
                        scope.launch { workLoop() }
                    }
                }
            }
        }
        // The queue is persisted by DownloadStore, so a sticky restart can safely resume it
        // even when Android recreates this service with a null intent.
        return START_STICKY
    }

    private fun processId(id: String) = "mdown-$id"

    private suspend fun workLoop() {
        while (true) {
            val item = DownloadStore.nextQueued() ?: break
            runItem(item)
        }
        synchronized(lock) {
            running = false
            if (DownloadStore.nextQueued() != null) {
                running = true
                scope.launch { workLoop() }
                return
            }
        }
        stopForegroundNow()
        stopSelf()
    }

    private suspend fun runItem(item: DownloadItem) {
        // On Android 9 and older the file is written straight into Download/MDOWN, so a finished
        // download is never copied a second time.
        val direct = directDownloadsDir()
        val tmp = direct ?: File(cacheDir, "dl/" + item.id).also {
            it.deleteRecursively()
            it.mkdirs()
        }

        progressDetail.remove(item.id)
        DownloadStore.update(item.id) {
            it.status = DownloadStatus.DOWNLOADING
            it.progress = 0
            it.message = null
        }
        showProgress(DownloadStore.get(item.id) ?: item)

        // yt-dlp does not print a usable percentage for every site: a TikTok link can come down
        // as one stream with no total and no "[download] 12.3%" line at all. The bytes the file
        // grows by are always true, so they drive the notification when the output says nothing.
        val baseline = snapshotSizes(tmp)
        val ticker = scope.launch {
            while (isActive) {
                delay(700)
                val done = withContext(Dispatchers.IO) { growthSince(baseline, tmp) }
                if (done <= 0) continue
                val expected = item.pick.sizeBytes
                val percent = if (expected > 0) {
                    ((done * 100) / expected).toInt().coerceIn(0, 99)
                } else {
                    0
                }
                progressDetail[item.id] = describeBytes(done, expected)
                if (percent > 0) {
                    DownloadStore.updateProgress(item.id, percent, DownloadStatus.DOWNLOADING)
                }
                DownloadStore.get(item.id)?.let { showProgress(it) }
            }
        }

        try {
            App.ensureEngineInitialized(this@DownloadService)
            var waited = 0
            while (!App.ready && App.initError == null && waited < 120_000) {
                delay(200)
                waited += 200
            }
            App.initError?.let { throw IllegalStateException(it) }
            if (!App.ready) throw IllegalStateException("محرك التنزيل لم يصبح جاهزًا خلال دقيقتين")
            val file = withContext(Dispatchers.IO) {
                YtDlp.download(item.url, item.pick, tmp, processId(item.id)) { percent, status, done, total ->
                    DownloadStore.updateProgress(item.id, percent, status)
                    if (done > 0) progressDetail[item.id] = describeBytes(done, total)
                    DownloadStore.get(item.id)?.let { showProgress(it) }
                }
            }

            val displayName = Storage.sanitize(file.name)
            val saved = withContext(Dispatchers.IO) {
                if (direct != null && file.parentFile?.absolutePath == direct.absolutePath) {
                    Storage.registerExisting(this@DownloadService, file)
                } else {
                    Storage.saveToDownloads(this@DownloadService, file, displayName)
                }
            }

            DownloadStore.update(item.id) {
                it.status = DownloadStatus.DONE
                it.progress = 100
                it.fileName = saved.name
            }
            showDone(item, saved)
            if (tmp != direct) tmp.deleteRecursively()
        } catch (canceled: YoutubeDL.CanceledException) {
            DownloadStore.update(item.id) { it.status = DownloadStatus.CANCELED }
            if (tmp != direct) tmp.deleteRecursively()
        } catch (t: Throwable) {
            val reason = (t.message ?: t.toString()).trim()
            DownloadStore.update(item.id) {
                it.status = DownloadStatus.FAILED
                it.message = reason.take(600)
            }
            showFailed(item)
            if (tmp != direct) tmp.deleteRecursively()
        } finally {
            ticker.cancel()
        }
    }

    private fun snapshotSizes(dir: File): Map<String, Long> =
        dir.listFiles().orEmpty().associate { it.absolutePath to it.length() }

    private fun growthSince(baseline: Map<String, Long>, dir: File): Long {
        var total = 0L
        dir.listFiles().orEmpty().forEach { file ->
            val before = baseline[file.absolutePath] ?: 0L
            total += (file.length() - before).coerceAtLeast(0L)
        }
        return total
    }

    private fun directDownloadsDir(): File? {
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.P) return null
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "MDOWN"
        )
        return if (dir.exists() || dir.mkdirs()) dir else null
    }

    private fun startInForeground(notification: Notification) {
        if (foreground) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                PROGRESS_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(PROGRESS_NOTIFICATION_ID, notification)
        }
        foreground = true
    }

    private fun stopForegroundNow() {
        if (!foreground) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        foreground = false
    }

    /**
     * The percentage is pushed to the notification as it moves: at most once a second unless the
     * number changed. The foreground notification is refreshed through startForeground, which is
     * the update path phones honour even when they ignore a plain notify() on an ongoing one.
     */
    private fun showProgress(item: DownloadItem) {
        if (!foreground) return
        val now = System.currentTimeMillis()
        synchronized(progressLock) {
            if (item.progress == lastNotifiedPercent && now - lastNotifiedAt < 1000) return
            lastNotifiedPercent = item.progress
            lastNotifiedAt = now
        }
        val notification = buildProgressNotification(item)
        mainHandler.post {
            if (!foreground) return@post
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        PROGRESS_NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                } else {
                    startForeground(PROGRESS_NOTIFICATION_ID, notification)
                }
            } catch (t: Throwable) {
                runCatching {
                    getSystemService(NotificationManager::class.java)
                        .notify(PROGRESS_NOTIFICATION_ID, notification)
                }
            }
        }
    }

    private fun describeBytes(done: Long, total: Long): String {
        val doneText = MainActivity.formatBytes(done)
        return if (total > done) "$doneText / ${MainActivity.formatBytes(total)}" else doneText
    }

    private fun buildProgressNotification(item: DownloadItem): Notification {
        val label = when (item.status) {
            DownloadStatus.PROCESSING -> getString(R.string.status_processing)
            else -> getString(R.string.notif_downloading)
        }
        val detail = progressDetail[item.id]
        val text = if (detail.isNullOrBlank()) "$label ${item.progress}%" else "$label ${item.progress}% · $detail"
        // Without a percentage to show, a bar sitting at zero is a lie; make it indeterminate.
        val indeterminate = item.progress <= 0 && !detail.isNullOrBlank()
        val builder = NotificationCompat.Builder(this, App.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(item.title)
            .setContentText(text)
            .setProgress(100, item.progress, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent())
            .addAction(
                0,
                getString(R.string.notif_cancel),
                cancelIntent(item.id)
            )
        return builder.build()
    }

    private fun buildWaitingNotification(): Notification {
        return NotificationCompat.Builder(this, App.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_downloading))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent())
            .build()
    }

    private fun showDone(item: DownloadItem, saved: SavedFile) {
        progressDetail.remove(item.id)
        val manager = getSystemService(NotificationManager::class.java)
        val builder = NotificationCompat.Builder(this, App.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(getString(R.string.notif_done))
            .setContentText(saved.name)
            .setStyle(NotificationCompat.BigTextStyle().bigText(saved.name))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openAppIntent())
        manager.notify(DONE_NOTIFICATION_ID, builder.build())
    }

    private fun showFailed(item: DownloadItem) {
        progressDetail.remove(item.id)
        val manager = getSystemService(NotificationManager::class.java)
        val reason = item.message?.lineSequence()
            ?.map { it.trim() }
            ?.lastOrNull { it.isNotEmpty() }
            ?.take(300)
            ?: item.title
        val builder = NotificationCompat.Builder(this, App.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(getString(R.string.notif_failed))
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openAppIntent())
        manager.notify(DONE_NOTIFICATION_ID, builder.build())
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(this, 0, intent, pendingFlags())
    }

    private fun cancelIntent(id: String): PendingIntent {
        val intent = Intent(this, DownloadService::class.java)
            .setAction(ACTION_CANCEL)
            .putExtra(EXTRA_ID, id)
        return PendingIntent.getService(this, id.hashCode(), intent, pendingFlags())
    }

    private fun pendingFlags(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
    }
}
