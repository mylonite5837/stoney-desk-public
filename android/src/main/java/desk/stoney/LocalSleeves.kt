package desk.stoney

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.util.Size
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal fun sleeveCenter(ids:List<Long>,songs:List<String?>,active:Long?,media:String?):Int {
    if(ids.size!=songs.size || ids.isEmpty() || -1L in ids || ids.toSet().size!=ids.size)return -1
    val byQueue=ids.indexOfFirst{it==active}
    if(byQueue>=0 && (media.isNullOrBlank() || songs[byQueue].isNullOrBlank() || songs[byQueue]==media))return byQueue
    if(media.isNullOrBlank())return -1
    return songs.indices.singleOrNull{songs[it]==media}?:-1
}
internal fun songNumber(value:String?):String? {
    val id=value?.trim()?.lowercase()?:return null
    return Regex("""(?:(?:music|song|track|netease|cloudmusic|audio)[_:/#-]+)*(\d{1,18})""")
        .matchEntire(id)?.groupValues?.get(1)
        ?:Regex("""(?:[?&](?:songid|trackid|musicid)=|/song/)(\d{1,18})(?:[&#/?]|$)""")
            .find(id)?.groupValues?.get(1)
}

private fun clean(value:String)=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC)
    .lowercase().replace(Regex("""[\s\p{Z}\u200b\uFEFF]+"""),"")
internal data class SleeveTrack(val id:String?, val name:String, val subtitle:String)
internal data class Located(val index:Int,val how:String)
internal fun locateTrack(rows:List<SleeveTrack>,media:String?,titles:List<String>,artist:String):Located {
    val number=songNumber(media)
    val title=titles.map(::clean).filter{it.isNotEmpty()}.toSet()
    val who=clean(artist)
    val ids=rows.indices.filter{number!=null && songNumber(rows[it].id)==number}
    if(ids.size==1)return Located(ids.first(),"标准化歌曲编号")
    val names=rows.indices.filter { i->
        val name=clean(rows[i].name)
        name in title || title.any{t->who.isNotEmpty() && listOf("-","–","—","·","|").any{
            name==t+it+who || name==who+it+t
        }}
    }
    val matches=names.filter{i->
        val sub=clean(rows[i].subtitle)
        who.isNotEmpty() && (sub==who || listOf("-","–","—","·","|","/","、",",","&").any{
            sub.startsWith(who+it) || sub.endsWith(it+who)
        })
    }
    if(matches.size==1)return Located(matches.first(),"歌名与歌手")
    if(names.size==1)return Located(names.first(),"唯一歌名")
    return Located(-1,if(names.size>1)"多首同名歌曲" else "队列中未匹配到当前歌曲")
}
internal fun List<MediaSession.QueueItem>.locate(state:PlaybackState?,fields:MediaMetadata?):Located{
    val media=fields?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
    val index=sleeveCenter(map{it.queueId},map{it.description.mediaId},state?.activeQueueItemId,media)
    if(index>=0)return Located(index,if(get(index).queueId==state?.activeQueueItemId)"队列编号" else "歌曲标识")
    val titles=listOfNotNull(fields?.getString(MediaMetadata.METADATA_KEY_TITLE),
        fields?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))
    return locateTrack(map{SleeveTrack(it.description.mediaId,it.description.title?.toString().orEmpty(),
        it.description.subtitle?.toString().orEmpty())},media,titles,fields?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty())
}
internal fun List<MediaSession.QueueItem>.center(state:PlaybackState?,fields:MediaMetadata?)=locate(state,fields).index

internal fun albumUrl(raw:String)=raw.toHttpUrlOrNull()?.takeIf {
    (it.host.endsWith(".music.126.net") || it.host=="music.126.net" || it.host=="music.163.com") &&
        it.username.isEmpty() && it.password.isEmpty() && it.port==(if(it.isHttps)443 else 80)
}?.newBuilder()?.scheme("https")?.port(443)?.fragment(null)?.build()

private val artworkClient by lazy {
    OkHttpClient.Builder().callTimeout(5,TimeUnit.SECONDS).followRedirects(false)
        .followSslRedirects(false).retryOnConnectionFailure(false).build()
}
private fun fetchBytes(url:okhttp3.HttpUrl,limit:Int):ByteArray?=runCatching{
    val request=Request.Builder().url(url).header("Referer","https://music.163.com/").build()
    artworkClient.newCall(request).execute().use { r->
        val body=checkNotNull(r.body)
        require(r.isSuccessful && body.contentLength()<=limit && !body.source().request(limit+1L))
        body.bytes()
    }
}.getOrNull()

internal fun sleeveBitmap(app:Context,uri:Uri?,mediaId:String?,title:String):Bitmap? {
    if(uri?.scheme=="content"){
        runCatching{app.contentResolver.loadThumbnail(uri,Size(300,300),null)}.getOrNull()?.let{return it}
        runCatching{app.contentResolver.openInputStream(uri)?.use{stream->
            val buf=java.io.ByteArrayOutputStream()
            val block=ByteArray(16384)
            while(true){
                val n=stream.read(block)
                if(n<=0)break
                require(buf.size()+n<=4194304)
                buf.write(block,0,n)
            }
            decodeSleeve(buf.toByteArray())
        }}.getOrNull()?.let{return it}
    }
    val direct=albumUrl(uri?.toString().orEmpty())
    if(direct!=null){
        val small=if(direct.host.endsWith(".music.126.net") && direct.query==null)
            direct.newBuilder().addQueryParameter("param","360y360").build() else direct
        fetchBytes(small,4194304)?.let{decodeSleeve(it)}?.let{return it}
    }
    val number=songNumber(mediaId)?:return null
    return runCatching{
        val query=checkNotNull(albumUrl("https://music.163.com/api/song/detail/?id=$number&ids=%5B$number%5D"))
        val response=checkNotNull(fetchBytes(query,262144))
        val row=org.json.JSONObject(String(response,Charsets.UTF_8)).getJSONArray("songs").getJSONObject(0)
        require(row.optString("id")==number && clean(row.optString("name"))==clean(title) && title.isNotBlank())
        val album=row.optJSONObject("album")?:row.getJSONObject("al")
        val cover=checkNotNull(albumUrl(album.getString("picUrl"))).newBuilder().setQueryParameter("param","360y360").build()
        decodeSleeve(checkNotNull(fetchBytes(cover,4194304)))
    }.getOrNull()
}
private fun decodeSleeve(bytes:ByteArray):Bitmap?=runCatching{
    val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
    require(opts.outWidth in 1..8192 && opts.outHeight in 1..8192)
    opts.inJustDecodeBounds=false
    opts.inSampleSize=1
    while(maxOf(opts.outWidth,opts.outHeight)/opts.inSampleSize>480)opts.inSampleSize*=2
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
}.getOrNull()
