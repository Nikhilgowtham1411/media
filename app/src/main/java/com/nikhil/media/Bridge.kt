package com.nikhil.media

/** Shared progress state between the floating popup and the accessibility service (main thread only). */
object Bridge {
    var running = false
    var saved = 0
    var skipped = 0
    var status = "Telegram chat తెరిచి START నొక్కండి"
    var listener: (() -> Unit)? = null

    fun update(text: String) {
        status = text
        listener?.invoke()
    }
}
