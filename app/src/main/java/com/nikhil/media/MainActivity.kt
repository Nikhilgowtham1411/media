package com.nikhil.media

import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.media.MediaMetadataRetriever
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MediaLabScreen(
                        onInspectAndSave = { uri, report ->
                            lifecycleScope.launch {
                                try {
                                    val info = withContext(Dispatchers.IO) { inspect(uri) }
                                    report(info)
                                    val saved = withContext(Dispatchers.IO) { exportToDownloads(uri) }
                                    report("$info\n\nSaved to: $saved")
                                } catch (e: Exception) {
                                    report("Error: ${e.message ?: "Unable to process this file"}")
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    private fun inspect(uri: Uri): String {
        val resolver = contentResolver
        var name = "Selected media"
        var size: Long? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIndex >= 0) name = cursor.getString(nameIndex) ?: name
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }

        val mime = resolver.getType(uri) ?: "unknown"
        val durationMs = if (mime.startsWith("video/")) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(this, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            } finally {
                retriever.release()
            }
        } else null

        return buildString {
            appendLine("Name: $name")
            appendLine("MIME: $mime")
            appendLine("Size: ${size?.let { "%.2f MB".format(it / 1024.0 / 1024.0) } ?: "unknown"}")
            append("Duration: ${durationMs?.let { "%.1f sec".format(it / 1000.0) } ?: "not a video / unavailable"}")
        }
    }

    private fun exportToDownloads(source: Uri): String {
        val mime = contentResolver.getType(source) ?: "application/octet-stream"
        val displayName = contentResolver.query(
            source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: "media_export"

        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/MediaLab")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val destination = contentResolver.insert(collection, values)
            ?: throw IOException("Could not create destination file")

        try {
            val input = contentResolver.openInputStream(source)
                ?: throw IOException("Could not open selected media")
            input.use { inputStream ->
                contentResolver.openOutputStream(destination, "w")?.use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val count = inputStream.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                    output.flush()
                } ?: throw IOException("Could not write destination file")
            }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            contentResolver.update(destination, done, null, null)
            return "Download/MediaLab/$displayName"
        } catch (e: Exception) {
            contentResolver.delete(destination, null, null)
            throw e
        }
    }
}

@Composable
private fun MediaLabScreen(onInspectAndSave: (Uri, (String) -> Unit) -> Unit) {
    var report by remember { mutableStateOf("Choose a media file to inspect its size and duration.") }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            busy = true
            onInspectAndSave(uri) { result ->
                report = result
                busy = false
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Media Lab", style = MaterialTheme.typography.headlineLarge)
        Text("Large-file handling test • no hard-coded size or duration cap")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                enabled = !busy,
                onClick = { picker.launch(arrayOf("video/*", "image/*", "audio/*")) }
            ) { Text("Select media") }
        }
        if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(report, style = MaterialTheme.typography.bodyMedium)
        Text(
            "Files are selected through Android's system picker. This test app does not access another app's private cache or protected content.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}
