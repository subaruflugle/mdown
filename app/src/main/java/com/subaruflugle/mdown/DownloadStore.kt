package com.subaruflugle.mdown

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

enum class DownloadStatus { QUEUED, DOWNLOADING, PROCESSING, DONE, FAILED, CANCELED }

data class DownloadItem(
    val id: String,
    val url: String,
    val pick: Pick,
    val title: String,
    var status: DownloadStatus = DownloadStatus.QUEUED,
    var progress: Int = 0,
    var message: String? = null,
    var fileName: String? = null
)

/** Persistent list of downloads shared by the service and the screens. */
object DownloadStore {

    private const val PREFS = "download_store"
    private const val KEY_ITEMS = "items"
    private val items = mutableListOf<DownloadItem>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var initialized = false
    private var preferences: android.content.SharedPreferences? = null

    fun initialize(context: Context) {
        synchronized(items) {
            if (initialized) return
            preferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val saved = preferences?.getString(KEY_ITEMS, null)
            if (!saved.isNullOrBlank()) {
                runCatching {
                    val array = JSONArray(saved)
                    for (index in 0 until array.length()) {
                        array.optJSONObject(index)?.let { obj ->
                            itemFromJson(obj)?.let(items::add)
                        }
                    }
                }
            }
            // A process may have died while a download was active. Queue it again; yt-dlp can
            // continue from its temporary file when possible, otherwise it safely restarts.
            items.forEach { item ->
                if (item.status == DownloadStatus.DOWNLOADING || item.status == DownloadStatus.PROCESSING) {
                    item.status = DownloadStatus.QUEUED
                    item.progress = 0
                    item.message = null
                }
            }
            initialized = true
            persistLocked()
        }
    }

    fun snapshot(): List<DownloadItem> = synchronized(items) { items.map { it.copy() } }

    fun add(item: DownloadItem) {
        synchronized(items) {
            items.add(0, item)
            persistLocked()
        }
        notifyChanged()
    }

    fun get(id: String): DownloadItem? = synchronized(items) { items.firstOrNull { it.id == id } }

    fun nextQueued(): DownloadItem? = synchronized(items) {
        items.firstOrNull { it.status == DownloadStatus.QUEUED }
    }

    /**
     * Progress arrives many times a second, so it updates memory and the screens without
     * rewriting the stored list on every tick. Status changes still go through [update].
     */
    fun updateProgress(id: String, percent: Int, status: DownloadStatus) {
        synchronized(items) {
            items.firstOrNull { it.id == id }?.let {
                it.progress = percent
                it.status = status
            }
        }
        notifyChanged()
    }

    fun update(id: String, block: (DownloadItem) -> Unit) {
        synchronized(items) {
            items.firstOrNull { it.id == id }?.let(block)
            persistLocked()
        }
        notifyChanged()
    }

    fun activeCount(): Int = synchronized(items) {
        items.count {
            it.status == DownloadStatus.QUEUED ||
                it.status == DownloadStatus.DOWNLOADING ||
                it.status == DownloadStatus.PROCESSING
        }
    }

    fun listen(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun stopListening(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun persistLocked() {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("url", item.url)
                    .put("pick", JSONObject()
                        .put("kind", item.pick.kind)
                        .put("label", item.pick.label)
                        .put("detail", item.pick.detail)
                        .put("sizeBytes", item.pick.sizeBytes)
                        .put("formatSelector", item.pick.formatSelector))
                    .put("title", item.title)
                    .put("status", item.status.name)
                    .put("progress", item.progress)
                    .put("message", item.message)
                    .put("fileName", item.fileName)
            )
        }
        preferences?.edit()?.putString(KEY_ITEMS, array.toString())?.apply()
    }

    private fun itemFromJson(obj: JSONObject): DownloadItem? = runCatching {
        val pick = obj.getJSONObject("pick")
        DownloadItem(
            id = obj.getString("id"),
            url = obj.getString("url"),
            pick = Pick(
                kind = pick.getString("kind"),
                label = pick.getString("label"),
                detail = pick.getString("detail"),
                sizeBytes = pick.optLong("sizeBytes", 0L),
                formatSelector = pick.getString("formatSelector")
            ),
            title = obj.optString("title", "video"),
            status = runCatching { DownloadStatus.valueOf(obj.optString("status")) }
                .getOrDefault(DownloadStatus.FAILED),
            progress = obj.optInt("progress", 0).coerceIn(0, 100),
            message = if (obj.isNull("message")) null else obj.optString("message"),
            fileName = if (obj.isNull("fileName")) null else obj.optString("fileName")
        )
    }.getOrNull()

    private fun notifyChanged() {
        listeners.forEach { it() }
    }
}
