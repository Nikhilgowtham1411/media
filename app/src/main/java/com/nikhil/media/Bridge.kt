package com.nikhil.media

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class MediaItem(val key: String, val label: String, val thumb: Bitmap?) {
    var selected by mutableStateOf(true)
    var state by mutableStateOf("")
}

/** Shared state between the floating popup, the accessibility service and the app UI (main thread only). */
object Bridge {
    var running by mutableStateOf(false)
    var saved by mutableIntStateOf(0)
    var skipped by mutableIntStateOf(0)
    var status by mutableStateOf("Telegram chat తెరిచి START నొక్కండి")
    val items = mutableStateListOf<MediaItem>()
    var listener: (() -> Unit)? = null

    fun update(text: String) {
        status = text
        listener?.invoke()
    }
}
