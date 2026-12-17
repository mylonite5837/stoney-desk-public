package desk.stoney

import android.os.BatteryManager
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.time.LocalDateTime
import kotlin.math.abs

// Only the carousel observes this state, and only while a preview is open.
// Zero means a finger is still down. Progress ticks never reset the idle time.
internal val LocalDeskRelease=staticCompositionLocalOf<State<Long>?>{null}

class MainActivity : ComponentActivity() {
    private var foreground by mutableStateOf(false)
    private val releasedAt=mutableLongStateOf(0L)
    private var lastTouch=SystemClock.elapsedRealtime()
    override fun onStart(){super.onStart();foreground=true}
    override fun onStop(){foreground=false;super.onStop()}
    override fun dispatchTouchEvent(event:MotionEvent):Boolean{
        lastTouch=SystemClock.elapsedRealtime()
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN -> releasedAt.longValue=0L
            MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> releasedAt.longValue=lastTouch
        }
        return super.dispatchTouchEvent(event)
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window,false)
        setContent{
            MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xffdbeaff),onPrimary=Color(0xff11223d),surface=Color(0xff182036),onSurface=Color.White)){
                CompositionLocalProvider(LocalDeskRelease provides releasedAt,LocalContentColor provides Color.White){
                    Desk(foreground)
                }
            }
        }
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus)WindowCompat.getInsetsController(window,window.decorView).apply{
            systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    @Composable
    private fun Desk(active:Boolean){
        val storage=remember{getSharedPreferences("desk",0)}
        var prefs by remember{mutableStateOf(DeskPrefs.load(storage))}
        fun update(next:DeskPrefs){prefs=next;next.save(storage)}
        var page by remember{mutableStateOf(Page(
            storage.getString("mode",null)?.takeIf{it in faces}?:"desk",
            storage.getString("widget",null)?.takeIf{it in widgets}?:"calendar",
            if(storage.getString("fallback",null)=="photo")"photo" else "calendar"))}
        fun change(next:Page){
            page=next
            lastTouch=SystemClock.elapsedRealtime()
            storage.edit().putString("mode",next.mode).putString("widget",next.widget)
                .putString("fallback",next.fallback).apply()
        }
        val scope=rememberCoroutineScope()
        var now by remember{mutableStateOf(LocalDateTime.now())}
        val weather=rememberLocalWeather(active,prefs.weather)
        var connection by remember{mutableStateOf<Connection?>(null)}
        var remoteConnected by remember{mutableStateOf(false)}
        // A launch always starts on the tablet. A trip to system settings or
        // the music app keeps the current source and the in-memory LAN pairing.
        var localMode by remember{mutableStateOf(true)}
        val native=rememberNativeMusic(active && localMode)
        val connected=if(localMode)native.connected else remoteConnected
        var mediaTab by remember{mutableStateOf(false)}
        var status by remember{mutableStateOf("请使用电脑端同一网络工具显示的地址和配对码")}
        var note by remember{mutableStateOf("")}
        var remoteSong by remember{mutableStateOf(Song())}
        val song=if(localMode)native.song else remoteSong
        val mediaSetup:()->Unit={
            mediaTab=true
            change(page.select("settings"))
        }
        val openMusic:()->Unit={
            when {
                connected -> change(page.select("player"))
                localMode && native.installed && native.permission -> native.open()
                else -> mediaSetup()
            }
        }
        var autoPending by remember(localMode){mutableStateOf(false)}
        LaunchedEffect(localMode,song.playing){
            if(song.playing){
                autoPending=page.overlay=="settings"
                val next=page.onPlay(!prefs.pinned&&prefs.autoMusic)
                if(next!=page)change(next)
            }else{
                autoPending=false
                lastTouch=SystemClock.elapsedRealtime()
            }
        }
        var lines by remember(connection,song.trackId,localMode){mutableStateOf<List<Lyric>?>(null)}
        var selected by remember{mutableStateOf(selectedPhotos(storage))}
        val photos=albumImage(this,selected,prefs.photoMinutes)
        val wallpaper=backgroundImage(this,prefs.wallpaper,photos,0)
        val choose=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
            if(uris.isNotEmpty())scope.launch{
                val saved=withContext(Dispatchers.IO){keepPhotos(this@MainActivity,storage,uris)}
                if(saved.isEmpty())note="无法读取这些照片，请选取本地图片"
                else {
                    selected=saved
                    update(prefs.copy(wallpaper=4))
                    note="已选择 ${saved.size} 张照片"
                }
            }
        }
        val queue=remember(connection,active,localMode){Channel<Command>(8)}
        var browsing by remember(connection,localMode,song.trackId,song.queueIndex,page.widget,page.mode){mutableIntStateOf(song.queueIndex)}
        var refreshQueue by remember{mutableIntStateOf(0)}
        val send:(String,Double?)->Unit={name,value->
            if(name=="browse"){
                if(localMode)native.send(name,value)
                else browsing=value?.toInt()?:song.queueIndex
            }else if(localMode){
                if(native.connected)native.send(name,value)
                else if(page.overlay!="focus")openMusic()
            }else if(connected){
                val cmd=when(name){
                    "play-at" -> song.pick(value)
                    "prev" -> song.pick((song.queueIndex-1).toDouble())?:Command(name)
                    else -> Command(name,value)
                }
                if(cmd==null){note="队列已更新，请重新选择";refreshQueue++}
                else if(queue.trySend(cmd).isFailure)note="操作过快，请稍后再试"
            }else if(page.overlay!="focus")mediaSetup()
        }
        val lyrics:()->Unit={
            val conn=connection?.takeUnless{localMode}
            val id=song.trackId
            if(conn!=null){
                lines=null
                scope.launch{
                    val result=try{withContext(Dispatchers.IO){getLyrics(conn,id)}}
                        catch(e:Exception){if(e is CancellationException)throw e;emptyList()}
                    if(song.trackId==id&&connection==conn)lines=result
                }
            }else lines=emptyList()
        }

        LaunchedEffect(note){if(note.isNotBlank()){delay(4500);note=""}}
        LaunchedEffect(active){
            if(!active)return@LaunchedEffect
            while(isActive){
                now=LocalDateTime.now()
                val minute=now.withSecond(0).withNano(0).toString()
                if(storage.getString("lastMinute","")!=minute){
                    val rule=ruleAt(now,prefs,getSystemService(BatteryManager::class.java).isCharging,page,song.playing)
                    if(rule!=null){
                        storage.edit().putString("lastMinute",minute).apply()
                        change(page.select(rule.scene))
                        update(prefs.copy(wallpaper=rule.wallpaper?:prefs.wallpaper,
                            autoBrightness=rule.brightness==null&&prefs.autoBrightness,
                            brightness=rule.brightness?:prefs.brightness))
                    }
                }
                delay(60000L-System.currentTimeMillis()%60000L)
            }
        }
        LaunchedEffect(active,page,song.playing,prefs.pinned){
            if(!active||page.mode!="desk"||page.widget!="music"||page.overlay!=""||song.playing||prefs.pinned)
                return@LaunchedEffect
            while(isActive){
                val elapsed=SystemClock.elapsedRealtime()-lastTouch
                val next=page.idle(prefs.pinned,song.playing,elapsed)
                if(next!=page){change(next);break}
                delay((300000L-elapsed).coerceAtLeast(250L))
            }
        }
        // The queue is optional and is fetched independently: the state loop
        // and playback commands never wait for thumbnail prefetch.
        val wantQueue=!localMode && remoteConnected && active && song.version>=3 && song.queueIndex>=0 &&
            page.mode=="desk" && page.widget=="music" && page.overlay in listOf("","player")
        var queueNote by remember(connection){mutableStateOf("")}
        LaunchedEffect(wantQueue,connection,remoteSong.trackId,remoteSong.queueIndex,remoteSong.queueLength,refreshQueue,browsing){
            val conn=connection?:return@LaunchedEffect
            if(!wantQueue)return@LaunchedEffect
            val anchor=remoteSong.trackId
            val index=remoteSong.queueIndex
            val pivot=browsing.takeIf{it in 0 until remoteSong.queueLength}?:index
            var tag=""
            var tries=0
            while(isActive){
                try{
                    val window=withContext(Dispatchers.IO){queueWindow(conn,tag,pivot)}
                    if(!isActive||connection!=conn||remoteSong.trackId!=anchor||remoteSong.queueIndex!=index)break
                    if(window!=null){
                        val updated=remoteSong.withWindow(window)
                        if(updated!==remoteSong){
                            remoteSong=updated
                            tag=window.tag
                            queueNote=""
                        }else tag=""
                    }
                }catch(e:Exception){
                    if(e is CancellationException)throw e
                    queueNote="暂时无法获取播放队列，请检查播放器权限"
                }
                val missing=remoteSong.queue.isEmpty()||remoteSong.queue.any{it.index!=index && kotlin.math.abs(it.index-pivot)<=8 && it.image==null}
                delay(if(missing && tries++<5)700L else 10000L)
            }
        }
        LaunchedEffect(active,connection,localMode){
            val conn=connection?:return@LaunchedEffect
            if(!active||localMode)return@LaunchedEffect
            var action=Command("state")
            while(isActive){
                val previous=remoteSong
                try{
                    val state=withContext(Dispatchers.IO){query(conn,action,previous)}
                    remoteSong=state.keepNeighbours(remoteSong)
                    remoteConnected=true
                    status="已连接同一网络的电脑"
                }catch(e:Exception){
                    if(e is CancellationException)throw e
                    if(action.name=="play-at" && e.message=="409"){
                        note="播放队列已改变，正在刷新"
                        refreshQueue++
                    }else if(action.name!="state" && e.message in listOf("400","403","404","502")){
                        note="操作未完成，请检查播放器权限和音频设备"
                    }else{
                        remoteConnected=false
                        if(remoteSong.playing){
                            lastTouch=SystemClock.elapsedRealtime()
                            remoteSong=remoteSong.copy(playing=false)
                        }
                        status=when(e.message){
                            "401"->"配对码已失效，请重新输入"
                            "429"->"尝试过多，请稍后重新配对"
                            "403"->"请检查电脑端的播放器令牌"
                            "502"->"请检查 YesPlayMusic 和 MCP"
                            else->"连接中断，正在重试"
                        }
                        if(e.message in listOf("401","429")){connection=null;remoteSong=Song();return@LaunchedEffect}
                    }
                }
                // Discard queued taps on disconnect, never replay stale skips.
                if(!remoteConnected)while(queue.tryReceive().isSuccess)Unit
                action=withTimeoutOrNull(if(!remoteConnected)6000L else if(wantQuickPoll(page,remoteSong))1050L else 2000L){
                    queue.receive()
                }?:Command("state")
            }
        }

        val night=page.mode=="night"&&page.overlay.isEmpty()
        val brightness=if(night).055f else if(prefs.autoBrightness)-1f else prefs.brightness
        LaunchedEffect(brightness){window.attributes=window.attributes.apply{screenBrightness=brightness}}
        val weatherKind=weatherEffect(prefs.weatherFx,weather)
        val reduced=remember(active){ !android.animation.ValueAnimator.areAnimatorsEnabled() }
        val canvasVisible=page.overlay in listOf("focus","player") || page.mode in listOf("desk","digital")
        val motion=active && !reduced && canvasVisible && page.overlay!="settings"
        // A local skip may report paused, buffering or briefly no session.
        // Keep only the visual layer alive. Controls follow actual playback.
        var grace by remember(localMode,active){mutableStateOf(false)}
        var palette by remember(localMode,active){mutableStateOf(defaultColors)}
        LaunchedEffect(active,localMode,song.playing){
            if(active && localMode){
                if(song.playing)grace=true else {
                    if(grace)kotlinx.coroutines.delay(1800L)
                    grace=false
                    palette=defaultColors
                }
            }
        }
        LaunchedEffect(active,localMode,song.playing,song.colors,song.image!=null){
            if(active && localMode && song.playing && song.image!=null)palette=song.colors
        }
        val lit=song.playing || (localMode && grace)
        val light=when{
            !lit -> defaultColors
            localMode && (!song.playing || song.image==null) -> palette
            else -> song.colors
        }
        val density=LocalDensity.current
        WeatherLayer(kind=if(motion && page.overlay!="focus")weatherKind else "off",active=motion,compact=prefs.lightWeather){
          DeskBackdrop(light,image=if(lit)null else wallpaper,
            moving=motion && lit && prefs.movingLight){
            CompositionLocalProvider(LocalDensity provides Density(density.density,1f)){
                Crossfade(page.overlay,modifier=Modifier.fillMaxSize(),animationSpec=tween(260),label="页面"){overlay->
                    when(overlay){
                        "settings"->Settings(prefs,::update,note.ifBlank{if(localMode)native.feedback else if(remoteConnected)queueNote.ifBlank{status} else status},
                            localMode=localMode, native=native, mediaTab=mediaTab,
                            selectSource={on->
                                if(localMode!=on){
                                    localMode=on
                                    connection=null
                                    remoteConnected=false
                                    remoteSong=Song()
                                    queueNote=""
                                    note=""
                                    status="请使用电脑端同一网络工具显示的地址和配对码"
                                }
                            },connect={address,pin->
                            remoteConnected=false
                            remoteSong=Song()
                            mediaTab=false
                            status="正在连接…"
                            connection=Connection(address,pin)
                            if(!prefs.pinned&&prefs.autoMusic)change(page.select("music")) else change(page.close())
                        },disconnect={
                            connection=null;remoteConnected=false;remoteSong=Song()
                            status="已断开连接"
                        },pick={choose.launch(arrayOf("image/*"))},close={
                            mediaTab=false
                            change(page.close().onPlay(autoPending&&song.playing&&!prefs.pinned&&prefs.autoMusic))
                            autoPending=false
                        })
                        "player"->MusicScreen(song,send,lines,lyrics){change(page.close())}
                        "focus"->Focus({change(page.close())},song.playing,connected){send(it,null)}
                        else->Home(page,now,prefs,weather,song,photos,send,openMusic,::change)
                    }
                }
                if((page.overlay==""&&!night)||page.overlay=="player"){
                    val message=when{
                        note.isNotBlank()->note
                        localMode && native.feedback.isNotBlank()->native.feedback
                        localMode && page.mode=="desk"&&page.widget=="music"&&!connected->when{
                            !native.installed->"请先在平板安装网易云音乐"
                            !native.permission->"轻点设置本地音乐"
                            else->"打开网易云音乐"
                        }
                        page.mode=="desk"&&page.widget=="music"&&!connected->
                            if(connection==null)"轻点连接电脑" else status
                        else->""
                    }
                    if(message.isNotBlank())Text(message,Modifier.align(Alignment.BottomCenter)
                        .padding(bottom=8.dp).glass(androidx.compose.foundation.shape.RoundedCornerShape(50)).clickable{if(localMode&&!connected)openMusic() else mediaSetup()}.padding(horizontal=16.dp,vertical=9.dp),color=Color.White.copy(.82f))
                }
            }
          }
        }
    }
}

private fun wantQuickPoll(page:Page,song:Song):Boolean =
    song.playing && page.mode=="desk" && page.widget=="music" && page.overlay!="settings"

@Composable
private fun Home(page:Page,now:LocalDateTime,prefs:DeskPrefs,weather:Weather?,song:Song,
                 photo:ImageBitmap?,send:(String,Double?)->Unit,openMusic:()->Unit,change:(Page)->Unit){
    val latest by rememberUpdatedState(page)
    val navigate by rememberUpdatedState(change)
    Box(Modifier.fillMaxSize().pointerInput(Unit){
        detectTapGestures(onDoubleTap={p->
            if(latest.mode!="desk"||p.x<size.width*.5f)navigate(latest.select("focus"))
        },onLongPress={navigate(latest.select("settings"))})
    }.pointerInput(Unit){
        var dx=0f;var dy=0f;var right=false
        detectDragGestures(onDragStart={dx=0f;dy=0f;right=it.x>size.width*.5f},onDragEnd={
            val p=latest
            if(abs(dx)>abs(dy)&&abs(dx)>size.width*.085f)
                navigate(p.select(cycle(faces,p.mode,if(dx<0)1 else -1)))
            else if(right&&p.mode=="desk"&&abs(dy)>abs(dx)&&abs(dy)>size.height*.10f)
                navigate(p.select(cycle(widgets,p.widget,if(dy<0)1 else -1)))
        }){_,delta->dx+=delta.x;dy+=delta.y}
    }){
        AnimatedContent(page.mode,modifier=Modifier.fillMaxSize(),transitionSpec={
            (fadeIn(tween(360))+scaleIn(tween(410),initialScale=.976f)) togetherWith fadeOut(tween(250))
        },label="主模式"){mode->
            when(mode){
                "digital"->DigitalScene(now)
                "world"->WorldScene(now)
                "gallery"->GalleryScene(now,photo)
                "night"->NightScene(now)
                else->Row(Modifier.fillMaxSize().padding(horizontal=20.dp)){
                    ClockStack(now,weather,prefs.spacing,Modifier.weight(1f).fillMaxHeight())
                    AnimatedContent(page.widget,modifier=Modifier.weight(1f).fillMaxHeight(),transitionSpec={
                        val up=cycle(widgets,initialState,1)==targetState
                        (fadeIn(tween(330))+slideInVertically(tween(375)){if(up)it/8 else -it/8}) togetherWith
                            (fadeOut(tween(220))+slideOutVertically(tween(240)){if(up)-it/9 else it/9})
                    },label="右栏"){widget->
                        when(widget){
                            "music"->MusicWidget(song,send,openMusic,Modifier.fillMaxSize())
                            "photo"->PhotoWidget(photo)
                            else->CalendarGrid(now.toLocalDate(),Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
    }
}
