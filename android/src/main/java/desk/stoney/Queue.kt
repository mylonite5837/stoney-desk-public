package desk.stoney

import androidx.compose.ui.graphics.ImageBitmap
import kotlin.math.abs

/** Identity includes the absolute queue position: a track can occur more than once. */
data class QueueItem(val index:Int,val trackId:String,val title:String,val artist:String,
                     val image:ImageBitmap?=null)
data class QueueWindow(val index:Int,val total:Int,val tag:String,val tracks:List<QueueItem>,val pivot:Int=index)

internal fun Song.pick(index:Double?):Command? {
    if(version<3||index==null||!index.isFinite()||index.toInt().toDouble()!=index)return null
    val target=index.toInt()
    if(target !in 0 until queueLength||target==queueIndex)return null
    val id=queue.firstOrNull{it.index==target}?.trackId?.takeIf{it.isNotBlank()}?:return null
    return Command("play-at",index,id)
}

// A second request may finish during state polling. Do not overwrite a newer
// queue with the old list captured at the start of a network call.
internal fun Song.keepNeighbours(previous:Song):Song{
    if(version<3 || queueIndex !in 0 until queueLength || trackId.isEmpty())return this
    val old=previous.queue
    if(old.none{it.index==queueIndex&&it.trackId==trackId})return this
    val window=old.filter { it.index in 0 until queueLength && (previous.queueIndex==queueIndex || abs(it.index-queueIndex)<=24) }
    return copy(queue=window.map { item->
        if(item.index==previous.queueIndex && item.trackId==previous.trackId && previous.image!=null)
            item.copy(image=previous.image) else item
    })
}

internal fun Song.withWindow(data:QueueWindow):Song{
    if(data.index!=queueIndex||data.total!=queueLength||data.tracks.size !in 1..50 ||
        data.tracks.distinctBy{it.index}.size!=data.tracks.size ||
        data.tracks.any{it.index !in 0 until data.total||(it.index!=queueIndex && abs(it.index-data.pivot)>24)||it.trackId.isBlank()}||
        data.tracks.none{it.index==queueIndex&&it.trackId==trackId})return this
    val updated=data.tracks.map{item->
        val cached=queue.find{it.index==item.index&&it.trackId==item.trackId}
        if(item.image==null&&cached?.image!=null)item.copy(image=cached.image) else item
    }
    return copy(queue=updated.sortedBy{it.index})
}

internal fun weatherEffect(setting:String,weather:Weather?):String=when(setting){
    "auto"->when(weather?.symbol){"snow"->"snow";"rain","storm"->"rain";else->"off"}
    "rain","snow"->setting
    else->"off"
}
