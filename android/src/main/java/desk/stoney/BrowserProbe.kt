package desk.stoney

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.browse.MediaBrowser.MediaItem
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.service.media.MediaBrowserService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

private const val PROBE_PAGE = 64
private const val CONNECTION_TITLE = "媒体库连接"
private const val DIRECTORY_TITLE = "媒体库目录"

@Suppress("DEPRECATION")
private fun PackageManager.probeServices(action:String) =
    queryIntentServices(Intent(action).setPackage(CLOUD_MUSIC),0)
        .mapNotNull { it.serviceInfo }
        .filter { it.exported && it.enabled && it.packageName==CLOUD_MUSIC }
        .map { ComponentName(CLOUD_MUSIC,it.name) }.distinct()

private fun failedProbe(reason:String):List<DiagnosticSectionData> =
    listOf(CONNECTION_TITLE to listOf("连接状态" to reason))

// MediaBrowser is bound to its creating looper. Connect, subscribe and release
// on Main. Inspect the session over Binder on IO, without sending commands.
internal suspend fun probeMediaBrowser(app:Context, token:MediaSession.Token?):List<DiagnosticSectionData> =
    withContext(Dispatchers.Main.immediate) {
        var partial:DiagnosticSectionData?=null
        try {
            withTimeoutOrNull(5000L) {
                val services=withContext(Dispatchers.IO) {
                    val pm=app.packageManager
                    val standard=pm.probeServices(MediaBrowserService.SERVICE_INTERFACE)
                    standard to (standard.isEmpty() &&
                        pm.probeServices("androidx.media3.session.MediaLibraryService").isNotEmpty())
                }
                val component=services.first.firstOrNull()
                    ?:return@withTimeoutOrNull failedProbe(if(services.second)"仅提供新版媒体库接口" else "未发现公开入口")
                val connected=CompletableDeferred<Boolean>()
                val browser=MediaBrowser(app,component,object:MediaBrowser.ConnectionCallback(){
                    override fun onConnected(){connected.complete(true)}
                    override fun onConnectionFailed(){connected.complete(false)}
                    override fun onConnectionSuspended(){connected.complete(false)}
                },null)
                try {
                    browser.connect()
                    if(!connected.await() || !browser.isConnected)
                        return@withTimeoutOrNull failedProbe("连接失败或被拒绝")
                    val browserToken=browser.sessionToken
                    val facts=withContext(Dispatchers.IO){browserFacts(app,browserToken,token)}
                        ?:return@withTimeoutOrNull failedProbe("服务返回了其他应用的会话")
                    val connection=CONNECTION_TITLE to facts.first
                    partial=connection
                    val catalogue=browseSample(browser,facts.second)
                    listOf(connection, DIRECTORY_TITLE to catalogue)
                } finally {
                    runCatching{browser.disconnect()}
                }
            } ?: partial?.let{listOf(it,DIRECTORY_TITLE to listOf("读取状态" to "读取超时"))}
                ?:failedProbe("连接超时")
        } catch(e:CancellationException){
            throw e
        } catch(e:Exception) {
            val reason=if(e is SecurityException)"访问被拒绝" else "连接中断或读取失败"
            partial?.let{listOf(it,DIRECTORY_TITLE to listOf("读取状态" to reason))}?:failedProbe(reason)
        }
    }

private fun MediaDescription.hasProbeArt()=iconBitmap!=null || iconUri!=null

private fun browserFacts(app:Context,browserToken:MediaSession.Token,deskToken:MediaSession.Token?):
    Pair<List<Pair<String,String>>,String?>? {
    val controller=MediaController(app,browserToken)
    if(controller.packageName!=CLOUD_MUSIC)return null
    val same=deskToken==browserToken
    val playback=runCatching{controller.playbackState}.getOrNull()
    val raw=runCatching{controller.queue}
    val items=raw.getOrNull().orEmpty()
    val id=playback?.activeQueueItemId
    val positions=if(id==null || id==MediaSession.QueueItem.UNKNOWN_ID.toLong())emptyList()
        else items.indices.filter{items[it].queueId==id}
    val current=items.center(playback,runCatching{controller.metadata}.getOrNull()).takeIf{it>=0}
    val rows=mutableListOf(
        "连接状态" to "已连接",
        "与桌面会话一致" to when{deskToken==null->"无法比对";same->"是";else->"否"},
        "浏览会话队列" to when {
            raw.isFailure -> "读取失败"
            raw.getOrNull()==null -> "未提供（空值）"
            items.isEmpty() -> "空列表（0 首）"
            else -> "${items.size} 首"
        },
        "当前队列位置" to when {
            positions.size>1 -> "匹配到多项"
            current==null -> "无法定位"
            else -> "第 ${current+1} 项"+if(positions.singleOrNull()==current)"" else "（歌曲标识）"
        },
        "按曲目跳转" to when {
            playback==null -> "未知"
            playback.actions and PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM != 0L -> "支持"
            else -> "未声明"
        }
    )
    if(items.isNotEmpty())rows += "有图或地址的条目" to "${items.count{it.description.hasProbeArt()}} 首"
    // Compare catalogue entries with the tablet's actual playing session.
    // A separate browser session might refer to a different player or track.
    val mediaId=runCatching {
        val desk=when {
            deskToken==null -> null
            same -> controller
            else -> MediaController(app,deskToken).takeIf{it.packageName==CLOUD_MUSIC}
        }
        desk?.metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.takeIf{it.isNotBlank()}
    }.getOrNull()
    return rows to mediaId
}

private suspend fun MediaBrowser.firstProbePage(parent:String):List<MediaItem>? {
    val result=CompletableDeferred<List<MediaItem>?>()
    val callback=object:MediaBrowser.SubscriptionCallback() {
        override fun onChildrenLoaded(parentId:String,children:MutableList<MediaItem>){
            if(parentId==parent)result.complete(children.take(PROBE_PAGE))
        }
        override fun onChildrenLoaded(parentId:String,children:MutableList<MediaItem>,options:Bundle){
            onChildrenLoaded(parentId,children)
        }
        override fun onError(parentId:String){result.complete(null)}
        override fun onError(parentId:String,options:Bundle){result.complete(null)}
    }
    val options=Bundle().apply{
        putInt(MediaBrowser.EXTRA_PAGE,0)
        putInt(MediaBrowser.EXTRA_PAGE_SIZE,PROBE_PAGE)
    }
    try {
        subscribe(parent,options,callback)
        return result.await()
    } finally {
        runCatching{unsubscribe(parent,callback)}
    }
}

private fun MediaItem.mightBeQueue():Boolean {
    if(!isBrowsable || mediaId.isNullOrBlank())return false
    val title=description.title?.toString()?.trim()?.lowercase()
    val key=mediaId.orEmpty().take(128).lowercase().filter{it.isLetterOrDigit()}
    return title in setOf("当前播放","当前播放列表","正在播放","播放队列","待播放","播放中","now playing","play queue","queue","up next") ||
        key.endsWith("queue") || key.endsWith("nowplaying") || key.endsWith("currentplaylist")
}

// Never walk the user's playlists. Inspect the first page of the root and
// at most one queue-like node. A browse tree does not prove playback order.
private suspend fun browseSample(browser:MediaBrowser,deskId:String?):List<Pair<String,String>> {
    val root=browser.root
    val entries=browser.firstProbePage(root)?:return listOf("根目录" to "读取失败或被拒绝")
    val candidates=entries.filter{it.mediaId!=root && it.mightBeQueue()}
    val rows=mutableListOf(
        "根目录抽样" to "${entries.size} 项",
        "可浏览 / 可播放" to "${entries.count{it.isBrowsable}} / ${entries.count{it.isPlayable}}",
        "疑似播放队列" to if(candidates.isEmpty())"未发现" else "${candidates.size} 个入口"
    )
    val child=candidates.firstOrNull()?.mediaId
    val sample=if(child!=null)browser.firstProbePage(child) else entries
    if(sample==null)return rows+("候选目录" to "读取失败或被拒绝")
    val playable=sample.filter{it.isPlayable}
    if(child==null && playable.isEmpty())return rows
    rows+=(if(child!=null)"候选目录可播放" else "根目录可播放") to "${playable.size} 首"
    val matches=if(deskId==null)emptyList() else playable.indices.filter{playable[it].mediaId==deskId}
    val position=matches.singleOrNull()
    rows+="当前歌曲匹配" to when {
        deskId==null -> "缺少当前歌曲标识"
        matches.size>1 -> "匹配到多项"
        position==null -> "样本内未匹配"
        else -> "第 ${position+1} 项"
    }
    if(position!=null){
        val adjacent=playable.filterIndexed{i,_->abs(i-position) in 1..2}
        rows+="相邻封面 / 相邻曲目" to "${adjacent.count{it.description.hasProbeArt()}} / ${adjacent.size}"
    }
    rows+="目录顺序" to "尚未核实播放顺序"
    return rows
}
