package desk.stoney

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import java.util.Locale

// Reserve the vertical lanes independently of the title's content. The parent
// centers the whole unit. Leave the remaining height as equal outer margins.
internal data class MusicLanes(val cover:Float,val gap:Float,val title:Float,
                                val artist:Float,val controls:Float) {
    val transportGap get()=maxOf(14f,gap*1.85f,controls*.20f)
    val height get()=cover+gap+title+artist+transportGap+controls
}

internal fun musicLanes(h:Float,w:Float): MusicLanes {
    val controls=(h*.122f).coerceAtLeast(48f).coerceAtMost(minOf(h*.2f,w/3))
    val gap=h*.014f
    val title=h*.112f
    val artist=h*.052f
    val cover=minOf(h*.39f,w*.88f,h*.83f-controls-gap*2-title-artist)
    return MusicLanes(cover,gap,title,artist,controls)
}

private val compactSpace=Regex("""[\s\p{Z}]+""")
internal fun trackLabel(text:String)=text.take(2048).replace(compactSpace," ").trim()

internal data class TrackLabels(val title:String,val artist:String)

internal fun Song.playbackLabels():TrackLabels {
    if(title.isBlank() || artist.isBlank()){
        val row=queue.firstOrNull{it.index==queueIndex && it.trackId==trackId}
        if(row!=null && row.title.isNotBlank() && (title.isBlank() || title==row.title))
            return TrackLabels(row.title,artist.ifBlank{row.artist})
    }
    return TrackLabels(title,artist)
}

@Composable
private fun stableTrackLabels(song:Song,focus:SleeveFocus?=null):TrackLabels {
    val actual=song.playbackLabels()
    // Some sessions publish an empty or partial record between tracks. Hold
    // both lines together briefly. Complete metadata is shown synchronously.
    var last by remember(song.local){mutableStateOf(actual)}
    val incomplete=actual.title.isBlank() || actual.artist.isBlank()
    LaunchedEffect(actual){
        if(incomplete)delay(550L)
        last=actual
    }
    if(focus!=null && focus.index!=song.queueIndex){
        val choice=song.queue.firstOrNull{it.index==focus.index}
        if(choice!=null && choice.title.isNotBlank()){
            val prefix=if(focus.preview)"轻点封面播放" else ""
            val subtitle=if(prefix.isEmpty())choice.artist else if(choice.artist.isBlank())prefix else "$prefix · ${choice.artist}"
            return TrackLabels(choice.title,subtitle)
        }
    }
    val pair=if(incomplete && last.title.isNotBlank())last else actual
    return if(pair.title.isBlank())TrackLabels("等待播放","") else pair
}

// Compose scales sp with the user's accessibility settings. Sizing against
// the actual reserved lane prevents text spilling outside its row at 2x.
@Composable
private fun LabelLane(raw:String,height:Dp,lines:Int,centered:Boolean,artist:Boolean=false){
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(height).clipToBounds(),
        contentAlignment=if(centered) Alignment.Center else Alignment.CenterStart
    ){
        val line=height/lines.toFloat()
        val fontSize=with(LocalDensity.current){(line*(if(artist).67f else .68f)).toSp()}
        val leading=with(LocalDensity.current){(line*.868f).toSp()}
        val label=remember(raw){trackLabel(raw)}
        Text(label,fontSize=fontSize,lineHeight=leading,
            color=Color.White.copy(if(artist).76f else 1f),
            fontWeight=if(artist)FontWeight.Normal else FontWeight.SemiBold,
            textAlign=if(centered)TextAlign.Center else TextAlign.Start,
            maxLines=lines,overflow=TextOverflow.Ellipsis)
    }
}

@Composable
private fun Art(art:ImageBitmap?,playing:Boolean,width:Dp,open:()->Unit){
    val scale by animateFloatAsState(if(playing)1f else .93f,
        animationSpec=spring(dampingRatio=.9f,stiffness=170f),label="专辑缩放")
    Box(Modifier.size(width).graphicsLayer { scaleX=scale;scaleY=scale }.weatherAlbum(art?.hashCode().toString())
        .clip(RoundedCornerShape(12)).background(Color.White.copy(.075f))
        .clickable(onClickLabel="展开或收起播放器",onClick=open)){
        Crossfade(art,animationSpec=tween(430),label="更换封面"){cover ->
            if(cover!=null) Image(cover,"专辑封面",Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
            else Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                Icon(Icons.Default.MusicNote,"音乐",Modifier.size(width*.38f))
            }
        }
    }
}

@Composable
private fun RoundKey(icon:ImageVector,description:String,size:Dp,click:()->Unit){
    Box(Modifier.size(size).glass().clickable(onClickLabel=description,onClick=click),
        contentAlignment=Alignment.Center){
        Icon(icon,description,Modifier.size(size*.48f))
    }
}

@Composable
private fun Transport(playing:Boolean,height:Dp,send:(String)->Unit){
    BoxWithConstraints(Modifier.fillMaxWidth().height(height),contentAlignment=Alignment.Center){
        val side=minOf(height,maxWidth/3f)
        val inset=(side*.64f).coerceAtLeast(48.dp).coerceAtMost(side)
        Row(Modifier.width(minOf(maxWidth,side*3.6f)),horizontalArrangement=Arrangement.SpaceBetween,
            verticalAlignment=Alignment.CenterVertically){
            RoundKey(Icons.Default.SkipPrevious,"上一首",inset){send("prev")}
            Box(Modifier.size(side).glass().clickable {send(if(playing)"pause" else "play")},
                contentAlignment=Alignment.Center){
                Crossfade(playing,animationSpec=tween(145),label="播放开关"){active ->
                    Icon(if(active)Icons.Default.Pause else Icons.Default.PlayArrow,
                        if(active)"暂停" else "播放",Modifier.size(side*.5f))
                }
            }
            RoundKey(Icons.Default.SkipNext,"下一首",inset){send("next")}
        }
    }
}

@Composable
fun MusicWidget(song:Song,send:(String,Double?)->Unit,expand:()->Unit,modifier:Modifier=Modifier){
    BoxWithConstraints(modifier.clipToBounds(),contentAlignment=Alignment.Center){
        val lanes=musicLanes(maxHeight.value,maxWidth.value)
        Column(horizontalAlignment=Alignment.CenterHorizontally) {
            var focus by remember(song.trackId,song.queueIndex){mutableStateOf<SleeveFocus?>(null)}
            val labels=stableTrackLabels(song,focus)
            CoverFlow(song,lanes.cover.dp,send,expand){focus=it}
            Spacer(Modifier.height(lanes.gap.dp))
            LabelLane(labels.title,lanes.title.dp,2,true)
            LabelLane(labels.artist,lanes.artist.dp,1,true,true)
            Spacer(Modifier.height(lanes.transportGap.dp))
            Transport(song.playing,lanes.controls.dp){send(it,null)}
        }
    }
}

private fun timecode(seconds:Double):String{
    val s=seconds.toInt().coerceAtLeast(0)
    return String.format(Locale.ROOT,"%d:%02d",s/60,s%60)
}

@Composable
private fun MediaSlider(title:String,fraction:Float,allowed:Boolean,modifier:Modifier,
                        change:(Float)->Unit,commit:(Float)->Unit){
    GlassSlider(fraction.coerceIn(0f,1f),onValueChange=change,enabled=allowed,
        onValueChangeFinished={commit(fraction.coerceIn(0f,1f))},
        modifier=modifier.semantics {contentDescription=title})
}

@Composable
private fun PlaybackPanel(song:Song,send:(String,Double?)->Unit,progress:Double,lyrics:()->Unit){
    BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
        val h=maxHeight
        val titleHeight=h*.17f
        val artistHeight=h*.073f
        val advanced=song.version>=2
        val haveDuration=song.duration>0
        val duration=if(haveDuration)song.duration else 1.0
        var at by remember(song.trackId){mutableStateOf<Float?>(null)}
        var adjusting by remember(song.local){mutableStateOf<Float?>(null)}
        val level=song.volume
        val volLabel=if(song.local)"平板媒体音量" else "播放器音量"
        val small=with(LocalDensity.current){(h*.036f).toSp()}
        Column(Modifier.fillMaxWidth()){
            Row(verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    val labels=stableTrackLabels(song)
                    LabelLane(labels.title,titleHeight,2,false)
                    LabelLane(labels.artist,artistHeight,1,false,true)
                }
                if(!song.local){
                    Spacer(Modifier.width(10.dp))
                    RoundKey(Icons.Default.Lyrics,"显示歌词",(h*.092f).coerceAtLeast(42.dp),lyrics)
                }
            }
            Spacer(Modifier.height(h*.046f))
            MediaSlider("播放进度",at?:(progress/duration).toFloat(),advanced&&haveDuration&&song.seekable,
                Modifier.fillMaxWidth().height(h*.078f),{at=it}){
                send("seek",(at?:it)*duration)
                at=null
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text(timecode(at?.times(duration)?:progress),fontSize=small,color=Color.White.copy(.75f))
                Text(if(haveDuration)timecode(duration) else "—",fontSize=small,color=Color.White.copy(.75f))
            }
            Spacer(Modifier.height(h*.06f))
            Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){
                Transport(song.playing,h*.157f){send(it,null)}
            }
            Spacer(Modifier.height(h*.055f))
            if(advanced){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Icon(Icons.AutoMirrored.Filled.VolumeDown,null)
                    MediaSlider(volLabel,adjusting?:level.toFloat(),true,Modifier.weight(1f).height(h*.08f),
                        {adjusting=it}){
                        send("volume",(adjusting?:it).toDouble())
                        adjusting=null
                    }
                    Icon(Icons.AutoMirrored.Filled.VolumeUp,null)
                }
                Text(volLabel,fontSize=small*.88f,color=Color.White.copy(.73f))
            }else Text("升级 电脑端以启用进度、音量和歌词",fontSize=small)
        }
    }
}

internal fun activeLine(times:List<Double>,seconds:Double):Int{
    var a=0
    var b=times.size
    while(a<b){
        val mid=(a+b) ushr 1
        if(times[mid]<=seconds)a=mid+1 else b=mid
    }
    return a-1
}

@Composable
private fun LyricPanel(lines:List<Lyric>?,progress:Double,seek:(Double)->Unit,retry:()->Unit){
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(),contentAlignment=Alignment.Center){
        if(lines.isNullOrEmpty()){
            if(lines==null)Text("正在获取歌词…")
            else GlassAction(onClick=retry){Text("暂无歌词 · 重试",color=Color.White)}
        }else{
            val h=maxHeight
            val size=with(LocalDensity.current){(h*.062f).toSp()}
            val times=remember(lines){lines.map{it.time}}
            val timed=remember(times){times.any{it>0.0} && times.zipWithNext().all{it.first<=it.second}}
            val selected=if(timed)activeLine(times,progress) else -1
            val state=rememberLazyListState()
            val drag by state.interactionSource.collectIsDraggedAsState()
            var user by remember{mutableStateOf(false)}
            LaunchedEffect(drag){
                if(drag)user=true
                else if(user){delay(4500);user=false}
            }
            LaunchedEffect(selected,user){
                if(!user&&selected>=0)state.animateScrollToItem(selected)
            }
            LazyColumn(state=state,modifier=Modifier.fillMaxSize(),
                contentPadding=PaddingValues(vertical=if(timed)h*.40f else h*.12f)){
                items(lines.size){i->
                    val l=lines[i]
                    val color by animateColorAsState(Color.White.copy(if(i==selected||!timed)1f else .52f),
                        animationSpec=tween(280),label="歌词高亮")
                    Column(Modifier.fillMaxWidth().clickable(enabled=timed&&l.time>=0){seek(l.time)}
                        .padding(vertical=h*.027f)){
                        Text(l.text,fontSize=size,lineHeight=size*1.26f,color=color,fontWeight=FontWeight.SemiBold)
                        if(l.translation.isNotBlank())Text(l.translation,fontSize=size*.65f,lineHeight=size*.92f,color=color)
                    }
                }
            }
        }
    }
}

@Composable
fun MusicScreen(song:Song,send:(String,Double?)->Unit,lines:List<Lyric>?,loadLyrics:()->Unit,close:()->Unit){
    var lyrics by remember{mutableStateOf(false)}
    val currentClose by rememberUpdatedState(close)
    val currentLoad by rememberUpdatedState(loadLyrics)
    fun back(){if(lyrics)lyrics=false else currentClose()}
    BackHandler{back()}
    LaunchedEffect(song.trackId,lyrics){
        if(lyrics && song.version>=2)currentLoad()
    }
    var cursor by remember(song){mutableDoubleStateOf(song.progressNow())}
    LaunchedEffect(song){
        while(song.playing){
            delay(250)
            cursor=song.progressNow()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().pointerInput(Unit){
        var dy=0f
        detectVerticalDragGestures(onDragStart={dy=0f},onDragEnd={if(dy>size.height*.14f)back()}){_,distance->dy+=distance}
    }){
        val h=maxHeight
        val w=maxWidth
        val fraction by animateFloatAsState(if(lyrics).39f else .50f,tween(380),label="歌词布局")
        Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.width(w*fraction),horizontalAlignment=Alignment.CenterHorizontally){
                val artSize by animateDpAsState(if(lyrics)minOf(h*.43f,w*.27f) else minOf(h*.66f,w*.41f),tween(380),label="封面")
                Art(song.image,song.playing,artSize){back()}
                if(lyrics){
                    Spacer(Modifier.height(h*.02f))
                    Column(Modifier.fillMaxWidth(.80f)){
                        LabelLane(stableTrackLabels(song).title,h*.125f,2,true)
                        Spacer(Modifier.height(maxOf(14.dp,h*.02f)))
                        Transport(song.playing,h*.10f){send(it,null)}
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight(.92f).padding(start=w*.025f,end=w*.06f)){
                Crossfade(lyrics,animationSpec=tween(300),label="播放器"){
                    if(it){
                        if(song.version>=2)key(song.trackId){
                            LyricPanel(lines,cursor,{t->send("seek",t)},currentLoad)
                        }else Text("请先升级 电脑端",Modifier.align(Alignment.Center))
                    }else PlaybackPanel(song,send,cursor){lyrics=true}
                }
            }
        }
        Box(Modifier.padding(h*.032f)){
            RoundKey(Icons.Default.KeyboardArrowDown,"返回",(h*.086f).coerceAtLeast(42.dp)){back()}
        }
    }
}
