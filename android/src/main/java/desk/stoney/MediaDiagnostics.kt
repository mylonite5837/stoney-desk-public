package desk.stoney

import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.service.media.MediaBrowserService

private const val FAILED = "读取失败"

private fun Boolean.yesNo()=if(this)"是" else "否"

@Suppress("DEPRECATION")
private fun PackageManager.versionLabel(pkg:String)=runCatching {
    val info=getPackageInfo(pkg,0)
    // Only include a numeric release version in the report.
    info.versionName?.let { Regex("""^\d+(?:\.\d+){1,4}""").find(it)?.value } ?: "版本号 ${info.longVersionCode}"
}.getOrNull()

@Suppress("DEPRECATION")
private fun PackageManager.libraryServices()=runCatching {
    val services = listOf(MediaBrowserService.SERVICE_INTERFACE,"androidx.media3.session.MediaLibraryService")
        .flatMap { queryIntentServices(Intent(it).setPackage(CLOUD_MUSIC),0) }
        .mapNotNull { it.serviceInfo }
        .filter { it.packageName==CLOUD_MUSIC && it.exported }
        .distinctBy { it.name }
    if(services.isEmpty())"未发现公开入口" else "${services.size} 个公开入口"
}.getOrDefault(FAILED)

private fun MediaDescription?.artSource():String = when {
    this==null -> "无"
    iconBitmap!=null -> "内嵌图片"
    iconUri==null -> "无"
    iconUri?.scheme==ContentResolver.SCHEME_CONTENT -> "内容地址"
    iconUri?.scheme in listOf("http","https") -> "网络地址"
    else -> "其他地址"
}

private fun PlaybackState?.stateLabel()=when(this?.state) {
    null -> "未提供"
    PlaybackState.STATE_PLAYING -> "播放中"
    PlaybackState.STATE_PAUSED -> "已暂停"
    PlaybackState.STATE_STOPPED -> "已停止"
    PlaybackState.STATE_BUFFERING -> "缓冲中"
    PlaybackState.STATE_ERROR -> "播放出错"
    PlaybackState.STATE_NONE -> "空闲"
    else -> "切换中"
}

private fun Int.matchLabel()=when {
    this<0 -> "无匹配"
    else -> "第 ${this+1} 项"
}

private fun List<MediaSession.QueueItem>.matchCountLabel(known:Boolean, match:(MediaDescription)->Boolean):String {
    if(!known)return "当前曲目未提供"
    val indices=this.indices.filter { match(get(it).description) }
    return if(indices.size>1)"${indices.size} 项匹配" else (indices.firstOrNull()?:-1).matchLabel()
}

// One explicitly requested, read-only snapshot. Never inspect other players,
// issue transport commands, open a URI or retain raw metadata after this call.
internal fun readMediaReport(app:Context,token:MediaSession.Token?,song:Song):MediaReport {
    val pm=app.packageManager
    val component=ComponentName(app,DeskListener::class.java)
    val version=pm.versionLabel(CLOUD_MUSIC)
    val permission=runCatching {
        app.getSystemService(NotificationManager::class.java)?.isNotificationListenerAccessGranted(component)
    }.getOrNull()
    val connection=mutableListOf(
        "桌面版本" to (pm.versionLabel(app.packageName)?:"未知"),
        "系统版本" to "Android ${Build.VERSION.RELEASE}",
        "网易云音乐" to (version?:"未检测到"),
        "通知使用权" to when(permission){true->"已允许";false->"未允许";null->FAILED},
        "媒体库服务" to pm.libraryServices()
    )
    fun stop(headline:String,detail:String)=MediaReport(headline,detail,listOf("本地连接" to connection))
    if(version==null && pm.getLaunchIntentForPackage(CLOUD_MUSIC)==null)
        return stop("未检测到网易云音乐","请确认已安装网易云音乐，并在平板上播放一首歌后再测。")
    if(permission!=true)return stop(if(permission==null)"无法确认通知使用权" else "尚未允许通知使用权",
        "关闭诊断页，在「媒体连接」中检查通知使用权，再回到这里检测。")
    val sessions=runCatching {
        checkNotNull(app.getSystemService(MediaSessionManager::class.java))
            .getActiveSessions(component).filter { it.packageName==CLOUD_MUSIC }
    }.getOrElse {return stop("无法读取媒体会话","请检查系统通知使用权，确认网易云音乐正在播放后再测。")}
    connection += "网易云会话" to "${sessions.size} 个"
    val selected=sessions.firstOrNull{it.sessionToken==token}
        ?:sessions.firstOrNull{runCatching{it.playbackState?.state==PlaybackState.STATE_PLAYING}.getOrDefault(false)}
        ?:sessions.firstOrNull()
        ?:return stop("没有活动的网易云会话","请在平板的网易云音乐里播放歌单中间的一首歌，再回到这里检测。")
    return runCatching { inspectPlayer(selected,selected.sessionToken==token,song,connection) }
        .getOrElse {stop("媒体数据暂时不可用","请等待歌曲切换完成后重新检测。")}
}

private fun inspectPlayer(player:MediaController, same:Boolean, song:Song, connection:List<Pair<String,String>>):MediaReport {
    val playback=runCatching{player.playbackState}
    val state=playback.getOrNull()
    val metaResult=runCatching{player.metadata}
    val meta=metaResult.getOrNull()
    val raw=runCatching{player.queue}
    val received=raw.getOrNull()
    val queue=received.orEmpty()
    val missing=MediaSession.QueueItem.UNKNOWN_ID.toLong()
    val active=state?.activeQueueItemId?:missing
    val ids=queue.map{it.queueId}
    val invalid=ids.count{it==missing}
    val duplicates=ids.size-ids.toSet().size
    val location=queue.locate(state,meta)
    val index=location.index
    val unique=index>=0
    fun supports(flag:Long)=((state?.actions?:0L) and flag)!=0L
    fun action(flag:Long)=if(state==null)"未知" else if(supports(flag))"支持" else "未声明"
    val jump=supports(PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM)
    val adjacent=if(!unique)emptyList() else
        (maxOf(index-2,0)..minOf(index+2,queue.lastIndex)).filter{it!=index}
    val prepared=if(!same) emptyList() else song.queue.filter{it.index in adjacent}
    val loaded=prepared.count{it.image!=null}
    val consistent=unique && song.queueIndex==index && song.queueLength==queue.size &&
        prepared.map{it.index}==adjacent && song.queue.all{item->
            queue.getOrNull(item.index)?.key()==item.trackId
        }
    val verdict=assessQueue(QueueEvidence(received?.size, raw.isFailure, state!=null, jump,
        active!=missing || unique,index,invalid,duplicates,same,prepared.size,loaded,consistent))
    val mediaId=meta?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.takeIf{it.isNotBlank()}
    val title=meta?.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim()?.takeIf{it.isNotEmpty()}
    val artist=meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.trim()?.takeIf{it.isNotEmpty()}
    val queueRows=mutableListOf(
        "原始播放队列" to when {
            raw.isFailure -> FAILED
            received==null -> "未提供（空值）"
            queue.isEmpty() -> "空列表（0 首）"
            else -> "${queue.size} 首"
        },
        "当前队列编号" to when {
            state==null -> "未知"
            active==missing -> "未提供"
            queue.isEmpty() -> "有，无法匹配"
            ids.count{it==active}>1 -> "重复匹配"
            else -> ids.indexOf(active).matchLabel()
        }
    )
    if(queue.isNotEmpty()) {
        queueRows += "桌面定位" to if(index<0)location.how else "${location.how} · 第 ${index+1} 项"
        queueRows += "无效 / 重复编号" to "$invalid / $duplicates"
        queueRows += "按歌曲标识匹配" to queue.matchCountLabel(mediaId!=null){it.mediaId==mediaId}
        queueRows += "按歌名与歌手匹配" to queue.matchCountLabel(title!=null && artist!=null){
            it.title?.toString()?.trim()==title && it.subtitle?.toString()?.trim()==artist
        }
    }
    val actions=listOf(
        "播放状态" to if(playback.isFailure) FAILED else state.stateLabel(),
        "按曲目跳转" to action(PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM),
        "上一首 / 下一首" to listOf(PlaybackState.ACTION_SKIP_TO_PREVIOUS,PlaybackState.ACTION_SKIP_TO_NEXT)
            .joinToString(" / "){action(it)},
        "进度调节" to action(PlaybackState.ACTION_SEEK_TO),
        "自定义操作" to (state?.customActions?.size?.toString()?:"未知")
    )
    val source=if(metaResult.isFailure)FAILED else meta?.description.artSource()
    val covers=mutableListOf(
        "曲目信息中的封面" to source,
        "桌面已加载当前封面" to if(same)(song.image!=null).yesNo() else "未同步",
        "队列内附图 / 地址" to if(queue.isEmpty())"无可查条目" else
            "${queue.count{it.description.iconBitmap!=null}} / ${queue.count{it.description.iconUri!=null}}",
        "相邻曲目（前 / 后）" to if(!unique)"无法定位" else "${adjacent.count{it<index}} / ${adjacent.count{it>index}}",
        "可浏览曲目 / 已加载图片" to "${song.queue.size} / ${song.queue.count{it.image!=null}}",
        "侧边唱片 / 已加载图片" to if(same)"${prepared.size} / $loaded" else "未同步"
    )
    if(queue.isNotEmpty()) {
        covers += (if(adjacent.isEmpty())"队列封面来源" else "相邻封面来源") to adjacent.ifEmpty{queue.indices.toList()}.map{queue[it].description.artSource()}
            .groupingBy{it}.eachCount().entries.joinToString("、"){"${it.key} × ${it.value}"}
    }
    val fields=listOf(
        "播放器与桌面会话一致" to same.yesNo(),
        "曲目信息字段" to if(metaResult.isFailure)FAILED else "${meta?.keySet()?.size?:0} 个",
        "歌曲标识" to if(metaResult.isFailure)FAILED else if(mediaId!=null)"有" else "无",
        "会话扩展字段" to runCatching{"${player.extras?.size()?:0} 个"}.getOrDefault(FAILED),
        "播放扩展字段" to runCatching{"${state?.extras?.size()?:0} 个"}.getOrDefault(FAILED)
    )
    return MediaReport(verdict.headline, verdict.detail,listOf("播放队列" to queueRows,
        "控制能力" to actions, "唱片与封面" to covers, "会话字段" to fields,"本地连接" to connection),verdict.success)
}
