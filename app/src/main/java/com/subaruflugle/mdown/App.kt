package com.subaruflugle.mdown

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class App : Application() {

    companion object {
        const val CHANNEL_DOWNLOADS = "downloads"
        private const val PREFS = "mdown"
        private const val KEY_ENGINE_MARKER = "engine_marker"
        private const val KEY_ENGINE_UPDATE_DAY = "engine_update_day"
        private const val LIBRARY_PREFS = "youtubedl-android"
        private const val LIBRARY_DLP_VERSION = "dlpVersion"
        private const val TAG = "MDOWN"
        @Volatile private var initializationStarted = false

        @Volatile
        var ready: Boolean = false
            private set

        @Volatile
        var initError: String? = null
            private set

        private val pending = mutableListOf<() -> Unit>()

        @Synchronized
        fun whenReady(action: () -> Unit) {
            if (ready || initError != null) action() else pending.add(action)
        }

        fun ensureEngineInitialized(context: Context) {
            (context.applicationContext as? App)?.startEngineInitialization()
        }

        @Synchronized
        private fun flush() {
            val copy = pending.toList()
            pending.clear()
            copy.forEach { it() }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        DownloadStore.initialize(this)
        YtDlp.cacheDir = File(cacheDir, "yt-dlp").also { it.mkdirs() }
        // ffmpeg and ffprobe ship as native libraries, which is the one place Android lets an app
        // run its own executable from. yt-dlp is pointed at them instead of the old FFmpeg package.
        YtDlp.ffmpegLocation = File(applicationInfo.nativeLibraryDir, "libffmpeg.so")
            .takeIf { it.isFile }?.absolutePath
        createChannel()
        resetEngineIfUpgraded()
    }

    private fun startEngineInitialization() {
        synchronized(App::class.java) {
            if (initializationStarted || ready || initError != null) return
            initializationStarted = true
        }
        scope.launch {
            try {
                YoutubeDL.getInstance().init(this@App)
                updateEngineIfDue()
                ready = true
            } catch (t: Throwable) {
                initError = t.message ?: t.toString()
            }
            withContext(Dispatchers.Main) { flush() }
        }
    }

    /** Re-extract the bundled engine after upgrades and invalidate any previously cached update. */
    private fun resetEngineIfUpgraded() {
        try {
            val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val marker = prefs.getString(KEY_ENGINE_MARKER, null)
            if (marker != BuildConfig.VERSION_NAME) {
                File(noBackupFilesDir, "youtubedl-android/yt-dlp").deleteRecursively()
                getSharedPreferences(LIBRARY_PREFS, Context.MODE_PRIVATE)
                    .edit().remove(LIBRARY_DLP_VERSION).apply()
                prefs.edit()
                    .putString(KEY_ENGINE_MARKER, BuildConfig.VERSION_NAME)
                    .remove(KEY_ENGINE_UPDATE_DAY)
                    .apply()
            }
        } catch (ignored: Throwable) {
        }
    }

    /**
     * Sites frequently change their extractors. Refresh the stable yt-dlp release once per day;
     * if the network or update server is unavailable, keep the bundled version and continue.
     */
    private fun updateEngineIfDue() {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        if (prefs.getString(KEY_ENGINE_UPDATE_DAY, null) == day) return

        try {
            YoutubeDL.getInstance().updateYoutubeDL(
                this,
                YoutubeDL.UpdateChannel.STABLE
            )
            prefs.edit().putString(KEY_ENGINE_UPDATE_DAY, day).apply()
        } catch (t: Throwable) {
            Log.w(TAG, "yt-dlp update failed; continuing with the bundled engine", t)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_DOWNLOADS,
                getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = getString(R.string.notif_channel_desc)
            channel.setShowBadge(false)
            manager.createNotificationChannel(channel)
        }
    }
}
