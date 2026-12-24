package com.subaruflugle.mdown

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class App : Application() {

    companion object {
        const val CHANNEL_DOWNLOADS = "downloads"
        private const val PREFS = "mdown"
        private const val KEY_ENGINE_MARKER = "engine_marker"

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
        createChannel()
        resetEngineIfUpgraded()
        scope.launch {
            try {
                FFmpeg.getInstance().init(this@App)
                YoutubeDL.getInstance().init(this@App)
                ready = true
            } catch (t: Throwable) {
                initError = t.message ?: t.toString()
            }
            withContext(Dispatchers.Main) { flush() }
        }
    }

    /**
     * yt-dlp and python ship inside the APK, matched to each other. When the app is updated,
     * drop the unpacked engine so it is written again from the new APK: an engine left over from
     * an older install (or one a previous update replaced) would not run.
     */
    private fun resetEngineIfUpgraded() {
        try {
            val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val marker = prefs.getString(KEY_ENGINE_MARKER, null)
            if (marker != BuildConfig.VERSION_NAME) {
                File(noBackupFilesDir, "youtubedl-android/yt-dlp").deleteRecursively()
                prefs.edit().putString(KEY_ENGINE_MARKER, BuildConfig.VERSION_NAME).apply()
            }
        } catch (ignored: Throwable) {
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
