package com.nikhil.media

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Reads the Telegram chat that is open on screen, opens each photo / video / GIF and uses
 * Telegram's own "Save to gallery" menu item. Protected chats (no save option) are skipped.
 */
class TelegramMediaService : AccessibilityService() {

    companion object {
        @Volatile var instance: TelegramMediaService? = null
        val PACKAGES = setOf(
            "org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.messenger.beta",
            "org.thunderdog.challegram", "org.telegram.plus"
        )
        private val MEDIA_LABEL = Regex("(?i)\\b(photo|video|gif|animation|picture|image)\\b|\\d+(\\.\\d+)?\\s?(kb|mb|gb)\\b")
        private val SAVE_LABEL = Regex("(?i)save to (gallery|downloads|photos)|save to device|^save$")
    }

    private data class Cand(val key: String, val rect: Rect)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        job?.cancel()
        return super.onUnbind(intent)
    }

    fun startScan() {
        if (job?.isActive == true) return
        Bridge.saved = 0
        Bridge.skipped = 0
        Bridge.running = true
        Bridge.update("Scanning chat…")
        job = scope.launch {
            try {
                scan()
            } catch (e: CancellationException) {
                Bridge.update("Stopped — saved ${Bridge.saved}, skipped ${Bridge.skipped}")
            } catch (e: Exception) {
                Bridge.update("Error: ${e.message}")
            } finally {
                Bridge.running = false
                Bridge.update(Bridge.status)
            }
        }
    }

    fun stopScan() {
        job?.cancel()
    }

    // ---- main loop -------------------------------------------------------------------------

    private suspend fun scan() {
        val root0 = rootInActiveWindow
        if (root0 == null || root0.packageName?.toString() !in PACKAGES) {
            Bridge.update("ముందు Telegram chat open చేసి, ఆ తర్వాత START నొక్కండి")
            return
        }
        if (!inChat(root0)) {
            Bridge.update("Chat లోపల ఉండి START నొక్కండి")
            return
        }
        val done = HashSet<String>()
        var stuck = 0
        var handled = 0
        while (scopeActive() && handled < 300) {
            val root = rootInActiveWindow ?: break
            if (root.packageName?.toString() !in PACKAGES) {
                Bridge.update("Telegram నుండి బయటకు వచ్చారు — stopped")
                return
            }
            val next = collect(root).filter { it.key !in done }.maxByOrNull { it.rect.top }
            if (next != null) {
                done.add(next.key)
                stuck = 0
                handled++
                Bridge.update("Saving #$handled… (saved ${Bridge.saved})")
                if (saveOne(next)) Bridge.saved++ else Bridge.skipped++
                continue
            }
            val before = signature(root)
            swipeOlder()
            delay(1000)
            val after = rootInActiveWindow?.let { signature(it) }
            if (after == before) {
                stuck++
                if (stuck >= 2) break
            } else {
                stuck = 0
            }
        }
        Bridge.update("Done ✓ saved ${Bridge.saved}, skipped ${Bridge.skipped} (Gallery / Downloads చూడండి)")
    }

    private fun scopeActive() = job?.isActive == true

    // ---- one media item --------------------------------------------------------------------

    private suspend fun saveOne(c: Cand): Boolean {
        var opened = false
        for (attempt in 0 until 7) {
            tap(c.rect.centerX(), c.rect.centerY())
            delay(if (attempt == 0) 1200 else 2500)
            val r = rootInActiveWindow
            if (r != null && !inChat(r)) {
                opened = true
                break
            }
        }
        if (!opened) return false

        var saved = false
        // overflow (⋮) in the media viewer
        val more = allRoots().firstNotNullOfOrNull { findByDesc(it, Regex("(?i)^(more options|more)$")) }
        if (more != null && !click(more)) tapTopRight() else if (more == null) tapTopRight()
        delay(800)
        val save = allRoots().firstNotNullOfOrNull { findByText(it, SAVE_LABEL) }
        if (save != null) {
            saved = click(save)
            delay(900)
        }
        closeViewer()
        return saved
    }

    private suspend fun closeViewer() {
        repeat(4) {
            val r = rootInActiveWindow
            if (r != null && inChat(r)) return
            performGlobalAction(GLOBAL_ACTION_BACK)
            delay(700)
        }
    }

    // ---- tree helpers ----------------------------------------------------------------------

    private fun allRoots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        rootInActiveWindow?.let(list::add)
        windows.forEach { w -> w.root?.let { if (list.none { x -> x == it }) list.add(it) } }
        return list
    }

    private fun inChat(root: AccessibilityNodeInfo): Boolean {
        val h = resources.displayMetrics.heightPixels
        var found = false
        walk(root) { n ->
            val cls = n.className?.toString() ?: ""
            if (cls.contains("EditText")) found = true
            if (n.isScrollable && (cls.contains("RecyclerView") || cls.contains("ListView"))) {
                val r = Rect(); n.getBoundsInScreen(r)
                if (r.height() > h * 0.5) found = true
            }
        }
        return found
    }

    private fun collect(root: AccessibilityNodeInfo): List<Cand> {
        val dm = resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val out = mutableListOf<Cand>()
        walk(root) { n ->
            val label = (n.contentDescription ?: n.text ?: "").toString().trim()
            if (label.isEmpty() || !MEDIA_LABEL.containsMatchIn(label)) return@walk
            val r = Rect(); n.getBoundsInScreen(r)
            if (r.width() < w * 0.35 || r.height() < h * 0.09) return@walk
            if (r.centerY() < h * 0.12 || r.centerY() > h * 0.86) return@walk
            out.add(Cand(label, r))
        }
        return out
    }

    private fun signature(root: AccessibilityNodeInfo): Int {
        val sb = StringBuilder()
        walk(root) { n ->
            val t = (n.contentDescription ?: n.text ?: "").toString()
            if (t.isNotEmpty()) sb.append(t).append('|')
        }
        return sb.toString().hashCode()
    }

    private fun findByDesc(root: AccessibilityNodeInfo, re: Regex): AccessibilityNodeInfo? {
        var hit: AccessibilityNodeInfo? = null
        walk(root) { n -> if (hit == null && n.contentDescription?.toString()?.trim()?.let { re.containsMatchIn(it) } == true) hit = n }
        return hit
    }

    private fun findByText(root: AccessibilityNodeInfo, re: Regex): AccessibilityNodeInfo? {
        var hit: AccessibilityNodeInfo? = null
        walk(root) { n ->
            if (hit == null) {
                val t = (n.text ?: n.contentDescription)?.toString()?.trim()
                if (t != null && re.containsMatchIn(t)) hit = n
            }
        }
        return hit
    }

    private fun walk(n: AccessibilityNodeInfo?, f: (AccessibilityNodeInfo) -> Unit) {
        if (n == null) return
        f(n)
        for (i in 0 until n.childCount) walk(n.getChild(i), f)
    }

    private fun click(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        while (cur != null) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent
        }
        val r = Rect(); node.getBoundsInScreen(r)
        if (r.isEmpty) return false
        tap(r.centerX(), r.centerY())
        return true
    }

    // ---- gestures --------------------------------------------------------------------------

    private fun tapTopRight() {
        val dm = resources.displayMetrics
        tap((dm.widthPixels * 0.94f).toInt(), (dm.heightPixels * 0.06f).toInt())
    }

    private fun tap(x: Int, y: Int) {
        val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null)
    }

    private suspend fun swipeOlder() {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.62f
        val p = Path().apply {
            moveTo(x, dm.heightPixels * 0.30f)
            lineTo(x, dm.heightPixels * 0.72f)
        }
        suspendCancellableCoroutine { cont ->
            val ok = dispatchGesture(
                GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 450)).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(Unit) }
                    override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(Unit) }
                }, null
            )
            if (!ok && cont.isActive) cont.resume(Unit)
        }
    }
}
