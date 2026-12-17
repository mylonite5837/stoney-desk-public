package desk.stoney

import android.graphics.Paint
import android.graphics.Typeface
import android.os.PowerManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.*
import kotlin.random.Random

// All effects share a draw-only time source; the composables don't recompose per frame.
private val LocalStorm = staticCompositionLocalOf<Storm?> { null }

private data class Debris(val start:Offset,val birth:Float,val speed:Float,val size:Float)
internal fun needsLightWeather(count:Int,nanos:Long)=count>=10 && nanos/count>52_000_000L

private class Storm(val snow:Boolean, compact:Boolean) {
    var lite by mutableStateOf(compact)
    // One clock drives the scene and the sky without independent wakeups.
    val phase=mutableFloatStateOf(0f)
    var sceneTime by mutableFloatStateOf(0f)
    // Never subscribe composition to the animation clock. The sky and runoff
    // move at 30 Hz. Snow accumulation only updates four times per second.
    var time by mutableFloatStateOf(0f)
    var settledTime by mutableFloatStateOf(0f)
    var seconds=0f
    var height=1f
    val bits=ArrayList<Debris>(48)
    var emitted by mutableIntStateOf(0)
    fun scatter(start:Offset,r:Float){
        if(bits.size>=48)return
        bits.add(Debris(start,seconds,Random.nextFloat()-.5f,r))
        emitted++
    }
}

@Composable
internal fun weatherPhase():State<Float>? = LocalStorm.current?.phase

@Composable
internal fun WeatherBehind(){
    val storm=LocalStorm.current
    if(storm!=null && !storm.lite)WeatherSky(storm.snow){storm.time}
}

@Composable
fun WeatherLayer(kind:String,active:Boolean,compact:Boolean,content:@Composable ()->Unit){
    val storm=remember(kind,active,compact){
        if(active && (kind=="rain" || kind=="snow"))Storm(kind=="snow",compact) else null
    }
    val context=LocalContext.current
    LaunchedEffect(storm,context){
        if(storm==null)return@LaunchedEffect
        val start=withFrameNanos{it}
        var last=start
        val power=context.getSystemService(PowerManager::class.java)
        var count=0
        var cost=0L
        var probe=0
        while(isActive){
            if(probe++%120==0 && (power?.isPowerSaveMode==true ||
                (power?.currentThermalStatus?:0)>=PowerManager.THERMAL_STATUS_MODERATE))storm.lite=true
            // Ignore startup transitions and isolated hiccups. Latch for
            // the current storm so fluctuating load cannot cause oscillation.
            withFrameNanos { now->
                val elapsed=now-last
                if(elapsed>=31_000_000L){
                    last=now
                    val t=(now-start)*1e-9f
                    if(!storm.lite && t>1.5f){
                        cost+=elapsed.coerceAtMost(100_000_000L)
                        count++
                        if(count>=10){
                            if(needsLightWeather(count,cost))storm.lite=true
                            count=0
                            cost=0L
                        }
                    }
                    storm.seconds=t
                    storm.time=t
                    if(!storm.lite || t-storm.sceneTime>=.235f){
                        val delta=(t-storm.sceneTime).coerceAtMost(.40f)
                        storm.phase.floatValue=(storm.phase.floatValue+
                            delta*(if(storm.lite).038f else .241661f))%628.31854f
                        storm.sceneTime=t
                        if(storm.snow && t-storm.settledTime>=.235f)storm.settledTime=t
                    }
                }
            }
        }
    }
    CompositionLocalProvider(LocalStorm provides storm){
        Box(Modifier.fillMaxSize()){
            // Under pressure, reuse the whole illuminated desk between slow
            // surface updates. Gestures and changes to content still redraw
            // immediately. Only the transparent sky moves on every tick.
            Box(Modifier.matchParentSize().graphicsLayer{
                compositingStrategy=if(storm?.lite==true)CompositingStrategy.Offscreen else CompositingStrategy.Auto
            }){content()}
            if(storm!=null && storm.lite)WeatherSky(storm.snow,light=true){storm.time}
            if(storm!=null && storm.snow){
                Canvas(Modifier.matchParentSize().onSizeChanged{storm.height=it.height.toFloat()}.graphicsLayer()){
                    // Do not read the animation clock while there are no fragments.
                    if(storm.emitted==0 || storm.bits.isEmpty())return@Canvas
                    val t=storm.time
                    val bits=storm.bits
                    for(i in bits.lastIndex downTo 0){
                        val p=bits[i]
                        val age=(t-p.birth)*1.56f
                        if(age>=1f){bits.removeAt(i);continue}
                        val point=p.start+Offset(p.speed*.15f*age,age*(age*.19f-.034f))*size.height
                        drawCircle(Color.White.copy(.77f*(1f-age)),p.size,point)
                    }
                }
            }
        }
    }
}

private enum class EdgeType { DIGITS, BUTTON, COVER }
private data class Profile(val type:EdgeType,val w:Float,val h:Float,val baseline:Int,
                           val text:String,val px:Float,val weight:FontWeight,val snow:Boolean)
private data class Lip(val point:Offset,val scale:Float,val id:Int)
private class Edge(val r:Float){
    val bands=ArrayList<ArrayList<Lip>>()
    val trail=ArrayList<Offset>()
    val impacts=ArrayList<Offset>()
    var count=0
}

// Intersect a vertical line with each flattened glyph contour. A second exposed
// ridge (the crossbar of 4, or lower bowl of 6) can also hold a thin snow cap.
internal fun weatherCuts(path:FloatArray,at:Float,vertical:Boolean=true):List<Float>{
    val cuts=ArrayList<Float>(6)
    val test=if(vertical)1 else 2
    val other=3-test
    var i=3
    while(i+2<path.size){
        val a=path[i-3+test]
        val b=path[i+test]
        if(path[i]>path[i-3] && (a>at)!=(b>at)){
            val from=path[i-3+other]
            cuts.add(from+(path[i+other]-from)*(at-a)/(b-a))
        }
        i+=3
    }
    cuts.sort()
    return cuts
}

// Bare on entry. First dusting after ~2s, slow settling and a finite cap.
// A swipe only restarts the timer for the portion the finger actually touched.
internal fun capGrowth(seconds:Float):Float {
    val u=((seconds-1f)/72f).coerceIn(0f,1f)
    return u*(1.3f+u*(.4f-.7f*u))
}

// The same profile is shared by the five sleeves and by equal-sized keys.
// The cache stores immutable outlines, never artwork, touch state or timing.
private val profiles=LinkedHashMap<Profile,Edge>(12,.75f,true)
private fun outline(p:Profile):Edge = synchronized(profiles){
    profiles.getOrPut(p){
        if(profiles.size>=16)profiles.remove(profiles.keys.first())
        makeProfile(p)
    }
}

// Runs only on Dispatchers.Default when size, digits, or weather change.
private fun makeProfile(p:Profile):Edge {
    val w=p.w
    val h=p.h
    val path=android.graphics.Path()
    val r=when(p.type){
        EdgeType.BUTTON->{
            path.addCircle(w*.5f,h*.5f,min(w,h)*.5f,android.graphics.Path.Direction.CW)
            h*.058f
        }
        EdgeType.COVER->{
            path.addRoundRect(0f,0f,w,h,w*.08f,w*.08f,android.graphics.Path.Direction.CW)
            h*.018f
        }
        EdgeType.DIGITS->{
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{
                typeface=Typeface.create(Typeface.SANS_SERIF,p.weight.weight,false)
                textSize=p.px
                fontFeatureSettings="tnum"
            }
            val base=if(p.baseline==AlignmentLine.Unspecified) (h-paint.ascent()-paint.descent())*.5f
                else p.baseline.toFloat()
            paint.getTextPath(p.text,0,p.text.length,(w-paint.measureText(p.text))*.5f,base,path)
            p.px*.037f
        }
    }.coerceAtLeast(1.4f)
    val edge=Edge(r)
    val line=path.approximate(.38f)
    if(!p.snow){
        // Sample a handful of upward-facing points for tiny impacts.
        for(i in 1..24){
            val x=w*i/25f
            val top=weatherCuts(line,x).firstOrNull()?:continue
            val beside=weatherCuts(line,x+r).firstOrNull()?:continue
            if(abs(top-beside)<r*.6f)edge.impacts.add(Offset(x,top))
        }
        var y=.5f
        while(y<h){
            val side=weatherCuts(line,y,false).lastOrNull()
            if(side!=null)edge.trail.add(Offset(side,y))
            y+=max(h/110f,1f)
        }
        return edge
    }
    // Follow upper-facing sections only. Disconnected letters, counters
    // and steep faces become separate strips so gaps never get bridged.
    val spacing=max(1f,max(r*.28f,w/220f))
    var x=spacing*.5f
    var left=emptyList<Float>()
    var cuts=weatherCuts(line,x)
    while(x<w){
        val right=weatherCuts(line,x+spacing)
        for(i in cuts.indices step 2){
            val top=cuts[i]
            if(i>0 && top-cuts[i-1]<r*3f)continue
            val slope=max(left.minOfOrNull{abs(it-top)}?:h,right.minOfOrNull{abs(it-top)}?:h)/spacing
            if(slope>1.10f)continue
            val falloff=1f/(1f+slope*slope*2.2f)
            val q=(x+top*.25f)/r
            val swell=.84f+.13f*sin(.94f*q)+.076f*sin(2.21f*q)+.035f*sin(6.8f*q)
            val scale=falloff*swell*if(i==0)1f else .64f
            val band=edge.bands.lastOrNull{
                val end=it.last().point
                abs(x-end.x-spacing)<spacing*.15f && abs(top-end.y)<spacing*1.4f
            }?:ArrayList<Lip>().also{edge.bands.add(it)}
            band.add(Lip(Offset(x,top),scale,edge.count++))
        }
        left=cuts
        cuts=right
        x+=spacing
    }
    return edge
}

private class Surface(start:Float){
    var request by mutableStateOf<Profile?>(null)
    var edge by mutableStateOf<Edge?>(null)
    var anchor=Offset.Zero
    var since=start
    var held=false
    var lastChange=start
    var revision by mutableIntStateOf(0)
    var wiped=FloatArray(0)
    var depth=FloatArray(0)
    var redraw=-1f
    val base=Path()
    val crest=Path()
    val brook=Path()
    var stroke=Stroke(1f)
    fun attach(e:Edge){
        wiped=FloatArray(e.count)
        depth=FloatArray(e.count)
        stroke=Stroke(max(.7f,e.r*.13f),cap=StrokeCap.Round)
        redraw=-1f
        edge=e
    }
    fun shake(storm:Storm){
        val e=edge
        if(e!=null && storm.snow && storm.seconds-since>3f){
            val skip=max(1,e.count/12)
            for(band in e.bands)for(lip in band){
                if(lip.id%skip==0 && depth[lip.id]>.8f)
                    storm.scatter(anchor+lip.point,e.r*(.09f+.12f*lip.scale))
            }
        }
        lastChange=storm.seconds
        since=lastChange
        redraw=-1f
        revision++
    }
    fun wipe(storm:Storm,at:Offset){
        val e=edge?:return
        val brush=max(e.r*2.8f,storm.height*.03f)
        var hit=false
        for(band in e.bands)for(lip in band){
            if((lip.point-at).getDistanceSquared()>brush*brush)continue
            if(lip.id%5==0 && depth[lip.id]>1f && storm.seconds-wiped[lip.id]>1f)
                storm.scatter(anchor+lip.point,e.r*.19f)
            wiped[lip.id]=storm.seconds
            hit=true
        }
        if(hit){
            lastChange=storm.seconds
            redraw=-1f
            revision++
        }
    }
}

fun Modifier.weatherText(text:String,size:TextUnit,weight:FontWeight):Modifier =
    surfaceWeather(EdgeType.DIGITS,text,size,weight,false)
fun Modifier.weatherAlbum(key:String,moving:Boolean=false):Modifier =
    surfaceWeather(EdgeType.COVER,key,TextUnit.Unspecified,FontWeight.Normal,moving)
fun Modifier.weatherButton(pressed:Boolean):Modifier =
    surfaceWeather(EdgeType.BUTTON,"",TextUnit.Unspecified,FontWeight.Normal,pressed)

private fun Modifier.surfaceWeather(type:EdgeType,key:String,em:TextUnit,weight:FontWeight,pressed:Boolean):Modifier=composed{
    val storm=LocalStorm.current
    if(storm==null)this else{
        val s=remember(storm,type,key,em,weight){Surface(storm.seconds)}
        val request=s.request
        LaunchedEffect(request,s){
            if(request!=null){
                val edge=withContext(Dispatchers.Default){outline(request)}
                s.attach(edge)
                // Infrequent wind gusts on an established ledge. The cap
                // stays fully cached between events rather than ticking.
                if(storm.snow && type==EdgeType.DIGITS && edge.bands.isNotEmpty()){
                    delay(74000L)
                    while(isActive){
                        delay(Random.nextLong(15000L,38000L))
                        if(s.held || storm.seconds-s.since<73f)continue
                        val band=edge.bands.random()
                        if(band.size<6)continue
                        val lip=if(Random.nextBoolean())band[2] else band[band.lastIndex-2]
                        if(s.depth[lip.id]<1f)continue
                        repeat(4){storm.scatter(s.anchor+lip.point,edge.r*Random.nextFloat()*.15f+.6f)}
                    }
                }
            }
        }
        DisposableEffect(s){
            onDispose{ if(type==EdgeType.DIGITS && key.length==2)s.shake(storm) }
        }
        SideEffect{
            if(pressed!=s.held){
                if(pressed)s.shake(storm)
                else{
                    s.since=storm.seconds
                    s.lastChange=storm.seconds
                    s.revision++
                }
                s.held=pressed
            }
        }
        val listen=if(!storm.snow)Modifier else Modifier.pointerInput(s){
            awaitPointerEventScope{
                while(true){
                    val change=awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull()
                    if(change!=null && change.pressed)s.wipe(storm,change.position)
                }
            }
        }
        this.layout{child,limits->
            val box=child.measure(limits)
            if(box.width>1 && box.height>1){
                val digits=type==EdgeType.DIGITS
                s.request=Profile(type,box.width.toFloat(),box.height.toFloat(),
                    if(digits)box[FirstBaseline] else 0,if(digits)key else "",
                    if(digits)em.toPx() else 0f,weight,storm.snow)
            }
            layout(box.width,box.height){box.place(0,0)}
        }.onPlaced{s.anchor=it.localToRoot(Offset.Zero)}
            .then(listen).graphicsLayer().drawWithContent{
                drawContent()
                val edge=s.edge?:return@drawWithContent
                // Read the gesture version even when an already settled
                // surface no longer subscribes to the animation clock.
                @Suppress("UNUSED_VARIABLE") val revision=s.revision
                if(s.held)return@drawWithContent
                if(storm.snow){
                    val t=if(storm.seconds-s.lastChange>73f)storm.seconds else storm.settledTime
                    if(s.redraw<0f || (s.redraw-s.lastChange<73f && s.redraw!=t)){
                        s.makeCaps(edge,t)
                        s.redraw=t
                    }
                    if(!s.base.isEmpty){
                        drawPath(s.base,snowBase)
                        drawPath(s.crest,snowTop)
                    }
                }else drawWater(edge,s,storm.sceneTime,key.hashCode())
            }
    }
}

private val snowBase=Color(0xCCE0EBFA)
private val snowTop=Color(0xF4F8FCFF)

// Two uninterrupted, rounded ribbons form a cool lower shelf and a soft
// ivory crest. Cache their geometry between deposits, even if the light moves.
private fun Surface.makeCaps(e:Edge,t:Float){
    base.reset()
    crest.reset()
    for(j in e.bands.indices){
        val band=e.bands[j]
        val n=band.size
        if(n<3)continue
        var start=-1
        for(i in 0..n){
            if(i<n){
                val lip=band[i]
                val taper=min(1f,min(i+1,n-i)*.32f)
                val d=lip.scale*e.r*capGrowth(t-max(wiped[lip.id],since))*taper
                depth[lip.id]=d
                if(d>.30f){
                    if(start==-1)start=i
                    continue
                }
            }
            if(start>=0 && i-start>=3){
                ribbon(base,band,start,i-1,depth,.79f,-.24f)
                ribbon(crest,band,start,i-1,depth,1.12f,.20f)
            }
            start=-1
        }
    }
}

private fun ribbon(path:Path,band:List<Lip>,lo:Int,hi:Int,depth:FloatArray,upper:Float,lower:Float){
    val first=band[lo].point
    path.moveTo(first.x,first.y)
    var x=first.x
    var y=first.y
    for(i in lo..hi){
        val lip=band[i]
        val px=lip.point.x
        val py=lip.point.y-depth[lip.id]*upper
        path.quadraticTo(x,y,(x+px)*.5f,(y+py)*.5f)
        x=px
        y=py
    }
    val last=band[hi].point
    path.quadraticTo(x,y,last.x,last.y)
    for(i in hi downTo lo){
        val lip=band[i]
        path.lineTo(lip.point.x,lip.point.y-depth[lip.id]*lower)
    }
    path.close()
}

// One intermittent, transparent rivulet per contour. A thin glint and a
// displaced shadow read as water against light and dark album backgrounds.
private fun DrawScope.drawWater(e:Edge,s:Surface,t:Float,hash:Int){
    val trail=e.trail
    if(trail.size<4)return
    val phase=((hash+s.anchor.x.toInt()*7+e.r.toInt()*31) and 255)/256f
    // Each impact spends only a fraction of a second on the upper lip.
    // Two small opposing arcs are enough to hint at the bouncing spray.
    val impactTime=t*.54f+phase
    val splash=(impactTime%1f)*6.7f
    if(splash<1f && e.impacts.isNotEmpty()){
        val origin=e.impacts[(impactTime.toInt()*7+hash).ushr(1)%e.impacts.size]
        val lift=4f*splash*(1f-splash)*e.r
        val alpha=(1f-splash)*.7f
        drawCircle(Color.White.copy(alpha),e.r*.16f,origin+Offset(e.r*splash*1.12f,-lift))
        drawCircle(Color.White.copy(alpha*.72f),e.r*.11f,origin-Offset(e.r*splash*.8f,lift*.63f))
    }
    val cycle=((t-s.since).coerceAtLeast(0f)*.19f+phase)%1f
    if(cycle>.71f)return
    val f=cycle/.71f
    val amount=min(1f,min(f*7f,(1f-f)*7f))*((t-s.since)*1.5f).coerceIn(0f,1f)
    if(amount<.02f)return
    val head=(f*.30f+f*f*.70f)*trail.lastIndex
    val last=head.toInt()
    val first=max(0,last-trail.size/6)
    val path=s.brook
    path.reset()
    val r=e.r*.37f
    var end=trail[first]
    for(i in first..last){
        val point=trail[i]-Offset(r*.68f,0f)
        if(i==first || (point-end).getDistanceSquared()>e.r*e.r*3f)path.moveTo(point.x,point.y)
        else path.lineTo(point.x,point.y)
        end=point
    }
    drawPath(path,Color.White.copy(alpha=.31f*amount),style=s.stroke)
    val a=trail[last]
    val b=trail[min(last+1,trail.lastIndex)]
    if((b-a).getDistanceSquared()<=e.r*e.r*3f)end+=(b-a)*(head-last)
    drawOval(Color(0xFF172942).copy(.18f*amount),end-Offset(.82f*r,.95f*r),Size(r*1.64f,r*2.35f))
    drawOval(Color.White.copy(.24f*amount),end-Offset(.77f*r,1.32f*r),Size(1.55f*r,2.38f*r))
    drawCircle(Color.White.copy(.86f*amount),r*.41f,end-Offset(.24f*r,.58f*r))
}
