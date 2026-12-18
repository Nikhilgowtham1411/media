package com.nikhil.media

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream

class WebItem(val id: String, val type: String, val label: String, val thumb: Bitmap?) {
    var selected by mutableStateOf(true)
    var state by mutableStateOf("")
}

/** In-app Telegram Web: detect the media of the open chat, preview, select, download real files. */
class BrowserActivity : ComponentActivity() {
    private var web: WebView? = null
    private val items = mutableStateListOf<WebItem>()
    private var panel by mutableStateOf(false)
    private var status by mutableStateOf("")
    private var busy by mutableStateOf(false)
    private val outs = HashMap<String, Pair<Uri, OutputStream>>()

    inner class Js {
        @JavascriptInterface fun status(msg: String) { runOnUiThread { status = msg } }

        @JavascriptInterface fun items(json: String) {
            val list = mutableListOf<WebItem>()
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o: JSONObject = arr.getJSONObject(i)
                val bmp = o.optString("thumb").takeIf { it.contains(",") }?.let {
                    runCatching {
                        val bytes = Base64.decode(it.substringAfter(","), Base64.DEFAULT)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }.getOrNull()
                }
                list.add(WebItem(o.optString("id"), o.optString("type"), o.optString("label"), bmp))
            }
            runOnUiThread {
                items.clear(); items.addAll(list)
                status = if (list.isEmpty()) "Media ఏమీ కనబడలేదు. Chat open చేసి, scroll చేసి Re-scan నొక్కండి." else "${list.size} media దొరికాయి"
            }
        }

        @JavascriptInterface fun begin(id: String, mime: String) {
            val m = mime.substringBefore(';').trim().ifBlank { "application/octet-stream" }
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(m)
                ?: if (m.startsWith("video")) "mp4" else if (m.startsWith("image")) "jpg" else "bin"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "Telegram_${id}_${System.currentTimeMillis()}.$ext")
                put(MediaStore.MediaColumns.MIME_TYPE, m)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/MediaLab")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            val os = contentResolver.openOutputStream(uri) ?: return
            synchronized(outs) { outs[id] = uri to os }
        }

        @JavascriptInterface fun chunk(id: String, data: String) {
            val os = synchronized(outs) { outs[id]?.second } ?: return
            os.write(Base64.decode(data, Base64.DEFAULT))
        }

        @JavascriptInterface fun progress(id: String, pct: Int) {
            runOnUiThread { items.find { it.id == id }?.state = "$pct%" }
        }

        @JavascriptInterface fun end(id: String) {
            val e = synchronized(outs) { outs.remove(id) } ?: return
            runCatching { e.second.flush(); e.second.close() }
            contentResolver.update(e.first, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }

        @JavascriptInterface fun abort(id: String) {
            val e = synchronized(outs) { outs.remove(id) } ?: return
            runCatching { e.second.close() }
            runCatching { contentResolver.delete(e.first, null, null) }
        }

        @JavascriptInterface fun done(id: String, ok: Boolean, msg: String) {
            runOnUiThread {
                items.find { it.id == id }?.state = if (ok) "Saved ✓" else "Failed ✗ $msg"
                if (items.none { it.state.isEmpty() || it.state == "Waiting" || it.state.endsWith("%") }) {
                    busy = false
                    status = "Done — Download/MediaLab folder చూడండి"
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setup(w: WebView) {
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.settings.userAgentString = w.settings.userAgentString.replace("; wv", "")
        CookieManager.getInstance().setAcceptCookie(true)
        WebView.setWebContentsDebuggingEnabled(true)
        w.addJavascriptInterface(Js(), "Native")
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val host = r.url.host ?: return true
                if (host == "telegram.org" || host.endsWith(".telegram.org")) return false
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, r.url)) }
                return true
            }

            override fun onPageFinished(v: WebView, url: String?) {
                val js = assets.open("ml.js").bufferedReader().use { it.readText() }
                v.evaluateJavascript(js, null)
            }
        }
        w.loadUrl("https://web.telegram.org/k/")
    }

    private fun run(js: String) { web?.evaluateJavascript(js, null) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    panel -> panel = false
                    web?.canGoBack() == true -> web?.goBack()
                    else -> finish()
                }
            }
        })
        setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize().systemBarsPadding()) {
                    AndroidView(factory = { ctx -> WebView(ctx).also { web = it; setup(it) } }, modifier = Modifier.fillMaxSize())
                    if (!panel) {
                        ExtendedFloatingActionButton(
                            onClick = { panel = true; status = "Detecting…"; run("window.ML&&ML.detect()") },
                            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
                        ) { Text("⬇ Detect media") }
                    } else {
                        Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(460.dp), tonalElevation = 8.dp, shadowElevation = 12.dp) {
                            PanelUi()
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun PanelUi() {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Media (${items.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { status = "Scanning…"; run("window.ML&&ML.detect()") }, enabled = !busy) { Text("Re-scan") }
                OutlinedButton(onClick = { status = "Loading older…"; run("window.ML&&ML.loadOlder()") }, enabled = !busy) { Text("Older") }
                TextButton(onClick = { panel = false }) { Text("✕") }
            }
            Text(status, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { items.forEach { it.selected = true } }) { Text("All") }
                OutlinedButton(onClick = { items.forEach { it.selected = false } }) { Text("None") }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items, key = { it.id }) { m ->
                    Card(Modifier.fillMaxWidth().clickable { m.selected = !m.selected }) {
                        Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Checkbox(checked = m.selected, onCheckedChange = { m.selected = it })
                            if (m.thumb != null) Image(m.thumb.asImageBitmap(), null, Modifier.size(96.dp, 64.dp), contentScale = ContentScale.Crop)
                            Column(Modifier.weight(1f)) {
                                Text(m.label, maxLines = 2)
                                if (m.state.isNotEmpty()) Text(m.state, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            val n = items.count { it.selected && it.state.isEmpty() }
            Button(
                onClick = {
                    val picked = items.filter { it.selected && it.state.isEmpty() }
                    picked.forEach { it.state = "Waiting" }
                    val arr = JSONArray()
                    picked.forEach { arr.put(JSONObject().put("id", it.id).put("type", it.type)) }
                    busy = true
                    status = "Downloading…"
                    run("window.ML&&ML.download($arr)")
                },
                enabled = !busy && n > 0,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Download selected ($n)") }
        }
    }

    override fun onDestroy() {
        web?.destroy()
        super.onDestroy()
    }
}
