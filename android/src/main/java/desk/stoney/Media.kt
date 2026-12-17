package desk.stoney

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import androidx.compose.ui.graphics.*
import org.json.JSONObject

val defaultColors=listOf(Color(0xff4555cc),Color(0xffbc658f),Color(0xff163eac))
data class Song(val title:String="",val artist:String="",val playing:Boolean=false,
    val image:ImageBitmap?=null,val position:Double=0.0,val duration:Double=0.0,
    val volume:Double=0.0,val trackId:String="",
    val version:Int=1,val tag:String="",val colors:List<Color> = defaultColors,
    val sampled:Long=SystemClock.elapsedRealtime(),val queueIndex:Int=-1,
    val queueLength:Int=0,val queue:List<QueueItem> = emptyList(),
    val local:Boolean=false,val seekable:Boolean=true)

fun Song.progressNow():Double{
    val t=position+if(playing)(SystemClock.elapsedRealtime()-sampled)/1000.0 else 0.0
    return if(duration>0)t.coerceIn(0.0,duration) else t.coerceAtLeast(0.0)
}
data class Lyric(val time:Double,val text:String,val translation:String)
data class Command(val name:String,val value:Double?=null,val expected:String?=null)
data class Connection(val url:String,val pin:String){
    override fun toString()="媒体连接"
}

private fun request(conn:Connection,command:Command,tag:String="")=lanRequest(conn,command,tag)

private fun JSONObject.field(k:String)=if(isNull(k)) "" else optString(k)
private fun JSONObject.number(k:String)=optDouble(k,0.0).takeIf{it.isFinite() && it>=0}?:0.0

// Robust averages from three overlapping horizontal bands, with some extra
// weight for chromatic pixels. Work only when the player supplies new cover art.
internal fun lightBands(image:Bitmap):List<Color>{
    val sample=Bitmap.createScaledBitmap(image,24,24,true)
    return (0..2).map{ i->
        var r=0f; var g=0f; var b=0f; var total=0f
        for(y in maxOf(0,i*8-2)..minOf(23,i*8+9))for(x in 0..23){
            val c=Color(sample.getPixel(x,y))
            val w=c.alpha*(.12f+maxOf(c.red,c.green,c.blue)-minOf(c.red,c.green,c.blue))
            r+=w*c.red;g+=w*c.green;b+=w*c.blue;total+=w
        }
        if(total<=0f)defaultColors[i] else{
            val hsv=FloatArray(3)
            android.graphics.Color.RGBToHSV((r/total*255).toInt(),(g/total*255).toInt(),(b/total*255).toInt(),hsv)
            val gain=listOf(.77f,1.05f,.56f)[i]
            val c=Color.hsv(hsv[0],(hsv[1]*1.24f).coerceIn(.05f,.78f),
                (hsv[2]*gain+.08f).coerceIn(.22f,.72f))
            lerp(c,Color(0xff151a39),.11f)
        }
    }
}

fun query(conn:Connection,action:Command,old:Song):Song{
    val data=request(conn,action,old.tag)
    var cover=old.image
    var colors=old.colors
    if(data.has("tag")){
        cover=null
        colors=defaultColors
        val encoded=data.field("cover").substringAfter(',',"")
        if(encoded.isNotEmpty())runCatching{
            val raw=Base64.decode(encoded,Base64.DEFAULT)
            val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true;inSampleSize=1}
            BitmapFactory.decodeByteArray(raw,0,raw.size,opts)
            while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize>1152)opts.inSampleSize*=2
            opts.inJustDecodeBounds=false
            val bitmap=checkNotNull(BitmapFactory.decodeByteArray(raw,0,raw.size,opts))
            colors=lightBands(bitmap)
            cover=bitmap.asImageBitmap()
        }
    }
    return Song(data.field("title"),data.field("artist"),data.optBoolean("playing"),cover,
        data.number("position"),data.number("duration"),data.number("volume").coerceAtMost(1.0),
        data.field("trackId").ifEmpty{data.field("title")+"|"+data.field("artist")},
        data.optInt("version",1),data.optString("tag",old.tag),colors,
        queueIndex=data.optInt("queueIndex",-1),queueLength=data.optInt("queueLength",0))
}

private fun thumbnail(data:String):ImageBitmap?=runCatching {
    require(data.length in 32..1500000 && data.startsWith("data:image/"))
    val raw=Base64.decode(data.substringAfter(',',""),Base64.DEFAULT)
    val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true;inSampleSize=1}
    BitmapFactory.decodeByteArray(raw,0,raw.size,opts)
    require(opts.outWidth in 1..4096 && opts.outHeight in 1..4096)
    while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize>512)opts.inSampleSize*=2
    opts.inJustDecodeBounds=false
    BitmapFactory.decodeByteArray(raw,0,raw.size,opts)?.asImageBitmap()
}.getOrNull()

fun queueWindow(conn:Connection,tag:String,pivot:Int):QueueWindow?{
    val result=request(conn,Command("queue",pivot.toDouble()),tag)
    val tracks=result.optJSONArray("tracks")?:return null
    check(tracks.length() in 0..50)
    val items=(0 until tracks.length()).map{
        val obj=tracks.getJSONObject(it)
        QueueItem(obj.getInt("index"),obj.getString("trackId"),obj.field("title"),
            obj.field("artist"),obj.field("cover").takeIf{cover->cover.isNotBlank()}?.let(::thumbnail))
    }
    return QueueWindow(result.getInt("index"),result.getInt("total"),result.field("tag"),items,pivot)
}

fun getLyrics(conn:Connection,id:String):List<Lyric>{
    val data=request(conn,Command("lyrics"))
    if(id!=data.field("trackId"))return emptyList()
    val lines=data.getJSONArray("lines")
    return (0 until lines.length()).map{i->
        val line=lines.getJSONObject(i)
        Lyric(line.optDouble("time",-1.0),line.field("text"),line.field("translation"))
    }
}

data class Weather(val temp:Int,val symbol:String,val label:String)
