package desk.stoney

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.*
import org.json.JSONArray

fun selectedPhotos(storage: SharedPreferences):List<String> = runCatching {
    val data=JSONArray(storage.getString("pictures","[]"))
    (0 until data.length()).map { data.getString(it) }
}.getOrDefault(emptyList())

fun keepPhotos(context:Context,storage:SharedPreferences,uris:List<Uri>):List<String>{
    val resolver=context.contentResolver
    val flag=Intent.FLAG_GRANT_READ_URI_PERMISSION
    val photos=uris.distinct().take(100).mapNotNull{uri->
        runCatching {resolver.takePersistableUriPermission(uri,flag);uri.toString()}.getOrNull()
    }
    if(photos.isNotEmpty()){
        val old=selectedPhotos(storage)
        storage.edit().putString("pictures",JSONArray(photos).toString()).apply()
        (old-photos.toSet()).forEach {runCatching{resolver.releasePersistableUriPermission(Uri.parse(it),flag)}}
    }
    return photos
}

private fun decode(source:ImageDecoder.Source):ImageBitmap =
    ImageDecoder.decodeBitmap(source){decoder,info,_->
        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        val w=info.size.width
        val h=info.size.height
        val scale=minOf(1.0,2560.0/maxOf(w,h))
        decoder.setTargetSize((w*scale).toInt().coerceAtLeast(1),(h*scale).toInt().coerceAtLeast(1))
    }.asImageBitmap()

@Composable
fun albumImage(context:Context,photos:List<String>,minutes:Int):ImageBitmap?{
    var photo by remember{mutableStateOf<ImageBitmap?>(null)}
    LaunchedEffect(photos,minutes){
        if(photos.isEmpty()){photo=null;return@LaunchedEffect}
        var i=0
        while(isActive){
            var current:ImageBitmap?=null
            for(attempt in photos.indices){
                val uri=Uri.parse(photos[i])
                i=(i+1)%photos.size
                current=withContext(Dispatchers.IO){runCatching{
                    decode(ImageDecoder.createSource(context.contentResolver,uri))
                }.getOrNull()}
                if(current!=null)break
            }
            photo=current
            if(photos.size==1 || current==null) break
            delay(minutes*60000L)
        }
    }
    return photo
}
