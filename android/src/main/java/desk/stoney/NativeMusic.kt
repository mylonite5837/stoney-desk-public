package desk.stoney

import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Size
import android.view.ViewTreeObserver
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import kotlin.math.max
import kotlin.math.roundToInt

internal const val CLOUD_MUSIC = "com.netease.cloudmusic"

// No notification callbacks or access to notification contents. This component
// authorizes MediaSessionManager and signals permission changes to the foreground UI.
class DeskListener : NotificationListenerService() {
    companion object {
        internal val observers = mutableSetOf<() -> Unit>()
    }
    override fun onListenerConnected() {
        super.onListenerConnected()
        observers.toList().forEach { it() }
    }
    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        observers.toList().forEach { it() }
    }
}

@Composable
internal fun rememberNativeMusic(active:Boolean):NativeMusic {
    val context=LocalContext.current
    val view=LocalView.current
    val music=remember(context){ NativeMusic(context) }
    DisposableEffect(active,view,music){
        val window=view.viewTreeObserver
        val focus=ViewTreeObserver.OnWindowFocusChangeListener { if(it)music.refresh() }
        val refresh:()->Unit={music.refresh()}
        if(active){
            DeskListener.observers.add(refresh)
            window.addOnWindowFocusChangeListener(focus)
            music.start()
        }
        onDispose {
            if(active){
                DeskListener.observers.remove(refresh)
                (if(window.isAlive)window else view.viewTreeObserver).removeOnWindowFocusChangeListener(focus)
                music.stop()
            }
        }
    }
    return music
}

private data class LocalSnapshot(val installed:Boolean=false,val permission:Boolean=false,
    val song:Song=Song(),val token:MediaSession.Token?=null,val unavailable:Boolean=false)

internal class NativeMusic(private val context:Context) {
    private val main=Handler(Looper.getMainLooper())
    private var player:SessionWorker?=null
    private var snapshot by mutableStateOf(LocalSnapshot())
    val song get()=snapshot.song
    val permission get()=snapshot.permission
    val installed get()=snapshot.installed
    val connected get()=snapshot.token!=null
    internal val sessionToken get()=snapshot.token
    val status get()=when{
        !installed->"未安装网易云音乐"
        !permission->"请允许通知使用权"
        snapshot.unavailable->"无法读取播放状态，请检查通知使用权"
        !connected->"请先在网易云音乐播放歌曲"
        else->"已连接网易云音乐"
    }
    var feedback by mutableStateOf("")
        private set
    private val reset=Runnable{feedback=""}
    private fun warn(message:String){
        feedback=message
        main.removeCallbacks(reset)
        main.postDelayed(reset,3500)
    }
    fun start(){
        if(player!=null)return
        // Reject all callbacks queued by an older lifecycle or source.
        val app=context.applicationContext
        lateinit var worker:SessionWorker
        worker=SessionWorker(app,{next->main.post{if(player===worker)snapshot=next}},
            {message->main.post{if(player===worker)warn(message)}})
        player=worker
        refresh()
    }
    fun refresh(){player?.refresh()}
    fun stop(){
        player?.close()
        player=null
        snapshot=LocalSnapshot()
        main.removeCallbacks(reset)
        feedback=""
    }
    fun allow(){
        if(Build.VERSION.SDK_INT>=30){
            val detail=Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(context,DeskListener::class.java).flattenToString())
            if(runCatching{context.startActivity(detail)}.isSuccess)return
        }
        if(runCatching{context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))}.isFailure)
            warn("请在系统设置中为 Stoney Desk 开启通知使用权")
    }
    fun open(){
        val intent=context.packageManager.getLaunchIntentForPackage(CLOUD_MUSIC)
        if(intent==null || runCatching{context.startActivity(intent)}.isFailure)
            warn("请先安装或手动打开网易云音乐")
    }
    fun send(name:String,value:Double?){
        if(!installed){warn("请先安装网易云音乐");return}
        if(!permission){allow();return}
        if(!connected){open();return}
        val command=if(name=="play-at")song.pick(value) else Command(name,value)
        if(command==null){warn("播放队列已更新，请重新选择");return}
        player?.send(snapshot,command)
    }
}

internal fun nativePosition(position:Long,updated:Long,now:Long,speed:Float,playing:Boolean,duration:Double):Double{
    val seconds=position.coerceAtLeast(0L)/1000.0
    val extra=if(playing && position>=0 && updated in 1..now && speed.isFinite())
        (now-updated)/1000.0*speed else 0.0
    return (seconds+extra).coerceIn(0.0,if(duration>0)duration else Double.MAX_VALUE)
}

internal fun nativeTarget(index:Int,center:Int,actual:String?,expected:String?):Boolean =
    center>=0 && index>=0 && kotlin.math.abs(index-center) in 1..2 &&
        !expected.isNullOrBlank() && actual==expected

private fun PlaybackState?.supports(bit:Long)=((this?.actions?:0L) and bit)!=0L
internal fun MediaSession.QueueItem.key():String =
    "q:$queueId:"+(description.mediaId?:description.title?.toString().orEmpty())

private fun MediaMetadata?.key():String {
    if(this==null)return ""
    return listOf(MediaMetadata.METADATA_KEY_MEDIA_ID,MediaMetadata.METADATA_KEY_TITLE,
        MediaMetadata.METADATA_KEY_ARTIST,MediaMetadata.METADATA_KEY_ALBUM,
        MediaMetadata.METADATA_KEY_DISPLAY_TITLE).joinToString("|"){getString(it).orEmpty()}
}

// All binder queries, image conversion and palette work run on this serial
// worker. There is no periodic scan or progress timer in the media integration.
private class SessionWorker(private val app:Context,
    private val publish:(LocalSnapshot)->Unit,private val warning:(String)->Unit){
    private val thread=HandlerThread("DeskMedia").apply{start()}
    private val handler=Handler(thread.looper)
    private val manager=app.getSystemService(MediaSessionManager::class.java)
    private val component=ComponentName(app,DeskListener::class.java)
    private var registered=false
    private var current:MediaController?=null
    private var callback:MediaController.Callback?=null
    private var playback:PlaybackState?=null
    private var meta:MediaMetadata?=null
    private var info:MediaController.PlaybackInfo?=null
    private var queue:List<MediaSession.QueueItem> = emptyList()
    private var prepared:Song?=null
    private var preparedFor=MediaSession.QueueItem.UNKNOWN_ID.toLong()
    private val sessions=MediaSessionManager.OnActiveSessionsChangedListener { list->
        if(registered)guarded{select(list.orEmpty())}
    }

    private fun access()=app.getSystemService(NotificationManager::class.java)
        ?.isNotificationListenerAccessGranted(component)==true
    private fun installed()=app.packageManager.getLaunchIntentForPackage(CLOUD_MUSIC)!=null

    private fun guarded(block:()->Unit){
        try{block()}catch(_:Exception){
            detach()
            publish(LocalSnapshot(runCatching{installed()}.getOrDefault(false),
                runCatching{access()}.getOrDefault(false),unavailable=true))
        }
    }

    fun refresh(){
        handler.post{
            guarded {
                val granted=access()
                val available=installed()
                if(!granted || manager==null){
                    detach()
                    publish(LocalSnapshot(available,granted))
                }else{
                    if(!registered){
                        manager.addOnActiveSessionsChangedListener(sessions,component,handler)
                        registered=true
                    }
                    select(manager.getActiveSessions(component))
                }
            }
        }
    }

    fun close(){
        handler.removeCallbacksAndMessages(null)
        handler.post{detach();thread.quitSafely()}
    }

    private fun detach(){
        if(registered)runCatching{manager?.removeOnActiveSessionsChangedListener(sessions)}
        registered=false
        unbind()
    }

    private fun unbind(){
        callback?.let{runCatching{current?.unregisterCallback(it)}}
        callback=null
        current=null
        queue=emptyList()
        playback=null
        meta=null
        info=null
        prepared=null
    }

    private fun select(list:List<MediaController>){
        // Never fetch playback state, metadata or queues of other packages.
        val matches=list.filter{it.packageName==CLOUD_MUSIC}
        val selected=matches.firstOrNull{it.playbackState?.state==PlaybackState.STATE_PLAYING}
            ?:matches.firstOrNull()
        if(selected==null){
            unbind()
            publish(LocalSnapshot(installed(),true))
            return
        }
        if(selected.sessionToken==current?.sessionToken)return
        unbind()
        current=selected
        val events=object:MediaController.Callback(){
            private fun update(operation:()->Unit){
                if(selected===current)guarded{operation();emit()}
            }
            override fun onPlaybackStateChanged(state:PlaybackState?){update{playback=state}}
            override fun onMetadataChanged(metadata:MediaMetadata?){update{meta=metadata;prepared=null}}
            override fun onQueueChanged(items:MutableList<MediaSession.QueueItem>?){
                update{queue=items.orEmpty();prepared=null}
            }
            override fun onAudioInfoChanged(playbackInfo:MediaController.PlaybackInfo){
                update{info=playbackInfo}
            }
            override fun onSessionDestroyed(){
                if(current===selected){
                    unbind()
                    publish(LocalSnapshot(true,true))
                    refresh()
                }
            }
        }
        callback=events
        selected.registerCallback(events,handler)
        playback=selected.playbackState
        meta=selected.metadata
        info=selected.playbackInfo
        queue=runCatching{selected.queue.orEmpty()}.getOrDefault(emptyList())
        emit()
    }

    private fun centerId():Long {
        if(!playback.supports(PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM))return MediaSession.QueueItem.UNKNOWN_ID.toLong()
        return playback?.activeQueueItemId?:MediaSession.QueueItem.UNKNOWN_ID.toLong()
    }

    private fun prepare(id:Long):Song{
        val fields=meta
        val desc=fields?.description
        val center=if(id==MediaSession.QueueItem.UNKNOWN_ID.toLong()) -1 else queue.indexOfFirst{it.queueId==id}
        val index=if(center>=0 && queue[center].queueId==id &&
            queue.all{it.queueId!=MediaSession.QueueItem.UNKNOWN_ID.toLong()} &&
            queue.distinctBy{it.queueId}.size==queue.size) center else -1
        val active=queue.getOrNull(index)?.description
        val art=fields?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?:fields?.getBitmap(MediaMetadata.METADATA_KEY_ART)?:desc?.iconBitmap?:active?.iconBitmap
        val image=scaled(art,desc?.iconUri?:active?.iconUri,840)
        val colors=if(image==null)defaultColors else runCatching{lightBands(image)}.getOrDefault(defaultColors)
        val cover=image?.asImageBitmap()
        val neighbours=if(index<0)emptyList() else
            (max(0,index-2)..minOf(index+2,queue.lastIndex)).map { i->
                val item=queue[i]
                val d=item.description
                QueueItem(i,item.key(),d.title?.toString().orEmpty(),d.subtitle?.toString().orEmpty(),
                    if(i==index)cover else scaled(d.iconBitmap,d.iconUri,300)?.asImageBitmap())
            }
        fun text(field:String,first:CharSequence?,second:CharSequence?) =
            fields?.getString(field)?.takeIf{it.isNotBlank()}?:first?.toString()?:second?.toString().orEmpty()
        return Song(title=text(MediaMetadata.METADATA_KEY_TITLE,desc?.title,active?.title),
            artist=text(MediaMetadata.METADATA_KEY_ARTIST,desc?.subtitle,active?.subtitle),
            duration=(fields?.getLong(MediaMetadata.METADATA_KEY_DURATION)?:0L).coerceAtLeast(0L)/1000.0,
            image=cover,colors=colors,version=3,local=true,
            trackId=queue.getOrNull(index)?.key()?:"local:"+fields.key(),
            queueIndex=index,queueLength=if(index>=0)queue.size else 0,queue=neighbours)
    }

    private fun emit(){
        val controller=current?:return
        val id=centerId()
        val song=prepared?.takeIf{preparedFor==id}?:prepare(id).also{prepared=it;preparedFor=id}
        val state=playback
        val playing=state?.state==PlaybackState.STATE_PLAYING
        val now=SystemClock.elapsedRealtime()
        val position=nativePosition(state?.position?:0,state?.lastPositionUpdateTime?:0,now,
            state?.playbackSpeed?:1f,playing,song.duration)
        val volume=info?.let{(it.currentVolume.toDouble()/max(1,it.maxVolume)).coerceIn(0.0,1.0)}?:0.0
        publish(LocalSnapshot(true,true,song.copy(playing=playing,position=position,sampled=now,volume=volume,
            seekable=state.supports(PlaybackState.ACTION_SEEK_TO)),controller.sessionToken))
    }

    // Only use bitmaps or explicitly readable content URIs. No HTTP fetches,
    // local path traversal, broad storage permission or cloud login.
    private fun scaled(raw:Bitmap?,uri:Uri?,limit:Int):Bitmap?{
        return try{
            val source=raw?:if(uri!=null && uri.scheme==ContentResolver.SCHEME_CONTENT)
                app.contentResolver.loadThumbnail(uri,Size(limit,limit),null) else return null
            val size=max(source.width,source.height)
            if(source.isRecycled || size>8192)return null
            val bitmap=if(size>limit)Bitmap.createScaledBitmap(source,
                (source.width*limit/size).coerceAtLeast(1),(source.height*limit/size).coerceAtLeast(1),true)
                else source
            if(bitmap.config==Bitmap.Config.HARDWARE)bitmap.copy(Bitmap.Config.ARGB_8888,false) else bitmap
        }catch(_:Exception){null}
    }

    fun send(seen:LocalSnapshot,command:Command){
        handler.post {
            val controller=current
            if(controller==null || controller.sessionToken!=seen.token)return@post
            try {
                if(!access()){refresh();return@post}
                val controls=controller.transportControls
                val value=command.value?.takeIf{it.isFinite()}
                when(command.name){
                    "play"->controls.play()
                    "pause"->controls.pause()
                    "prev"->controls.skipToPrevious()
                    "next"->controls.skipToNext()
                    "seek"->{
                        if(value==null || !controller.playbackState.supports(PlaybackState.ACTION_SEEK_TO))
                            warning("网易云音乐未提供进度调节")
                        else if(prepared?.trackId!=seen.song.trackId || controller.metadata.key()!=meta.key())
                            warning("歌曲已切换，请重新调整进度")
                        else controls.seekTo((value.coerceIn(0.0,seen.song.duration)*1000).toLong())
                    }
                    "volume","system-volume"->{
                        val volume=controller.playbackInfo
                        if(value==null || volume.maxVolume<=0 ||
                            volume.volumeControl!=VolumeProvider.VOLUME_CONTROL_ABSOLUTE)
                            warning("当前设备不支持音量调节")
                        else controller.setVolumeTo((value.coerceIn(0.0,1.0)*volume.maxVolume).roundToInt(),0)
                    }
                    "play-at"->{
                        val state=controller.playbackState
                        val live=controller.queue.orEmpty()
                        val i=value?.toInt()?:-1
                        val target=live.getOrNull(i)
                        val center=seen.song.queueIndex
                        if(target==null || !state.supports(PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM) ||
                            live.getOrNull(center)?.queueId!=state?.activeQueueItemId ||
                            live.getOrNull(center)?.key()!=seen.song.trackId ||
                            !nativeTarget(i,center,target.key(),command.expected)){
                            warning("播放队列已更新，请重新选择")
                            playback=state
                            queue=live
                            prepared=null
                            emit()
                        }else controls.skipToQueueItem(target.queueId)
                    }
                }
            }catch(_:Exception){
                warning("操作未完成，请检查网易云音乐播放状态")
                refresh()
            }
        }
    }
}
