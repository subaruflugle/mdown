package com.subaruflugle.mdown

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** A small list dialog for picking a video quality or an audio bitrate. */
object Choosers {

    fun show(
        context: Context,
        title: String,
        options: List<Pick>,
        onPick: (Pick) -> Unit
    ) {
        if (options.isEmpty()) return
        if (options.size == 1) {
            onPick(options.first())
            return
        }
        val labels = options.map { option ->
            val size = if (option.sizeBytes > 0) MainActivity.formatBytes(option.sizeBytes) else ""
            if (size.isEmpty()) option.label else option.label + " · " + size
        }.toTypedArray()
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setItems(labels) { _, which -> onPick(options[which]) }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }
}
