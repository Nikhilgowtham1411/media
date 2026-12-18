package com.nikhil.media

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

data class MediaInfo(val name:String,val mime:String,val size:Long?,val duration:String)

class MainActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val incoming=extractUris(intent)
        setContent {
            MaterialTheme {
                MediaLabScreen(
                    incoming=incoming,
                    onImport={ uri, done ->
                        lifecycleScope.launch {
                            val result=withContext(Dispatchers.IO){ runCatching { importMedia(uri) } }
                            done(result.fold({ "Saved: $it" },{ "Failed: ${it.message ?: "unknown error"}" }))
                        }
                    }
                )
            }
        }
    }
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        setIntent(intent)
    }
    private fun extractUris(source:Intent?):List<Uri>{
        if(source==null) return emptyList()
        val list= mutableListOf<Uri>()
        source.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let{list.add(it)}
        source.clipData?.let{clip-> for(i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let{list.add(it)} }
        return list.distinct()
    }
    private fun importMedia(uri:Uri):String{
        val resolver=contentResolver
        val name=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{
            if(it.moveToFirst()) it.getString(0) else null
        } ?: "media_${System.currentTimeMillis()}"
        val mime=resolver.getType(uri) ?: "application/octet-stream"
        val values=ContentValues().apply{
            put(MediaStore.MediaColumns.DISPLAY_NAME,name)
            put(MediaStore.MediaColumns.MIME_TYPE,mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH,"Download/MediaLab")
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }
        val dest=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)
            ?: throw IOException("Cannot create destination")
        try{
            val input=resolver.openInputStream(uri) ?: throw IOException("Cannot read shared media")
            input.use{ins->
                val output=resolver.openOutputStream(dest,"w") ?: throw IOException("Cannot write destination")
                output.use{outs->
                    val buffer=ByteArray(1024*1024)
                    while(true){val n=ins.read(buffer); if(n<0) break; outs.write(buffer,0,n)}
                    outs.flush()
                }
            }
            resolver.update(dest,ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)
            return "Download/MediaLab/$name"
        }catch(e:Exception){resolver.delete(dest,null,null);throw e}
    }
}

@Composable
private fun MediaLabScreen(incoming:List<Uri>,onImport:(Uri,(String)->Unit)->Unit){
    val context= androidx.compose.ui.platform.LocalContext.current
    var status by remember{mutableStateOf(if(incoming.isNotEmpty()) "Media received. Tap Import to save." else "Ready. Share media from Telegram to MediaLab, or choose a file below.")}
    var busy by remember{mutableStateOf(false)}
    var selected by remember{mutableStateOf(incoming)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(uris.isNotEmpty()){selected=uris;status="${uris.size} file(s) selected."}
    }
    Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background){
        Column(Modifier.fillMaxSize().padding(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
            Text("MediaLab",style=MaterialTheme.typography.headlineLarge)
            Text("Telegram media companion",style=MaterialTheme.typography.titleMedium)
            Text("Receive media using Telegram → Share → MediaLab. Or select media directly from your device.")
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Text("Selected files: ${selected.size}",style=MaterialTheme.typography.titleMedium)
                    Button(onClick={picker.launch(arrayOf("video/*","image/*","audio/*","application/*"))},enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("Choose media")}
                    Button(onClick={
                        if(selected.isNotEmpty()){
                            busy=true
                            onImport(selected.first()){msg->status=msg;busy=false;selected=emptyList()}
                        }
                    },enabled=!busy && selected.isNotEmpty(),modifier=Modifier.fillMaxWidth()){Text(if(busy) "Saving…" else "Import selected media")}
                    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            Card(Modifier.fillMaxWidth()){
                Column(Modifier.padding(16.dp)){
                    Text("Status",style=MaterialTheme.typography.titleSmall)
                    Text(status)
                }
            }
            Text("Saved files appear in Download/MediaLab.")
            Text("Note: Telegram's server-side upload/download limits cannot be changed by a companion app. Only media Telegram allows you to share or that you can access through Android's picker can be imported.",style=MaterialTheme.typography.bodySmall)
        }
    }
}
