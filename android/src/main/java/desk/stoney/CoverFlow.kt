package desk.stoney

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
// a sustained sweep can reach the second sleeve. Always clamp at actual ends.
internal fun flowLanding(position:Float,velocity:Float,first:Int,last:Int):Int =
    (position+(velocity*.115f).coerceIn(-.82f,.82f)).roundToInt().coerceIn(first,last)

internal fun sleeveAt(x:Float,spread:Float):Int?=when{
    abs(x)<=.5f -> 0
    abs(x)<=.5f+spread*.665f -> sign(x).toInt()
    abs(x)<=.5f+spread+.012f -> 2*sign(x).toInt()
    else -> null
}

private val settleSpec=spring<Float>(dampingRatio=.9f,stiffness=390f,visibilityThreshold=.001f)

@Composable
fun CoverFlow(song:Song,side:Dp,send:(String,Double?)->Unit,expand:()->Unit){
    val source=song.queueIndex
    val items=remember(source,song.trackId,song.title,song.artist,song.image,song.queue){
        val group=if(source<0) mutableMapOf<Int,QueueItem>() else
            song.queue.filter{it.index>=0 && abs(it.index-source)<=2}.associateBy{it.index}.toMutableMap()
        group[source]=QueueItem(source,song.trackId,song.title,song.artist,song.image?:group[source]?.image)
        group.values.sortedBy{it.index}
    }
    // Indices may repeat across shuffle/reset; IDs may repeat within one queue.
    // Only a change in this pair invalidates a drag, never an artwork refresh.
    val ids=remember(items){items.map{it.index to it.trackId}}
    val latestIds by rememberUpdatedState(ids)
    val latestSend by rememberUpdatedState(send)
    val latestOpen by rememberUpdatedState(expand)
    val scope=rememberCoroutineScope()
    val cursor=remember{ Animatable(source.toFloat()) }
    var pending by remember{mutableStateOf<Int?>(null)}
    var dragging by remember{mutableStateOf(false)}
    val first=items.first().index
    val last=items.last().index
    val singleLocal=song.local && first==last
    LaunchedEffect(source,ids){
        pending=null
        dragging=false
        // Polling a new position or a Mac-side skip only drives the view.
        if(cursor.value==source.toFloat() && !cursor.isRunning)return@LaunchedEffect
        if(abs(cursor.value-source)>2.1f) cursor.snapTo(source.toFloat())
        else cursor.animateTo(source.toFloat(),settleSpec)
    }
    LaunchedEffect(pending){
        if(pending!=null){
            delay(4000L)
            pending=null
            cursor.animateTo(source.toFloat(),settleSpec)
        }
    }
    fun settle(index:Int){
        if(pending!=null)return
        val target=index.takeIf{n->items.any{it.index==n}}?:source
        scope.launch(start=CoroutineStart.UNDISPATCHED){
            cursor.animateTo(target.toFloat(),settleSpec)
            if(target!=source && latestIds==ids && pending==null && !dragging){
                pending=target
                latestSend("play-at",target.toDouble())
            }
        }
    }
    fun select(index:Int){
        if(pending!=null)return
        if(index==source)latestOpen() else settle(index)
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(side),contentAlignment=Alignment.Center){
        val px=with(LocalDensity.current){side.toPx()}
        val spread=sleeveSpread(maxWidth/side)
        val step=px*.56f
        Box(Modifier.fillMaxSize().pointerInput(ids,source,px,spread,singleLocal){
            awaitEachGesture{
                val down=awaitFirstDown(requireUnconsumed=false)
                val initial=cursor.value
                val tracker=VelocityTracker()
                tracker.addPosition(down.uptimeMillis,down.position)
                var horizontal=false
                var vertical=false
                var position=initial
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
                                position=(initial-delta.x/step).coerceIn(first.toFloat(),last.toFloat())
                                scope.launch(start=CoroutineStart.UNDISPATCHED){cursor.snapTo(position)}
                            }else{
                                dragging=false
                                val speed=-tracker.calculateVelocity().x/step
                                settle(flowLanding(position,speed,first,last))
                            }
                        }
                    }else if(!p.pressed && delta.getDistance()<=slop &&
                        p.uptimeMillis-down.uptimeMillis<viewConfiguration.longPressTimeoutMillis){
                        val dx=(down.position.x-size.width*.5f)/px
                        val slot=sleeveAt(dx,spread)
                        if(slot!=null && items.any{it.index==source+slot}){
                            p.consume()
                            select(source+slot)
                        }
                    }
                    if(!p.pressed)break
                }
            }
        },contentAlignment=Alignment.Center){
            for(item in items)key(item.index,item.trackId){
                val d=item.index-cursor.value
                val pose=sleevePose(d,spread)
                val active=item.index==source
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
                    onClick(desc){ select(item.index);true }
                }){
                    Sleeve(item,side,d,moving)
                }
            }
        }
    }
}

/** Mirror a narrow strip of the cropped cover, fading before the title lane. */
@Composable
private fun SleeveReflection(image:ImageBitmap,side:Dp){
    Canvas(Modifier.offset(y=side).fillMaxWidth().height(side*.081f)
        .graphicsLayer{compositingStrategy=CompositingStrategy.Offscreen}){
        val n=min(image.width,image.height)
        val h=(n*.081f).roundToInt().coerceAtLeast(1)
        scale(1f,-1f){
            drawImage(image,srcOffset=IntOffset((image.width-n)/2,(image.height+n)/2-h),
                srcSize=IntSize(n,h),dstSize=IntSize(size.width.roundToInt(),size.height.roundToInt()),alpha=.225f)
        }
        drawRect(Brush.verticalGradient(listOf(Color.White,Color.Transparent)),blendMode=BlendMode.DstIn)
    }
}

@Composable
private fun Sleeve(item:QueueItem,side:Dp,distance:Float,moving:Boolean){
    // Keep the full-size cover when a song becomes a neighbour and the
    // thumbnail is still in flight. The surrounding key limits its lifetime.
    var cached by remember{mutableStateOf(item.image)}
    if(item.image!=null && item.image!=cached)SideEffect{cached=item.image}
    val art=item.image?:cached
    val shape=RoundedCornerShape(8)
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
