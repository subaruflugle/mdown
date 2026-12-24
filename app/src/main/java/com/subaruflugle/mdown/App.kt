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

class App : Application() {

    companion object {
        const val CHANNEL_DOWNLOADS = "downloads"
        private const val PREFS = "mdown"
        private const val KEY_ENGINE_UPDATED_AT = "engine_updated_at"
        private const val ENGINE_UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L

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
        scope.launch {
            try {
                FFmpeg.getInstance().init(this@App)
                YoutubeDL.getInstance().init(this@App)
                ready = true
            } catch (t: Throwable) {
                initError = t.message ?: t.toString()
            }
            withContext(Dispatchers.Main) { flush() }
            if (ready) updateEngineIfStale()
        }
    }

    /**
     * yt-dlp ships inside the APK, but sites change. Refresh it in the background at most
     * once a day so links keep working. Failures are ignored: the bundled copy still runs.
     */
    private fun updateEngineIfStale() {
        try {
            val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val last = prefs.getLong(KEY_ENGINE_UPDATED_AT, 0L)
            if (System.currentTimeMillis() - last < ENGINE_UPDATE_INTERVAL_MS) return
            try {
                YoutubeDL.getInstance().updateYoutubeDL(this, YoutubeDL.UpdateChannel.STABLE)
                prefs.edit().putLong(KEY_ENGINE_UPDATED_AT, System.currentTimeMillis()).apply()
            } catch (ignored: Throwable) {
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
