package desk.stoney

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader.TileMode
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

// The source display list contains just the backdrop and its particle plane.
// No Window screenshot, readback, recursion into the controls, or bitmap copies.
internal class GlassScene(val layer:GraphicsLayer,val owner:android.view.View,val night:Boolean=false){
    var origin by mutableStateOf(Offset.Zero)
    var ready by mutableStateOf(false)
}
internal val LocalGlassScene=staticCompositionLocalOf<GlassScene?> { null }

@Composable
private fun ownScene():GlassScene? {
    val scene=LocalGlassScene.current
    val view=LocalView.current
    return scene?.takeIf{it.owner===view && view.isHardwareAccelerated}
}

// A selector can record this under its own labels and track to create a
// second, local lens. Never replay another ViewRoot's render node in a dialog.
internal fun Modifier.glassGround():Modifier=composed {
    val scene=ownScene()
    if(scene==null)this else {
        var pos by remember{mutableStateOf(Offset.Zero)}
        this.onGloballyPositioned{pos=it.positionInRoot()}.drawBehind {
            if(!scene.ready)return@drawBehind
            val d=scene.origin-pos
            clipRect { translate(d.x,d.y){drawLayer(scene.layer)} }
        }
    }
}

// Adapted for AGSL from yinzige/liquid-glass v10 (0BSD), OpticalField.java:
// continuous t^3 + t^7 capsule rays, tangential colour separation, shoulder,
// grazing and displaced rail. A clipped GPU source replaces the CPU sampler.
private const val SAMPLES="""
uniform shader under;
uniform float2 bounds;
uniform float pad;
uniform float dp;
float curve(float x) {
    float k=max(0.0,1.0-x*x);
    return k*k;
}
float luma(float3 c) {return dot(c,float3(0.22,0.70,0.08));}
float3 sampleAt(float2 xy) {
    float2 safe=clamp(xy,float2(0.5),bounds+2.0*pad-0.5);
    return float3(under.eval(safe).rgb);
}
float3 spectrum(float2 p, float2 aberration) {
    float3 c=sampleAt(p);
    if(dot(aberration,aberration)>.012) {
        c.r=sampleAt(p-aberration).r;
        c.b=sampleAt(p+aberration).b;
    }
    return c;
}
"""
private const val DROP="""
uniform float radius;
uniform float lift;
uniform float nested;
half4 main(float2 uv) {
    float2 h=bounds*0.5;
    float2 p=uv-h-pad;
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
    float rise=span*(.041*t3+.231*t5*t2);
    float depth=inward/dp;
    float power=.74+.16*nested+.22*lift;
    float2 pull=clamp(p,float2(-2.4*span),float2(2.4*span))*float2(-.173,-.190);
    float2 ray=uv+(pull+n*rise)*power;
    float2 fringe=float2(2.15*n.x-1.35*n.y*(1.0-abs(n.x)),1.45*n.y*n.x*n.x);
    float3 c=spectrum(ray,fringe*(t5*smoothstep(-.25,2.30,depth)*dp*power));
    float top=clamp(.5-p.y/(h.y*1.8),0.0,1.0);
    float rim=curve((depth-.62)/1.49);
    float shoulder=curve((depth-3.35)/2.38);
    float shift=4.65*smoothstep(0.0,9.1,depth)*power;
    float rail=curve((depth-.85-.59-shift)/1.62);
    float direct=dot(n,float2(-.52,-.854));
    float gleam=direct*direct;
    gleam*=gleam;
    float daylight=smoothstep(.28,.88,luma(c));
    float roll=t2*(1.0-t5);
    c*=1.0-.14*shoulder-.29*roll;
    c*=1.02-.19*daylight-.07*(1.0-top)+.035*lift;
    float reflection= (.22+.52*gleam+.12*top)*rim+
        (.12+.16*gleam)*rail+.22*roll*gleam;
    c=mix(c,float3(.94,.976,1.0),clamp(reflection+.025*top+.025*nested,.0,.88));
    // Composite with the live, unwarped background at the centre.
    float a=clamp(.53+.34*t+.1*lift+.08*nested,0.0,1.0);
    return half4(c*a,a);
}
"""
private const val LETTER="""
uniform shader profile;
uniform float2 mapScale;
uniform float night;
half4 main(float2 uv) {
    float2 p=uv-pad;
    float3 mapValue=float3(profile.eval(p*mapScale).rgb);
    // The cached map normal points inward. Reverse it for surface rays.
    float2 n=1.0-mapValue.xy*2.0;
    float t=1.0-clamp(mapValue.z,0.0,1.0);
    float t2=t*t;
    float t3=t2*t;
    float t5=t3*t2;
    // A gently magnifying face and one bright, directional meniscus.
    // The stored normal points outward. Bending the face as a whole
    // keeps sharp wallpaper detail continuous across each stroke.
    float2 q=p/bounds-.5;
    float2 face=float2(.068*q.x+.042*q.y, .075*q.y-.024*q.x);
    float2 ray=uv-bounds.y*(face+n*(.008*t+.036*t3+.027*t5));
    float3 c=spectrum(ray,n*(.72*dp*t5));
    float b=luma(c);
    float incidence=clamp(dot(n,float2(-.52,-.854)),-1.0,1.0);
    float key=max(0.0,incidence);
    float bounce=max(0.0,-incidence);
    float edge=smoothstep(.76,.975,t);
    float y=q.y+.5;
    float diagonal=y+.27*q.x;
    float skylight=1.0-smoothstep(.09,.71,diagonal);
    float ribbon=curve((diagonal-.26)/.25);
    float reflected=curve((diagonal-.83)/.24);
    // A single broad softbox reflection, without concentric white bands.
    float faceLight=.105+.112*(1.0-b)+.104*skylight+.083*ribbon+.054*reflected;
    float rim=edge*(.20+.50*key+.32*bounce*bounce);
    float glint=.105*t2*key*key+.075*t2*bounce;
    c=mix(float3(b),c,1.13);
    c*=1.04-.14*smoothstep(.54,.98,b)-.1*t2*(1.0-edge);
    float3 light=mix(float3(.82,.94,1.0),float3(1.0),.36+.64*edge);
    c=mix(c,light,clamp(faceLight+rim+glint,.0,.96));
    if(night>.5){
        float ember=.34+.14*skylight+.34*rim+.12*ribbon;
        c=float3(ember,.19*ember,.155*ember);
    }
    float a=.96+.04*t;
    return half4(clamp(c,0.0,1.0)*a,a);
}
"""

// Render windows are local to the control. The effect and source crop are
// reused across ambient frames: only geometry, a new glyph or a touch changes
// uniforms. Glyph alpha is the native text mask from the enclosing layer.
@RequiresApi(33)
internal class GlassWindow(private val scene:GlassScene,private val crop:GraphicsLayer,
                           private val letters:Boolean,private val nested:Boolean) {
    private val shader=RuntimeShader(SAMPLES+if(letters)LETTER else DROP)
    private var lastSize=IntSize.Zero
    private var lastMap:Bitmap?=null
    private var lastPosition=Offset.Unspecified
    private var lastRadius=-1f
    private var lastDensity=-1f
    private var lastLift=-1
    private var inset=0
    private var unsupported=false
    fun draw(scope:DrawScope,position:Offset,radiusPx:Float=0f,lift:Float=0f,
             map:Bitmap?=null,line:TextLayoutResult?=null):Boolean=with(scope){
        val w=size.width.roundToInt()
        val h=size.height.roundToInt()
        if(unsupported || w<2 || h<2 || !scene.ready || scene.layer.size==IntSize.Zero ||
            letters && (map==null || line==null))return@with false
        val now=IntSize(w,h)
        val strength=(lift.coerceIn(0f,1f)*14f).roundToInt()
        val geometry=now!=lastSize || lastDensity!=density || radiusPx!=lastRadius
        if(geometry || strength!=lastLift || lastMap!==map){
            inset=ceil(if(letters)h*.138f else min(radiusPx,32f*density)*.19f+3f*density).toInt()
            // Some vendor drivers reject a nested bitmap input even when
            // RuntimeShader itself compiles. Disable that window once only.
            try {
                shader.setFloatUniform("bounds",w.toFloat(),h.toFloat())
                shader.setFloatUniform("pad",inset.toFloat())
                shader.setFloatUniform("dp",density)
                if(letters && map!=null) {
                    shader.setInputBuffer("profile",BitmapShader(map,TileMode.CLAMP,TileMode.CLAMP).apply{
                        filterMode=BitmapShader.FILTER_MODE_LINEAR
                    })
                    shader.setFloatUniform("night",if(scene.night)1f else 0f)
                    shader.setFloatUniform("mapScale",map.width/size.width,map.height/size.height)
                }else{
                    shader.setFloatUniform("radius",radiusPx)
                    shader.setFloatUniform("lift",strength/14f)
                    shader.setFloatUniform("nested",if(nested)1f else 0f)
                }
                crop.renderEffect=android.graphics.RenderEffect.createRuntimeShaderEffect(shader,"under").asComposeRenderEffect()
                crop.blendMode=if(letters)BlendMode.SrcIn else BlendMode.SrcOver
            }catch(_:RuntimeException){
                unsupported=true
                return@with false
            }
            lastSize=now
            lastDensity=density
            lastLift=strength
            lastRadius=radiusPx
            lastMap=map
        }
        val origin=scene.origin-position
        val pad=inset.toFloat()
        if(geometry || origin!=lastPosition){
            crop.record(size=IntSize(w+2*inset,h+2*inset)){
                translate(origin.x+pad,origin.y+pad){drawLayer(scene.layer)}
            }
            lastPosition=origin
        }
        if(line!=null)drawText(line,color=Color.White)
        translate(-pad,-pad){drawLayer(crop)}
        true
    }
}

@Composable
internal fun rememberGlassWindow(letters:Boolean=false,nested:Boolean=false):GlassWindow? {
    val scene=ownScene()
    if(scene==null || Build.VERSION.SDK_INT<33)return null
    val crop=rememberGraphicsLayer()
    return remember(scene,crop,letters,nested){
        runCatching{GlassWindow(scene,crop,letters,nested)}.getOrNull()
    }
}
