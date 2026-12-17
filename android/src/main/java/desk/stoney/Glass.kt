package desk.stoney

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader.TileMode
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.*

/*
 * Lens ray transfer adapted from yinzige/liquid-glass v10 (0BSD).
 * Design references: github.com/Kyant0/AndroidLiquidGlass (backdrop)
 * and github.com/styropyr0/PrismalAGSL (refraction and pressure).
 * One light field in screen coordinates. A small CPU height map is baked
 * only when text changes, independent of the animation and wallpaper.
 */
private val fallbackColors = listOf(Color(0xFF4555CC),Color(0xFFCA6687),Color(0xFF163EAC))
private class Flow(t:Float) {
    val ax=.28f+.25f*sin(t)
    val ay=.26f+.23f*sin(1.4f*t)
    val bx=.72f+.22f*sin(.8f*t)
    val by=.80f-.24f*sin(t)
    val cx=.18f+.18f*sin(t*1.2f)
    val cy=.68f+.25f*sin(t*.77f)
}
private class Ambient(val sky:State<Color>,val haze:State<Color>,val sea:State<Color>, val image:ImageBitmap?,phase:State<Float>?) {
    var viewport by mutableStateOf(IntSize.Zero)
    var origin by mutableStateOf(Offset.Zero)
    var baseFlow by mutableStateOf(Flow(0f))
    private val weatherFlow=phase?.let{clock->derivedStateOf{ Flow(clock.value) }}
    val drift get()=weatherFlow?.value ?: baseFlow
}
private val LocalAmbient=staticCompositionLocalOf<Ambient?> { null }

// Elliptic pools with a gentle domain warp. All trigonometry runs just
// once per frame in Flow, regardless of the device's screen resolution.
private const val LIGHT = """
uniform float2 screenSize;
uniform float2 originPx;
uniform float3 sky;
uniform float3 haze;
uniform float3 sea;
uniform float2 spotA;
uniform float2 spotB;
uniform float2 spotC;
float pool(float2 p) {
    float r=max(0.0,1.0-dot(p,p));
    return r*r;
}
float3 field(float2 p) {
    float2 uv=(p+originPx)/screenSize;
    float2 d=uv-spotA;
    float2 s=uv-spotB;
    float2 b=uv-spotC;
    float2 mid=uv-0.5;
    float warp=mid.x*mid.x-0.16;
    float a=pool(float2(d.x*2.12,(d.y+d.x*0.69+warp*0.5)*2.55));
    float v=pool(float2(b.x*1.58,(b.y+b.x*0.6-warp*0.85)*1.94));
    float e=pool(float2(s.x*2.2,(s.y-s.x*0.34+warp*0.32)*3.5));
    float3 low=mix(sea,sky,0.24+0.54*v);
    float3 c=low*(0.61+0.43*v+0.19*a)+float3(0.0,0.004,0.032);
    c+=v*(sky*0.27+0.054);
    c=mix(c, haze*1.18+float3(0.105,0.045,0.026),a*0.95);
    c=mix(c, haze*1.16+sky*0.12,e*0.94);
    c+=(a*a+e*e)*float3(0.089,0.03,0.008);
    c*=1.04-0.34*dot(mid,mid);
    return finishField(p,c,dot(mid,mid));
}
"""
// Lift the moving field, not the text, album art or a paused wallpaper.
// Fade the gain out at bright peaks to preserve contrast under white labels.
private const val GLOW_FINISH="""
float3 finishField(float2 p,float3 c,float edge) {
    float y=dot(c,float3(.22,.70,.08));
    float room=1.0-smoothstep(.08,.81,y);
    float3 lift=room*(c*(.14+.16*edge)+(c-y)*.10);
    c+=min(lift,max(1.0-c,float3(0.0))*.72);
    return clamp(c,0.0,1.0);
}
"""
private const val PHOTO = """
uniform shader wallpaper;
uniform float2 wallpaperSize;
float3 samplePhoto(float2 p) {
    float ratio=max(screenSize.x/wallpaperSize.x,screenSize.y/wallpaperSize.y);
    float2 src=(p+originPx-screenSize*0.5)/ratio+wallpaperSize*0.5;
    return float3(wallpaper.eval(src).rgb)*0.72;
}
float3 finishField(float2 p,float3 c,float edge) {
    return mix(samplePhoto(p),c,0.09);
}
"""
private const val WALL = """
uniform float2 pixelStep;
half4 main(float2 p) { return half4(field(p*pixelStep),1.0); }
"""

// Dialog windows belong to another Android ViewRoot. Never share a
// RenderNode between roots. These windows use the same capsule geometry
// with a direct sample from the ambient wallpaper shader.
private const val WINDOW_GLASS="""
uniform float2 bounds;
uniform float radius;
uniform float dp;
uniform float lift;
uniform float nested;
half4 main(float2 uv) {
    float2 h=bounds*0.5;
    float2 p=uv-h;
    float r=max(1.0,min(radius,min(h.x,h.y)));
    float2 q=abs(p)-h+r;
    float2 arc=max(q,float2(0.0));
    float d=length(arc);
    float inward=r-d-min(max(q.x,q.y),0.0);
    float2 n=sign(p)*arc/max(d,.001);
    if(d<.001)n=q.x>q.y?float2(sign(p.x),0.0):float2(0.0,sign(p.y));
    float span=min(r,32.0*dp);
    float t=clamp(1.0-inward/span,0.0,1.0);
    float t2=t*t;
    float t3=t2*t;
    float t5=t3*t2;
    float power=.74+.16*nested+.22*lift;
    float2 pull=clamp(p,float2(-2.4*span),float2(2.4*span))*float2(-.173,-.190);
    float2 ray=uv+(pull+n*span*(.041*t3+.231*t5*t2))*power;
    float3 c=field(ray);
    if(t>.68) {
        float2 fringe=float2(2.15*n.x-1.35*n.y*(1.0-abs(n.x)),1.45*n.y*n.x*n.x);
        float2 split=fringe*t5*power*dp;
        c.r=field(ray-split).r;
        c.b=field(ray+split).b;
    }
    float rim=1.0-smoothstep(.4,1.9,inward/dp);
    float shine=dot(n,float2(-.52,-.854));
    float shoulder=1.0-smoothstep(0.0,2.5,abs(inward/dp-3.5));
    c*=.94-.25*shoulder;
    c=mix(c,float3(.94,.98,1.0),.07+rim*(.25+.48*shine*shine));
    float a=.17+.45*t+.13*lift;
    return half4(c*a,a);
}
"""

// An eight-neighbour chamfer transform of the shaped paragraph supplies a
// smoothly varying bevel even in thin, curved strokes. Bound the CPU work
// for very large tablets and keep all temporaries local to this bake.
private fun glyphProfile(layout:TextLayoutResult,weight:FontWeight):Bitmap {
    val sz=layout.size
    val scale=minOf(1f,320f/sz.height,800f/sz.width)
    val w=(sz.width*scale).roundToInt().coerceAtLeast(1)
    val h=(sz.height*scale).roundToInt().coerceAtLeast(1)
    val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    val canvas=Canvas(bitmap.asImageBitmap())
    canvas.scale(w.toFloat()/sz.width,h.toFloat()/sz.height)
    layout.multiParagraph.paint(canvas,color=Color.White)
    val pixels=IntArray(w*h)
    bitmap.getPixels(pixels,0,w,0,0,w,h)
    val depth=FloatArray(pixels.size){i->
        val a=pixels[i] ushr 24
        if(a==255) 1000f else a/255f
    }
    for(x in 0 until w){depth[x]=0f;depth[(h-1)*w+x]=0f}
    for(y in 0 until h){depth[y*w]=0f;depth[y*w+w-1]=0f}
    for(y in 1 until h-1) for(x in 1 until w-1){
        val i=y*w+x
        if(depth[i]>0f){
            depth[i]=minOf(depth[i],1f+min(depth[i-1],depth[i-w]),
                1.414214f+min(depth[i-w-1],depth[i-w+1]))
        }
    }
    for(y in h-2 downTo 1) for(x in w-2 downTo 1){
        val i=y*w+x
        if(depth[i]>0f){
            depth[i]=minOf(depth[i],1f+min(depth[i+1],depth[i+w]),
                1.414214f+min(depth[i+w-1],depth[i+w+1]))
        }
    }
    val radius=max(1f,h*(.026f+(weight.weight-300).coerceIn(0,500)*.000094f))
    val r=max(1,(radius*.255f).roundToInt())
    for(y in 0 until h) for(x in 0 until w){
        val i=y*w+x
        if(depth[i]<=0f){ pixels[i]=0xff808000.toInt();continue }
        val dx=depth[i-min(r,x)]-depth[i+min(r,w-1-x)]
        val dy=depth[i-min(r,y)*w]-depth[i+min(r,h-1-y)*w]
        val gain=127f/max(sqrt(dx*dx+dy*dy),r*.60f)
        val red=(128f+dx*gain).roundToInt().coerceIn(0,255)
        val green=(128f+dy*gain).roundToInt().coerceIn(0,255)
        val blue=(255f*(depth[i]-.42f)/radius).roundToInt().coerceIn(0,255)
        pixels[i]=(255 shl 24) or (red shl 16) or (green shl 8) or blue
    }
    bitmap.setPixels(pixels,0,w,0,0,w,h)
    return bitmap
}

@RequiresApi(33)
private class Lens(src:String,image:ImageBitmap?) {
    private val program=LIGHT.replace("float3 field(float2 p)",
        (if(image==null)GLOW_FINISH else PHOTO)+"float3 field(float2 p)")
    val shader=RuntimeShader(program+src).apply {
        if(image!=null){
            setInputShader("wallpaper",BitmapShader(image.asAndroidBitmap(),TileMode.CLAMP,TileMode.CLAMP).apply {
                filterMode=BitmapShader.FILTER_MODE_LINEAR
            })
            setFloatUniform("wallpaperSize",image.width.toFloat(),image.height.toFloat())
        }
    }
    val brush=ShaderBrush(shader)
    private fun color(name:String,c:Color)=shader.setFloatUniform(name,c.red,c.green,c.blue)
    fun bind(ambient:Ambient, offset:Offset) {
        val vp=ambient.viewport
        shader.setFloatUniform("screenSize",vp.width.coerceAtLeast(1).toFloat(),vp.height.coerceAtLeast(1).toFloat())
        shader.setFloatUniform("originPx",offset.x,offset.y)
        color("sky",ambient.sky.value)
        color("haze",ambient.haze.value)
        color("sea",ambient.sea.value)
        val flow=ambient.drift
        shader.setFloatUniform("spotA",flow.ax,flow.ay)
        shader.setFloatUniform("spotB",flow.bx,flow.by)
        shader.setFloatUniform("spotC",flow.cx,flow.cy)
    }
}

@Composable
fun DeskBackdrop(colors:List<Color>,modifier:Modifier=Modifier,image:ImageBitmap?=null,moving:Boolean=false,content:@Composable BoxScope.()->Unit) {
    val p=colors.takeIf{it.size>=3}?:fallbackColors
    val a=animateColorAsState(p.first(),tween(1150),label="光色一")
    val b=animateColorAsState(p[p.size/2],tween(1300),label="光色二")
    val c=animateColorAsState(p.last(),tween(1500),label="光色三")
    val view=LocalView.current
    val weather=weatherPhase().takeIf{moving}
    val light=remember(a,b,c,image,weather){Ambient(a,b,c,image,weather)}
    val gpu=view.isHardwareAccelerated
    val wall=remember(gpu,image){
        if(Build.VERSION.SDK_INT>=33 && gpu) runCatching{Lens(WALL,image)}.getOrNull() else null
    }
    // The animated state is only read in draw/layer callbacks: no UI tree
    // composition or per-tick album decoding. Stop the clock when paused.
    LaunchedEffect(light,moving,view){
        if(!moving || weather!=null || !ValueAnimator.areAnimatorsEnabled())return@LaunchedEffect
        val power=view.context.getSystemService(PowerManager::class.java)
        delay(320L)
        var last=0L
        var phase=0f
        var tick=0
        var interval=41L
        while(isActive){
            val now=withFrameNanos{it}
            if(tick++%48==0){
                interval=if(power?.isPowerSaveMode==true || (Build.VERSION.SDK_INT>=29 &&
                    (power?.currentThermalStatus?:0)>=PowerManager.THERMAL_STATUS_MODERATE))83L else 41L
            }
            if(last!=0L)phase=(phase+(now-last).coerceAtMost(200_000_000L)*2.41661e-10f)%628.31854f
            last=now
            light.baseFlow=Flow(phase)
            delay(interval-7L)
        }
    }
    val backdrop=rememberGraphicsLayer()
    val scene=remember(backdrop,view){GlassScene(backdrop,view)}
    CompositionLocalProvider(LocalAmbient provides light, LocalGlassScene provides scene) {
        Box(modifier.fillMaxSize().onGloballyPositioned {
            light.viewport=it.size
            light.origin=it.positionInRoot()
            scene.origin=light.origin
        }) {
            // Keep the sampled source and all consumers as siblings. Only the
            // wallpaper, light and sky are reachable from a sampling pass.
            val capture=if(gpu && Build.VERSION.SDK_INT>=33)Modifier.drawWithContent {
                backdrop.record { this@drawWithContent.drawContent() }
                scene.ready=true
                drawLayer(backdrop)
            } else Modifier
            Box(Modifier.matchParentSize().then(capture)) {
                // The moving field has no fine detail. Isolate its invalidations
                // and rasterise the pools once at <= 480 px across. The system
                // scales the cached layer; photos, glass and UI stay native.
                val fieldLayer=if(image==null)Modifier.layout { measurable, constraints ->
                    val w=constraints.maxWidth.coerceAtLeast(1)
                    val h=constraints.maxHeight.coerceAtLeast(1)
                    val factor=min(1f,480f/max(w,h))
                    val rw=(w*factor).roundToInt().coerceAtLeast(1)
                    val rh=(h*factor).roundToInt().coerceAtLeast(1)
                    val field=measurable.measure(Constraints.fixed(rw,rh))
                    layout(w,h){
                        field.placeWithLayer(0,0){
                            transformOrigin=TransformOrigin(0f,0f)
                            scaleX=w.toFloat()/rw
                            scaleY=h.toFloat()/rh
                            compositingStrategy=CompositingStrategy.Offscreen
                        }
                    }
                } else Modifier.graphicsLayer { }
                Spacer(Modifier.matchParentSize().then(fieldLayer).drawBehind {
                    val vp=light.viewport
                    if(Build.VERSION.SDK_INT>=33 && wall!=null && vp!=IntSize.Zero && size.width>0f && size.height>0f) {
                        wall.bind(light,Offset.Zero)
                        wall.shader.setFloatUniform("pixelStep",vp.width/size.width,vp.height/size.height)
                        drawRect(wall.brush)
                    } else {
                        val f=light.drift
                        drawRect(Brush.verticalGradient(listOf(a.value,c.value)))
                        drawRect(Brush.radialGradient(listOf(b.value,Color.Transparent),
                            center=Offset(f.ax*size.width,f.ay*size.height),radius=size.height*.74f))
                    }
                })
                if(wall==null && image!=null)
                    Image(image,null,Modifier.matchParentSize(),contentScale=ContentScale.Crop,alpha=.68f)
                WeatherBehind()
            }
            content()
        }
    }
}

// The outline is a native, antialiased mask. Only the refraction normals
// use the reduced resolution image. The fallback uses no stroke pass.
private fun androidx.compose.ui.graphics.drawscope.DrawScope.softNumeral(line:TextLayoutResult){
    drawText(line,brush=Brush.linearGradient(listOf(
        Color(0xf6ffffff),Color(0x9fcddcf5),Color(0xebffffff),Color(0x9cd4e2ff))))
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.numeralShade(line:TextLayoutResult){
    val h=line.size.height.toFloat()
    drawText(line,color=Color(0x10091230),shadow=Shadow(Color(0x40071836),
        Offset(h*.006f,h*.017f),(h*.035f).coerceIn(1f,24f)))
}

@Composable
fun GlassText(text:String,size:TextUnit,weight:FontWeight,modifier:Modifier=Modifier) {
    val window=rememberGlassWindow(letters=true)
    val night=LocalGlassScene.current?.night==true
    var layout by remember(text,size,weight){mutableStateOf<TextLayoutResult?>(null)}
    val profile=remember(layout,weight,window){
        if(window!=null)layout?.takeIf{it.size.width>0&&it.size.height>0}
            ?.let{runCatching{glyphProfile(it,weight)}.getOrNull()} else null
    }
    var pos by remember { mutableStateOf(Offset.Zero) }
    val shaped=layout
    val optics=Modifier.onGloballyPositioned { pos=it.positionInRoot() }
        .drawBehind{if(shaped!=null && !night)numeralShade(shaped)}
        .graphicsLayer{compositingStrategy=CompositingStrategy.Offscreen}.drawWithContent {
            if(shaped==null || this.size.minDimension<=0f)drawContent()
            else if(Build.VERSION.SDK_INT<33 || window==null || profile==null ||
                !window.draw(this,pos,map=profile,line=shaped)){if(night)drawText(shaped,color=Color(0xffa12522)) else softNumeral(shaped)}
        }
    Text(text,modifier.weatherText(text,size,weight).then(optics),color=if(night)Color(0xffa12522) else Color.White.copy(.44f),fontSize=size,
        fontWeight=weight,fontFamily=FontFamily.SansSerif,lineHeight=size,textAlign=TextAlign.Center,
        maxLines=1,softWrap=false,onTextLayout={layout=it},
        style=TextStyle(platformStyle=PlatformTextStyle(includeFontPadding=false),fontFeatureSettings="tnum"))
}

// Unlike a wall clock, this line changes every second. Measure before the
// first draw, cache one refraction map per glyph, and keep each slot in its
// own layer. A tick never falls back to an unshaded white paragraph.
private class TimerGlyph(val line:TextLayoutResult, val profile:Bitmap?)

@Composable
internal fun TimerGlass(value:String, size:TextUnit) {
    val density=LocalDensity.current
    val gpu=LocalView.current.isHardwareAccelerated && Build.VERSION.SDK_INT>=33
    val measure=rememberTextMeasurer(cacheSize=12)
    val style=remember(size){TextStyle(fontSize=size,fontWeight=FontWeight.Medium,
        fontFamily=FontFamily.SansSerif,lineHeight=size,fontFeatureSettings="tnum",
        platformStyle=PlatformTextStyle(includeFontPadding=false))}
    // Only 0..9 and ':' can enter this cache. Discard it when scale changes.
    val glyphs=remember(measure,style,gpu){mutableMapOf<Char,TimerGlyph>()}
    val advance=remember(measure,style){
        ('0'..'9').maxOf { measure.measure(AnnotatedString(it.toString()),style,softWrap=false,maxLines=1).size.width }
    }
    Row(Modifier.semantics { contentDescription=value },verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
        for(ch in value) {
            val glyph=glyphs.getOrPut(ch){
                val line=measure.measure(AnnotatedString(ch.toString()),style,softWrap=false,maxLines=1)
                val map=if(gpu)runCatching{glyphProfile(line,FontWeight.Medium)}.getOrNull() else null
                TimerGlyph(line,map)
            }
            val slot=if(ch==':')glyph.line.size.width else advance
            Box(Modifier.requiredSize(with(density){slot.toDp()},with(density){glyph.line.size.height.toDp()}),
                contentAlignment=androidx.compose.ui.Alignment.Center) { TimerCell(glyph) }
        }
    }
}

@Composable
private fun TimerCell(glyph:TimerGlyph) {
    val line=glyph.line
    val map=glyph.profile
    val density=LocalDensity.current
    val window=rememberGlassWindow(letters=true)
    var pos by remember{mutableStateOf(Offset.Zero)}
    Spacer(Modifier.requiredSize(with(density){line.size.width.toDp()},with(density){line.size.height.toDp()})
        .onGloballyPositioned{pos=it.positionInRoot()}
        .drawBehind{numeralShade(line)}
        .graphicsLayer{compositingStrategy=CompositingStrategy.Offscreen}.drawBehind {
            if(Build.VERSION.SDK_INT<33 || map==null || window==null ||
                !window.draw(this,pos,map=map,line=line))softNumeral(line)
        })
}

fun Modifier.glass(shape:Shape=CircleShape,pressable:Boolean=true,selection:Boolean=false):Modifier=composed {
    val light=LocalAmbient.current
    val view=LocalView.current
    val window=rememberGlassWindow(nested=selection)
    val lens=remember(view,light?.image,window){
        if(window==null && Build.VERSION.SDK_INT>=33 && view.isHardwareAccelerated)
            runCatching{Lens(WINDOW_GLASS,light?.image)}.getOrNull() else null
    }
    var pos by remember { mutableStateOf(Offset.Zero) }
    var pressed by remember { mutableStateOf(false) }
    val lift=animateFloatAsState(if(pressable && pressed)1f else 0f,
        if(pressed)tween(112) else spring(dampingRatio=.79f,stiffness=430f),label="镜片抬起")
    this.onGloballyPositioned { pos=it.positionInRoot() }
        .graphicsLayer {
            val amount=lift.value
            scaleX=1f+amount*.046f
            scaleY=1f+amount*.059f
            if(pressable) {
                this.shape=shape
                shadowElevation=(1.7f+amount*4.2f).dp.toPx()
                ambientShadowColor=Color(0x72090819)
                spotShadowColor=Color(0x93050816)
            }
        }
        .pointerInput(pressable){
            if(pressable)awaitEachGesture {
                awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                pressed=true
                try {
                    while(awaitPointerEvent(PointerEventPass.Initial).changes.any{ it.pressed }) Unit
                } finally { pressed=false }
            }
        }.then(if(shape==CircleShape)Modifier.weatherButton(pressed) else Modifier).clip(shape).drawBehind {
            val outline=shape.createOutline(size,layoutDirection,this)
            val radius=(outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
            if(Build.VERSION.SDK_INT>=33 && window!=null &&
                window.draw(this,pos,radius,lift.value))return@drawBehind
            if(Build.VERSION.SDK_INT>=33 && lens!=null && light!=null && light.viewport!=IntSize.Zero) {
                lens.bind(light,pos-light.origin)
                lens.shader.setFloatUniform("bounds",size.width.coerceAtLeast(1f),size.height.coerceAtLeast(1f))
                lens.shader.setFloatUniform("radius",radius)
                lens.shader.setFloatUniform("dp",density)
                lens.shader.setFloatUniform("nested",if(selection)1f else 0f)
                lens.shader.setFloatUniform("lift",lift.value)
                drawOutline(outline,lens.brush)
            } else {
                // Non-AGSL devices still get a clear body with opposing lights.
                drawOutline(outline,Brush.verticalGradient(0f to Color(0xaddceaff),
                    .065f to Color(0x26253146),.46f to Color(0x18203452),
                    .87f to Color(0x27354259),1f to Color(0x6ce2efff)))
            }
        }
}
