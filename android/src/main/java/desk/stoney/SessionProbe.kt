package desk.stoney

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

internal data class TrackSample(val changes:Int,val section:DiagnosticSectionData,val ended:Boolean=false)

// A probe must never switch to a different session, even if the same app owns it.
private fun activePlayer(app:Context,token:MediaSession.Token?):MediaController? {
    if(token==null)return null
    return runCatching {
        app.getSystemService(MediaSessionManager::class.java)
            ?.getActiveSessions(ComponentName(app,DeskListener::class.java))
            ?.firstOrNull{it.sessionToken==token && it.packageName==CLOUD_MUSIC}
    }.getOrNull()
}

// Emit fixed category names only. The player may include private text in any label,
// action name or extension key. A keyword is a hint, never a command to invoke.
internal fun probeCategory(input:String):String {
    val key=input.take(512).lowercase().replace("_","").replace("-","")
    fun matches(vararg terms:String)=terms.any{it in key}
    return when {
        matches("queue","播放列表","播放队列","待播") -> "播放队列"
        matches("playlist","songlist","tracklist","歌单") -> "歌单"
        matches("previous","previoustrack","prevsong","上一首","上一曲") -> "上一曲"
        matches("nextsong","nexttrack","skiptonext","下一首","下一曲") -> "下一曲"
        matches("shuffle","随机") -> "随机播放"
        matches("repeat","loop","循环") -> "循环播放"
        matches("playmode","播放模式","心动模式") -> "播放模式"
        matches("lyric","歌词") -> "歌词"
        matches("dislike","不喜欢","不感兴趣") -> "不喜欢"
        matches("favorite","favourite","like","收藏","喜欢","红心") -> "喜欢或收藏"
        matches("comment","评论") -> "评论"
        matches("download","下载") -> "下载"
        matches("share","分享") -> "分享"
        matches("session.token","sessiontoken","extrabinder") -> "会话连接"
        matches("mediaid","songid","trackid") -> "曲目标识"
        matches("albumart","artwork","cover","封面") -> "封面"
        else -> "未知"
    }
}

private val standardFields=mapOf(
    "TITLE" to "歌名", "ARTIST" to "歌手", "ALBUM" to "专辑", "ALBUM_ARTIST" to "专辑艺人",
    "MEDIA_ID" to "歌曲标识", "MEDIA_URI" to "媒体地址", "DURATION" to "时长",
    "ART" to "插图", "ART_URI" to "插图地址", "ALBUM_ART" to "专辑封面",
    "ALBUM_ART_URI" to "封面地址", "DISPLAY_TITLE" to "展示标题",
    "DISPLAY_SUBTITLE" to "副标题", "DISPLAY_DESCRIPTION" to "描述",
    "DISPLAY_ICON" to "展示图标", "DISPLAY_ICON_URI" to "图标地址",
    "TRACK_NUMBER" to "专辑曲序", "NUM_TRACKS" to "专辑曲数", "DISC_NUMBER" to "碟号",
    "YEAR" to "年份", "GENRE" to "风格", "DATE" to "日期", "COMPOSER" to "作曲",
    "WRITER" to "作词", "AUTHOR" to "作者", "COMPILATION" to "合辑",
    "RATING" to "评分", "USER_RATING" to "用户评分", "BT_FOLDER_TYPE" to "蓝牙目录类型",
    "ADVERTISEMENT" to "广告标记", "DOWNLOAD_STATUS" to "下载状态"
)
private fun metadataLabel(key:String)=standardFields[key.removePrefix("android.media.metadata.")]?:probeCategory(key)

@Suppress("DEPRECATION")
private fun Bundle.shape(key:String)=runCatching {
    when(get(key)) {
        null -> "空值"
        is Number -> "数值"
        is Boolean -> "开关"
        is CharSequence -> "文本"
        is Bundle -> "字段组"
        is Array<*>, is List<*>, is IntArray, is LongArray -> "列表"
        else -> "其他类型"
    }
}.getOrDefault("未知类型")

private fun extensionRows(name:String,bundle:Bundle?):List<Pair<String,String>> = runCatching {
    val keys=bundle?.keySet()?.sorted().orEmpty()
    buildList {
        add(name to "${keys.size} 个字段")
        keys.take(24).forEachIndexed { i,key ->
            add("$name ${i+1}" to "${probeCategory(key)} · ${bundle?.shape(key)}")
        }
    }
}.getOrElse {listOf(name to "无法读取")}

internal fun inspectMediaFields(app:Context,token:MediaSession.Token?):List<DiagnosticSectionData> {
    val player=activePlayer(app,token)
        ?:return listOf("会话详情" to listOf("状态" to "原会话不可用，请重新检测"))
    val state=runCatching{player.playbackState}.getOrNull()
    val actions=runCatching {
        val native=state?.customActions.orEmpty()
        buildList {
            add("操作数量" to if(state==null)"无播放状态" else "${native.size} 个")
            native.take(24).forEachIndexed{i,a->
                add("操作 ${i+1}" to probeCategory(a.action.take(240)+" "+a.name.toString().take(240)))
            }
        }
    }.getOrElse {listOf("操作" to "无法读取")}
    val fields=runCatching {
        val keys=player.metadata?.keySet()?.sorted().orEmpty()
        buildList {
            add("字段数量" to "${keys.size} 个")
            keys.take(32).forEachIndexed{i,key-> add("字段 ${i+1}" to metadataLabel(key)) }
        }
    }.getOrElse {listOf("曲目信息" to "无法读取")}
    val extensions=runCatching{extensionRows("会话",player.extras)}.getOrElse{listOf("会话" to "无法读取")}+
        extensionRows("播放",state?.extras)
    return listOf("自定义操作（按名称推测）" to actions, "扩展字段（按名称推测）" to extensions,
        "曲目信息（仅字段类别）" to fields)
}

// Use IDs for identity when available. Ignore incomplete updates and artwork-only
// changes; title matching is a fallback only when both records have no ID.
internal fun probeSongChanged(lastId:String?,id:String?,lastTitle:String?,title:String?):Boolean =
    if(!lastId.isNullOrBlank() && !id.isNullOrBlank())lastId!=id
    else lastId.isNullOrBlank() && id.isNullOrBlank() &&
        !lastTitle.isNullOrBlank() && !title.isNullOrBlank() && lastTitle!=title

private class ChangeMonitor {
    var count=0
        private set
    private var id:String?=null
    private var title:String?=null
    private var artist:String?=null
    private var duration:Long?=null
    private var fields:Set<String>?=null
    private var actions:List<String>?=null
    private var extras:Set<String>?=null
    private var playbackExtras:Set<String>?=null
    private var currentQueueId:Long?=null
    private var queueSize:Int?=null
    private var hadQueue=false
    private val changed=linkedSetOf<String>()
    fun meta(m:MediaMetadata?) {
        m?:return
        val nowId=m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.takeIf{it.isNotBlank()}
        val nowTitle=m.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf{it.isNotBlank()}
        val nowArtist=m.getString(MediaMetadata.METADATA_KEY_ARTIST)
        val nowDuration=m.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val nowFields=m.keySet().toSet()
        if(probeSongChanged(id,nowId,title,nowTitle))count++
        if(fields!=null) {
            if(nowId!=null && id!=null && nowId!=id)changed+="标识"
            if(nowTitle!=null && title!=null && nowTitle!=title)changed+="歌名"
            if(nowArtist!=artist)changed+="歌手"
            if(nowDuration!=duration)changed+="时长"
            if(nowFields!=fields)changed+="曲目字段集合"
        }
        if(nowId!=null)id=nowId
        if(nowTitle!=null)title=nowTitle
        artist=nowArtist
        duration=nowDuration
        fields=nowFields
    }
    fun state(s:PlaybackState?) {
        s?:return
        val names=s.customActions.orEmpty().map{it.action}
        val keys=s.extras?.keySet()?.toSet().orEmpty()
        if(actions!=null && actions!=names)changed+="操作列表"
        if(playbackExtras!=null && playbackExtras!=keys)changed+="播放字段集合"
        if(currentQueueId!=null && currentQueueId!=s.activeQueueItemId)changed+="当前编号"
        actions=names
        playbackExtras=keys
        currentQueueId=s.activeQueueItemId
    }
    fun extensions(b:Bundle?) {
        val keys=b?.keySet()?.toSet().orEmpty()
        if(extras!=null && extras!=keys)changed+="会话字段集合"
        extras=keys
    }
    fun queue(items:List<MediaSession.QueueItem>?) {
        val n=items?.size?:0
        if(queueSize!=null && queueSize!=n)changed+="队列长度"
        if(n>0)hadQueue=true
        queueSize=n
    }
    fun sample(reason:String?=null)=TrackSample(count,"切歌跟踪" to buildList {
        if(reason!=null)add("状态" to reason)
        add("识别依据" to when {id!=null -> "歌曲标识";title!=null -> "歌名（估计）";else -> "未获得"})
        add("记录到的切歌" to "$count 次")
        add("曾有非空队列" to if(hadQueue)"是" else "否")
        add("最近队列" to (queueSize?.let{"$it 首"}?:"未知"))
        add("变化项" to changed.joinToString("、").ifEmpty{"暂无"})
    },reason!=null)
}

// All snapshots and callbacks run serially on the private handler. Cancellation,
// timeout and destruction all use the same unregister path. No polling.
internal fun trackMediaChanges(app:Context,token:MediaSession.Token?):Flow<TrackSample> = callbackFlow<TrackSample> {
    val monitor=ChangeMonitor()
    val player=activePlayer(app,token)
    if(player==null) {
        trySend(monitor.sample("原会话不可用，请重新检测"))
        close()
        return@callbackFlow
    }
    val worker=HandlerThread("DeskSessionProbe").apply{start()}
    val handler=Handler(worker.looper)
    fun end(reason:String) {
        trySend(monitor.sample(reason))
        close()
    }
    fun report(block:()->Unit) {
        try {
            block()
            trySend(monitor.sample())
        } catch (_:Exception) {
            end("媒体数据暂时不可用")
        }
    }
    val cb=object:MediaController.Callback(){
        override fun onMetadataChanged(metadata:MediaMetadata?)=report{monitor.meta(metadata)}
        override fun onPlaybackStateChanged(state:PlaybackState?)=report{monitor.state(state)}
        override fun onQueueChanged(queue:MutableList<MediaSession.QueueItem>?)=report{monitor.queue(queue)}
        override fun onExtrasChanged(extras:Bundle?)=report{monitor.extensions(extras)}
        override fun onSessionDestroyed()=end("原会话已结束")
    }
    handler.post {
        report {
            player.registerCallback(cb,handler)
            monitor.meta(player.metadata)
            monitor.state(player.playbackState)
            monitor.queue(player.queue)
            monitor.extensions(player.extras)
        }
    }
    awaitClose {
        handler.post {
            runCatching{player.unregisterCallback(cb)}
            worker.quitSafely()
        }
    }
}.distinctUntilChanged().flowOn(Dispatchers.IO)
