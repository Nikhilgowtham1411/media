package com.nikhil.media

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.Display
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

    private data class Cand(val key: String, val label: String, val rect: Rect)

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

    fun startScan() = launchJob { scanList() }

    fun startDownload() = launchJob { downloadSelected() }

    private fun launchJob(block: suspend () -> Unit) {
        if (job?.isActive == true) return
        Bridge.saved = 0
        Bridge.skipped = 0
        Bridge.running = true
        job = scope.launch {
            try {
                block()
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

    private fun openApp() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("list", true)
        )
    }

    private fun telegramRoot(): AccessibilityNodeInfo? =
        rootInActiveWindow?.takeIf { it.packageName?.toString() in PACKAGES }

    // ---- phase 1: list the media of the open chat -----------------------------------------

    private suspend fun scanList() {
        val root0 = telegramRoot()
        if (root0 == null) { Bridge.update("ముందు Telegram chat open చేసి, ఆ తర్వాత START నొక్కండి"); return }
        if (!inChat(root0)) { Bridge.update("Chat లోపల ఉండి START నొక్కండి"); return }
        Bridge.items.clear()
        val seen = HashSet<String>()
        var stuck = 0
        while (scopeActive() && seen.size < 200) {
            val root = telegramRoot() ?: break
            val fresh = collect(root).filter { seen.add(it.key) }.sortedByDescending { it.rect.top }
            if (fresh.isNotEmpty()) {
                val shot = screenshot()
                fresh.forEach { Bridge.items.add(MediaItem(it.key, it.label, crop(shot, it.rect))) }
                Bridge.update("Found ${Bridge.items.size} media…")
            }
            val before = signature(root)
            swipe(older = true)
            delay(1000)
            val after = rootInActiveWindow?.let { signature(it) }
            if (after == before) { if (++stuck >= 2) break } else stuck = 0
        }
        Bridge.update("${Bridge.items.size} media దొరికాయి — list లో నచ్చినవి select చేయండి")
        openApp()
    }

    // ---- phase 2: save only the selected items ---------------------------------------------

    private suspend fun downloadSelected() {
        val wanted = LinkedHashMap<String, MediaItem>()
        Bridge.items.filter { it.selected && it.state.isEmpty() }.forEach { wanted[it.key] = it }
        if (wanted.isEmpty()) { Bridge.update("ఏదైనా select చేయండి"); return }
        Bridge.update("Telegram కి వెళ్తున్నా…")
        var waited = 0
        while (waited < 10000 && telegramRoot() == null) { delay(500); waited += 500 }
        if (telegramRoot() == null) { Bridge.update("Telegram open కాలేదు"); return }
        delay(1500)
        var newer = true
        var flips = 0
        var stuck = 0
        while (scopeActive() && wanted.isNotEmpty()) {
            val root = telegramRoot() ?: break
            if (!inChat(root)) { delay(800); continue }
            val hit = collect(root).firstOrNull { it.key in wanted }
            if (hit != null) {
                val item = wanted.remove(hit.key)!!
                Bridge.update("Saving… ${wanted.size} left")
                if (saveOne(hit)) { item.state = "Saved ✓"; Bridge.saved++ } else { item.state = "Failed ✗"; Bridge.skipped++ }
                stuck = 0
                continue
            }
            val before = signature(root)
            swipe(older = !newer)
            delay(1000)
            val after = rootInActiveWindow?.let { signature(it) }
            if (after == before) {
                if (++stuck >= 2) {
                    if (flips >= 1) break
                    flips++; newer = !newer; stuck = 0
                }
            } else stuck = 0
        }
        wanted.values.forEach { it.state = "Not found" }
        Bridge.update("Done ✓ saved ${Bridge.saved}, failed ${Bridge.skipped + wanted.size}")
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
        val roots = allRoots()
        val save = roots.firstNotNullOfOrNull { findByText(it, Regex("(?i)save to gallery")) }
            ?: roots.firstNotNullOfOrNull { findByText(it, SAVE_LABEL) }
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
            if (label.isEmpty() || label.length > 140 || !MEDIA_LABEL.containsMatchIn(label.take(30))) return@walk
            if (label.contains("http", true) || label.contains("www.", true)) return@walk
            val r = Rect(); n.getBoundsInScreen(r)
            if (r.width() < w * 0.35 || r.height() < h * 0.09) return@walk
            if (r.centerY() < h * 0.12 || r.centerY() > h * 0.86) return@walk
            out.add(Cand(keyOf(label), label, r))
        }
        return out
    }

    private fun keyOf(label: String) = label.lowercase()
        .replace(Regex("\\d+(\\.\\d+)?\\s?(kb|mb|gb)"), "")
        .replace(Regex("\\d+\\s?%"), "")
        .replace(Regex("downloading|download|cancel|pause|play"), "")
        .replace(Regex("\\s+"), " ").trim()

    private suspend fun screenshot(): Bitmap? {
        if (Build.VERSION.SDK_INT < 30) return null
        delay(250)
        return suspendCancellableCoroutine { cont ->
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                    val sw = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    hw?.recycle()
                    result.hardwareBuffer.close()
                    if (cont.isActive) cont.resume(sw)
                }
                override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
            })
        }
    }

    private fun crop(shot: Bitmap?, r: Rect): Bitmap? {
        if (shot == null) return null
        return runCatching {
            val l = r.left.coerceIn(0, shot.width - 1)
            val t = r.top.coerceIn(0, shot.height - 1)
            val w = r.width().coerceAtMost(shot.width - l).coerceAtLeast(1)
            val h = r.height().coerceAtMost(shot.height - t).coerceAtLeast(1)
            val c = Bitmap.createBitmap(shot, l, t, w, h)
            val scale = 280f / c.width
            if (scale < 1f) Bitmap.createScaledBitmap(c, 280, (c.height * scale).toInt().coerceAtLeast(1), true) else c
        }.getOrNull()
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

    private suspend fun swipe(older: Boolean) {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.62f
        val p = Path().apply {
            val a = dm.heightPixels * 0.30f
            val b = dm.heightPixels * 0.72f
            moveTo(x, if (older) a else b)
            lineTo(x, if (older) b else a)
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
