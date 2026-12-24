package com.subaruflugle.mdown

import java.util.concurrent.CopyOnWriteArrayList

enum class DownloadStatus { QUEUED, DOWNLOADING, PROCESSING, DONE, FAILED, CANCELED }

data class DownloadItem(
    val id: String,
    val url: String,
    val kind: String,
    val title: String,
    var status: DownloadStatus = DownloadStatus.QUEUED,
    var progress: Int = 0,
    var message: String? = null,
    var fileName: String? = null
)

/** In-memory list of this session's downloads, shared by the service and the screens. */
object DownloadStore {

    private val items = mutableListOf<DownloadItem>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun snapshot(): List<DownloadItem> = synchronized(items) { items.toList() }

    fun add(item: DownloadItem) {
        synchronized(items) { items.add(0, item) }
        notifyChanged()
    }

    fun get(id: String): DownloadItem? = synchronized(items) { items.firstOrNull { it.id == id } }

    fun nextQueued(): DownloadItem? = synchronized(items) {
        items.firstOrNull { it.status == DownloadStatus.QUEUED }
    }

    fun update(id: String, block: (DownloadItem) -> Unit) {
        synchronized(items) { items.firstOrNull { it.id == id }?.let(block) }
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

    private fun notifyChanged() {
        listeners.forEach { it() }
    }
}
