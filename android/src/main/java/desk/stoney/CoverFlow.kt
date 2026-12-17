package desk.stoney

import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import kotlin.math.*

/** All horizontal measurements are fractions of the unscaled central square. */
// On Android RenderNode forwards this value to Sk3DView, whose camera
// location is expressed in inches (72 canvas units), not screen pixels.
// Expressing distance as a fraction of the square avoids a flatter projection
// on higher-resolution tablets. Transform the texture and weather together.
internal const val FLOW_DEPTH=1.65f
internal fun flowCamera(sidePx:Float)=sidePx*FLOW_DEPTH/72f
internal data class SleevePose(val x:Float,val scale:Float,val angle:Float,val fade:Float)
internal fun sleeveSpread(available:Float)=((available-1f)/2f-.012f).coerceIn(.03f,.385f)
internal fun sleevePose(distance:Float,spread:Float):SleevePose{
    val a=abs(distance)
    val near=a.coerceIn(0f,1f)
    val far=(a-1f).coerceIn(0f,1f)
    // The outside edge is nearer the viewer. Compensate its magnification
    // so a turn toward the viewer does not encroach on the clock.
    val inner=.5f+spread*.67f-.209f
    val outer=.5f+spread-.118f
    // Slide past each other at the halfway point without a visible z-order pop.
    val x=inner*near+(outer-inner)*far+.46f*near*(1f-near)
    val scale=1f-.30f*near-.145f*far
    val angle=61f*near+8f*far
    return SleevePose(x*sign(distance),scale,-angle*sign(distance),(3f-a).coerceIn(0f,1f))
}

// Velocity is measured in records per second. Short flings turn one record,
// a fast sweep can travel several sleeves. Always clamp at actual ends.
internal fun flowLanding(position:Float,velocity:Float,first:Int,last:Int):Int =
    (position+(velocity*.135f).coerceIn(-5f,5f)).roundToInt().coerceIn(first,last)

internal fun sleeveAt(x:Float,spread:Float):Int?=when{
    abs(x)<=.5f -> 0
    abs(x)<=.5f+spread*.665f -> sign(x).toInt()
    abs(x)<=.5f+spread+.012f -> 2*sign(x).toInt()
    else -> null
}

internal const val FLOW_IDLE_MS=5000L

// Keep two small groups for a long return. The remote queue only contains a
// page around the preview and the current track; the gap may be hundreds long.
internal fun returnSleeves(home:List<QueueItem>,visible:List<QueueItem>,source:Int,from:Int):List<QueueItem>{
    val distance=from-source
    if(abs(distance)<=5)return visible
    val offset=distance-5*distance.sign
    val tail=visible.filter{abs(it.index-from)<=2}.map{it.copy(index=it.index-offset)}
    return (home.filter{abs(it.index-source)<=2}+tail).sortedBy{it.index}
}

private data class ReturnStrip(val from:Int,val rows:List<QueueItem>)
private val settleSpec=spring<Float>(dampingRatio=.9f,stiffness=390f,visibilityThreshold=.001f)

// The animation cursor can lag playback. Only a deliberate browse may
// change the labels or request pages. Button skips never enter preview mode.
internal data class SleeveFocus(val index:Int,val preview:Boolean)
internal fun sleeveFocus(source:Int,cursor:Int,browsing:Boolean,pending:Int?):SleeveFocus?=when{
    pending!=null -> if(pending==source)null else SleeveFocus(pending,false)
    browsing && cursor>=0 && cursor!=source -> SleeveFocus(cursor,true)
    else -> null
}

@Composable
internal fun CoverFlow(song:Song,side:Dp,send:(String,Double?)->Unit,expand:()->Unit,preview:(SleeveFocus?)->Unit){
    val source=song.queueIndex
    val items=remember(source,song.trackId,song.title,song.artist,song.image,song.queue){
        val group=if(source<0) mutableMapOf<Int,QueueItem>() else
            song.queue.filter{it.index in 0 until song.queueLength}.associateBy{it.index}.toMutableMap()
        group[source]=QueueItem(source,song.trackId,song.title,song.artist,song.image?:group[source]?.image)
        group.values.sortedBy{it.index}
    }
    // Indices may repeat across shuffle/reset; IDs may repeat within one queue.
    // Only a change in this pair invalidates a drag, never an artwork refresh.
    val liveItems by rememberUpdatedState(items)
    val onPreview by rememberUpdatedState(preview)
    val latestSend by rememberUpdatedState(send)
    val latestOpen by rememberUpdatedState(expand)
    val scope=rememberCoroutineScope()
    val cursor=remember{ Animatable(source.toFloat()) }
    var pending by remember{mutableStateOf<Int?>(null)}
    var browsing by remember(source,song.trackId){mutableStateOf(false)}
    var returning by remember(source,song.trackId){mutableStateOf<ReturnStrip?>(null)}
    val home=remember(source,song.trackId){mutableMapOf<Int,QueueItem>()}
    // Retain at most the five real sleeves around playback, even when the
    // server sends a distant page or drops thumbnails outside its cache.
    LaunchedEffect(items,source){
        for(item in items)if(abs(item.index-source)<=2){
            val old=home[item.index]
            if(item.image!=null || old?.trackId!=item.trackId)home[item.index]=item
        }
    }
    var dragging by remember(source,song.trackId){mutableStateOf(false)}
    val first=items.first().index
    val last=items.last().index
    val singleLocal=song.local && first==last
    val identity=song.trackId
    val latestIdentity by rememberUpdatedState(identity)
    LaunchedEffect(source,identity){
        var pivot=source
        snapshotFlow{
            sleeveFocus(source,cursor.value.roundToInt(),(dragging || browsing) && returning==null,pending)
        }.distinctUntilChanged().collect{focus->
            onPreview(focus)
            val at=focus?.index?:source
            if(pending==null && at>=0 && (abs(at-pivot)>=4 || at==source && pivot!=source)){
                pivot=at
                latestSend("browse",at.toDouble())
            }
        }
    }
    LaunchedEffect(source,identity){
        val tapped=pending!=null
        pending=null
        dragging=false
        // Polling a new position or a desktop skip only drives the view.
        if(cursor.value==source.toFloat() && !cursor.isRunning)return@LaunchedEffect
        if(tapped || abs(cursor.value-source)>2.1f) cursor.snapTo(source.toFloat())
        else cursor.animateTo(source.toFloat(),settleSpec)
    }
    val release=if(browsing)(LocalDeskRelease.current?.value?:0L) else 0L
    LaunchedEffect(source,identity,browsing,release){
        if(!browsing || release==0L)return@LaunchedEffect
        delay((FLOW_IDLE_MS-(SystemClock.elapsedRealtime()-release)).coerceAtLeast(0L))
        if(pending!=null || dragging || !browsing)return@LaunchedEffect
        val from=cursor.value.roundToInt()
        if(from!=source){
            returning=ReturnStrip(from,returnSleeves(home.values.toList(),liveItems,source,from))
            try {
                cursor.animateTo(source.toFloat(),tween(470))
            } finally {
                returning=null
            }
        }
        browsing=false
    }
    LaunchedEffect(pending){
        val target=pending?:return@LaunchedEffect
        // A local player without a direct jump can take several callbacks.
        val hops=abs(target-source)
        delay(if(song.local && hops>1)maxOf(4000L,localSkipBudget(hops)+500L) else 4000L)
        if(pending==target){
            cursor.snapTo(source.toFloat())
            pending=null
        }
    }
    fun settle(index:Int){
        if(pending!=null)return
        val target=if(liveItems.any{it.index==index})index else source
        browsing=target!=source
        scope.launch(start=CoroutineStart.UNDISPATCHED){
            cursor.animateTo(target.toFloat(),settleSpec)
        }
    }
    fun select(index:Int){
        if(pending!=null)return
        val chosen=liveItems.firstOrNull{it.index==index}?:return
        browsing=false
        // Confirm the album already under the finger. Never replay the
        // distance from the old playback position or wait for a spring.
        val open=index==source && cursor.value.roundToInt()==source
        if(index!=source)pending=index
        scope.launch(start=CoroutineStart.UNDISPATCHED){
            cursor.snapTo(index.toFloat())
            if(latestIdentity!=identity || liveItems.none{it.index==index && it.trackId==chosen.trackId}){
                pending=null
                return@launch
            }
            if(open)latestOpen() else if(index!=source)latestSend("play-at",index.toDouble())
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(side),contentAlignment=Alignment.Center){
        val px=with(LocalDensity.current){side.toPx()}
        val spread=sleeveSpread(maxWidth/side)
        val step=px*.40f
        Box(Modifier.fillMaxSize().pointerInput(identity,source,px,spread,singleLocal){
            awaitEachGesture{
                val down=awaitFirstDown(requireUnconsumed=false)
                val interrupted=returning!=null
                if(interrupted){
                    browsing=false
                    scope.launch(start=CoroutineStart.UNDISPATCHED){cursor.snapTo(source.toFloat())}
                }
                val initial=cursor.value
                val first=liveItems.first().index
                val last=liveItems.last().index
                val tracker=VelocityTracker()
                tracker.addPosition(down.uptimeMillis,down.position)
                var horizontal=false
                var vertical=false
                val slop=viewConfiguration.touchSlop
                while(true){
                    val event=awaitPointerEvent()
                    val p=event.changes.firstOrNull{it.id==down.id}?:break
                    val delta=p.position-down.position
                    if(!horizontal && !vertical && delta.getDistance()>slop){
                        vertical=abs(delta.y)>=abs(delta.x)
                        horizontal=!vertical && (first!=last || singleLocal)
                    }
                    // Leave vertical drags and long presses to the surrounding desk.
                    if(vertical || p.isConsumed || event.changes.size>1){
                        if(dragging){dragging=false;settle(source)}
                        break
                    }
                    tracker.addPosition(p.uptimeMillis,p.position)
                    if(horizontal){
                        p.consume()
                        if(pending==null){
                            // Use the UP coordinate too. Slow frames can batch or omit
                            // the final MOVE, so the last painted position may lag.
                            val position=(initial-delta.x/step).coerceIn(first.toFloat(),last.toFloat())
                            if(singleLocal){
                                if(p.pressed){
                                    dragging=true
                                    val elastic=(delta.x/px).coerceIn(-.65f,.65f)*.40f
                                    scope.launch(start=CoroutineStart.UNDISPATCHED){cursor.snapTo(source-elastic)}
                                }else{
                                    dragging=false
                                    settle(source)
                                    if(abs(delta.x)>maxOf(slop*2f,px*.14f))
                                        latestSend(if(delta.x<0)"next" else "prev",null)
                                }
                            }else if(p.pressed){
                                dragging=true
                                scope.launch(start=CoroutineStart.UNDISPATCHED){cursor.snapTo(position)}
                            }else{
                                dragging=false
                                val speed=-tracker.calculateVelocity().x/step
                                settle(flowLanding(position,speed,first,last))
                            }
                        }
                    }else if(!interrupted && !p.pressed && delta.getDistance()<=slop &&
                        p.uptimeMillis-down.uptimeMillis<viewConfiguration.longPressTimeoutMillis){
                        val dx=(down.position.x-size.width*.5f)/px
                        val slot=sleeveAt(dx,spread)
                        val center=cursor.value.roundToInt()
                        if(slot!=null && liveItems.any{it.index==center+slot}){
                            p.consume()
                            select(center+slot)
                        }
                    }
                    if(!p.pressed)break
                }
            }
        },contentAlignment=Alignment.Center){
            val at=cursor.value
            val strip=returning
            val rows=strip?.rows?:items
            val distance=if(strip==null)0 else abs(strip.from-source)
            val position=if(distance<=5)at else source+(at-source)*(5f/distance)
            val start=rows.binarySearchBy(floor(position).toInt()-2){it.index}.let{if(it<0)-it-1 else it}
            for(i in start until minOf(start+6,rows.size)){
                val item=rows[i]
                if(abs(item.index-position)>=3f)continue
                key(item.index,item.trackId){
                val d=item.index-position
                val pose=sleevePose(d,spread)
                val active=item.index==source && at.roundToInt()==source
                val desc=if(active)"展开播放器" else "播放 ${item.title}"
                val moving=dragging || cursor.isRunning
                Box(Modifier.size(side).zIndex(4f-abs(d)).graphicsLayer{
                    translationX=pose.x*px
                    scaleX=pose.scale
                    scaleY=pose.scale
                    rotationY=pose.angle
                    cameraDistance=flowCamera(px)
                    alpha=pose.fade
                }.semantics(mergeDescendants=true){
                    role=Role.Button
                    contentDescription=desc
                    onClick(desc){ if(strip==null)select(item.index);strip==null }
                }){
                    Sleeve(item,side,d,moving)
                }
                }
            }
        }
    }
}

private val sleeveShape=RoundedCornerShape(8)

/** Reflect the bottom of the entire rounded, centre-cropped square.
 * Only the thin visible strip has an offscreen buffer. Its height must
 * never be used to calculate the corner radius. */
@Composable
private fun SleeveReflection(image:ImageBitmap,side:Dp){
    Spacer(Modifier.offset(y=side).fillMaxWidth().height(side*.081f)
        .graphicsLayer{compositingStrategy=CompositingStrategy.Offscreen}
        .drawWithCache{
            val w=size.width
            val outline=sleeveShape.createOutline(Size(w,w),layoutDirection,this)
            val factor=w/min(image.width,image.height)
            val dst=IntSize((image.width*factor).roundToInt(),(image.height*factor).roundToInt())
            val offset=IntOffset(((w-dst.width)*.5f).roundToInt(),((w-dst.height)*.5f).roundToInt())
            val fade=Brush.verticalGradient(listOf(Color.White.copy(alpha=.225f),Color.Transparent))
            onDrawBehind {
                scale(1f,-1f,pivot=Offset.Zero){
                    translate(top=-w){
                        drawOutline(outline,Color.White)
                        drawImage(image,dstOffset=offset,dstSize=dst,blendMode=BlendMode.SrcIn)
                    }
                }
                drawRect(fade,blendMode=BlendMode.DstIn)
            }
        })
}

@Composable
private fun Sleeve(item:QueueItem,side:Dp,distance:Float,moving:Boolean){
    // Keep the full-size cover when a song becomes a neighbour and the
    // thumbnail is still in flight. The surrounding key limits its lifetime.
    var cached by remember{mutableStateOf(item.image)}
    if(item.image!=null && item.image!=cached)SideEffect{cached=item.image}
    val art=item.image?:cached
    val shape=sleeveShape
    val dim=abs(distance).coerceAtMost(2f)*.105f
    art?.let{SleeveReflection(it,side)}
    Box(Modifier.fillMaxSize().weatherAlbum("${item.index}:${item.trackId}",moving)
        .shadow(side*.024f,shape,clip=false)
        .clip(shape).background(Color(0xff243050))
        .border(.7.dp,Color.White.copy(.24f),shape)){
        Crossfade(art,Modifier.fillMaxSize(),animationSpec=tween(190),label="唱片封面"){image->
            if(image!=null)Image(image,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
            else {
                val hue=(item.trackId.hashCode() and 0x7fffffff)%360
                val shade=Brush.linearGradient(listOf(Color.hsv(hue.toFloat(),.5f,.59f),
                    Color.hsv((hue+52f)%360f,.69f,.22f)))
                Column(Modifier.fillMaxSize().background(shade).padding(side*.095f),
                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                    Icon(Icons.Default.MusicNote,null,Modifier.size(side*.27f))
                    if(item.title.isNotBlank()){
                        Spacer(Modifier.height(side*.055f))
                        Text(item.title,fontWeight=FontWeight.Medium,fontSize=(side.value*.072f).sp,
                            lineHeight=(side.value*.09f).sp,textAlign=TextAlign.Center,
                            maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if(dim>0f)Box(Modifier.matchParentSize().background(Color.Black.copy(alpha=dim)))
    }
}
