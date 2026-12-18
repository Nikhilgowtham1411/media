package com.nikhil.media

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

class MainActivity : ComponentActivity() {
    private var tick by mutableIntStateOf(0)
    private var showList by mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        tick++
    }

    private fun a11yEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return enabled.contains("$packageName/${TelegramMediaService::class.java.name}") ||
            enabled.contains("$packageName/.TelegramMediaService")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showList = intent?.getBooleanExtra("list", false) == true
        showScreen()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("list", false)) showList = true
    }

    private fun showScreen() {
        setContent {
            MaterialTheme {
                if (showList && Bridge.items.isNotEmpty()) {
                    MediaListScreen(onBack = { showList = false }, onDownload = { downloadSelected() })
                } else MediaLabScreen(
                    incoming = collectUris(intent),
                    overlayAllowed = Settings.canDrawOverlays(this).also { tick },
                    a11yAllowed = a11yEnabled().also { tick },
                    onOpenBrowser = { startActivity(Intent(this, BrowserActivity::class.java)) },
                    onOpenA11y = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    onOpenTelegram = {
                        listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram")
                            .firstNotNullOfOrNull { packageManager.getLaunchIntentForPackage(it) }
                            ?.let { startActivity(it) }
                    },
                    onRequestOverlay = {
                        if (!Settings.canDrawOverlays(this)) {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        } else {
                            startService(Intent(this, FloatingPopupService::class.java))
                        }
                    },
                    onStopOverlay = { stopService(Intent(this, FloatingPopupService::class.java)) },
                    onImport = { uris, done ->
                        lifecycleScope.launch {
                            val results = withContext(Dispatchers.IO) {
                                uris.map { uri -> runCatching { importMedia(uri) } }
                            }
                            val report = results.mapIndexed { index, result ->
                                val name = queryName(uris[index])
                                result.fold(
                                    { "✓ $name — saved to $it" },
                                    { "✕ $name — ${it.message ?: "failed"}" }
                                )
                            }.joinToString("\n")
                            done(report)
                        }
                    }
                )
            }
        }
    }

    private fun downloadSelected() {
        val svc = TelegramMediaService.instance
        if (svc == null) {
            Toast.makeText(this, "Accessibility ON చేయండి", Toast.LENGTH_LONG).show()
            return
        }
        listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram")
            .firstNotNullOfOrNull { packageManager.getLaunchIntentForPackage(it) }
            ?.let { startActivity(it) }
        svc.startDownload()
    }

    private fun collectUris(source: Intent?): List<Uri> {
        if (source == null) return emptyList()
        val found = mutableListOf<Uri>()
        if (source.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            source.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let(found::add)
        }
        if (source.action == Intent.ACTION_SEND_MULTIPLE) {
            @Suppress("DEPRECATION")
            source.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let(found::addAll)
        }
        source.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(found::add)
        }
        source.data?.let(found::add)
        return found.distinct()
    }

    private fun queryName(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) ?: "Media" else "Media"
        } ?: "Media"

    private fun importMedia(uri: Uri): String {
        val resolver = contentResolver
        val name = queryName(uri).ifBlank { "media_${System.currentTimeMillis()}" }
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/MediaLab")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val destination = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Cannot create destination")
        try {
            val input = resolver.openInputStream(uri) ?: throw IOException("Cannot read shared media")
            input.use { source ->
                val output = resolver.openOutputStream(destination, "w") ?: throw IOException("Cannot write destination")
                output.use { sink ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        sink.write(buffer, 0, count)
                    }
                    sink.flush()
                }
            }
            resolver.update(destination, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            return "Download/MediaLab/$name"
        } catch (error: Exception) {
            resolver.delete(destination, null, null)
            throw error
        }
    }
}

@Composable
private fun MediaLabScreen(
    incoming: List<Uri>,
    overlayAllowed: Boolean,
    a11yAllowed: Boolean,
    onOpenBrowser: () -> Unit,
    onOpenA11y: () -> Unit,
    onOpenTelegram: () -> Unit,
    onRequestOverlay: () -> Unit,
    onStopOverlay: () -> Unit,
    onImport: (List<Uri>, (String) -> Unit) -> Unit
) {
    var selected by remember { mutableStateOf(incoming) }
    var status by remember {
        mutableStateOf(if (incoming.isNotEmpty()) "Received ${incoming.size} shared file(s). Ready to import." else "Ready. Share accessible media from Telegram or choose files below.")
    }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            selected = uris
            status = "${uris.size} file(s) selected."
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("MediaLab", style = MaterialTheme.typography.headlineLarge)
            Text("Telegram media companion", style = MaterialTheme.typography.titleMedium)
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Floating Popup", style = MaterialTheme.typography.titleMedium)
                    Text(if (overlayAllowed) "Overlay permission granted." else "Allow display over other apps to use the floating popup.")
                    Button(onClick = onRequestOverlay, modifier = Modifier.fillMaxWidth()) {
                        Text(if (overlayAllowed) "Show Floating Popup" else "Grant permission & enable popup")
                    }
                    OutlinedButton(onClick = onStopOverlay, modifier = Modifier.fillMaxWidth()) {
                        Text("Stop Floating Popup")
                    }
                }
            }
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Telegram Web downloader", style = MaterialTheme.typography.titleMedium)
                    Text("Telegram Web లో login → chat open → ⬇ Detect media → preview చూసి select → Download")
                    Button(onClick = onOpenBrowser, modifier = Modifier.fillMaxWidth()) { Text("Open Telegram Web") }
                }
            }
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Telegram auto-save", style = MaterialTheme.typography.titleMedium)
                    Text("1) Accessibility ON  2) Floating popup ON  3) Telegram chat తెరవండి  4) bubble → START")
                    Text(if (a11yAllowed) "Accessibility: ON ✓" else "Accessibility: OFF — enable \"MediaLab Telegram Saver\"")
                    Button(onClick = onOpenA11y, modifier = Modifier.fillMaxWidth()) { Text("Open Accessibility settings") }
                    OutlinedButton(onClick = onOpenTelegram, modifier = Modifier.fillMaxWidth()) { Text("Open Telegram") }
                    Text("Telegram లో Save to gallery ఉన్న media మాత్రమే save అవుతుంది; protected/restricted chats skip అవుతాయి.", style = MaterialTheme.typography.bodySmall)
                }
            }
            Text("In Telegram, use Share → MediaLab for media Telegram allows you to share.")
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Selected files: ${selected.size}", style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { picker.launch(arrayOf("video/*", "image/*", "audio/*", "application/*")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Choose media")
                    }
                    Button(onClick = {
                        if (selected.isNotEmpty()) {
                            busy = true
                            onImport(selected) { report ->
                                status = report
                                busy = false
                                selected = emptyList()
                            }
                        }
                    }, enabled = !busy && selected.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                        Text(if (busy) "Saving files…" else "Save all selected files")
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Import status", style = MaterialTheme.typography.titleSmall)
                    Text(status)
                }
            }
            Text("Destination: Download/MediaLab")
            Text("Large files are streamed in chunks. Telegram server limits cannot be changed by a companion app; paid/protected media and private app caches are not bypassed.", style = MaterialTheme.typography.bodySmall)
        }
    }
}


@Composable
private fun MediaListScreen(onBack: () -> Unit, onDownload: () -> Unit) {
    val list = Bridge.items
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("← Home") }
                Text("Chat media (${list.size})", style = MaterialTheme.typography.titleLarge)
            }
            Text(Bridge.status, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { list.forEach { it.selected = true } }) { Text("All") }
                OutlinedButton(onClick = { list.forEach { it.selected = false } }) { Text("None") }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(list, key = { it.key }) { m ->
                    Card(Modifier.fillMaxWidth().clickable { m.selected = !m.selected }) {
                        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Checkbox(checked = m.selected, onCheckedChange = { m.selected = it })
                            m.thumb?.let {
                                Image(it.asImageBitmap(), null, Modifier.size(96.dp, 72.dp), contentScale = ContentScale.Crop)
                            }
                            Column(Modifier.weight(1f)) {
                                Text(m.label, maxLines = 3, style = MaterialTheme.typography.bodyMedium)
                                if (m.state.isNotEmpty()) Text(m.state, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
            if (Bridge.running) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(onClick = onDownload, enabled = !Bridge.running && list.any { it.selected && it.state.isEmpty() }, modifier = Modifier.fillMaxWidth()) {
                Text("Download selected (${list.count { it.selected && it.state.isEmpty() }})")
            }
        }
    }
}
