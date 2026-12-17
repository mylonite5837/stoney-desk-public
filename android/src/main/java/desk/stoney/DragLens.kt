package desk.stoney

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt

// AGSL port of the capsule ray map, grazing light and displaced rail in
// yinzige/liquid-glass v10, OpticalField.java (0BSD). Input is the actual
// sub-tree, including all labels, selected text, icons and the track. A
// single output pass replaces the source pixels under the moving lens.
// It never samples its own output or copies an entire screen to the CPU.
private const val MOVING_CAPSULE = """
uniform shader sourceLayer;
uniform float4 lens;
uniform float4 tray;
uniform float4 timing;

float capsule(float2 point, float2 extent) {
    float radius = min(extent.x, extent.y);
    float2 q = abs(point) - extent + radius;
    return radius - length(max(q, float2(0.0))) - min(max(q.x,q.y),0.0);
}

float curve(float t) {
    float v = max(0.0,1.0-t*t);
    return v*v;
}

float rail(float depth, float inset, float power, float stepSize) {
    float shift = 4.65*smoothstep(0.0,9.1,inset / stepSize)*power;
    float err = (depth / stepSize - 0.59 - shift)/1.07;
    float f = max(0.0, 1.0-err*err/2.35);
    return f*f*f;
}

half4 main(float2 p) {
    float4 original=float4(sourceLayer.eval(p));
    float2 xy=p-lens.xy;
    float power=timing.x;
    float stepSize=timing.y;
    float isSwitch=timing.z;
    float isSlider=timing.w;
    float radius=min(lens.z,lens.w);
    float body=radius-0.4;
    float2 delta=xy-clamp(xy,-lens.zw+radius,lens.zw-radius);
    float d=length(delta);
    float inset=body-d;
    if(inset < -10.0*stepSize) return half4(original);
    float2 normal=delta/max(d,0.001);
    float shadowDistance=capsule(xy-float2(0.0,1.9*stepSize),lens.zw);
    float shadow=(0.16+0.12*power)*smoothstep(-8.0*stepSize,0.0,shadowDistance);
    float4 shaded=float4(original.rgb*(1.0-shadow),original.a+(1.0-original.a)*shadow);
    if(inset < -0.6) return half4(shaded);

    float t=min(1.017,d/max(body,1.0));
    float t2=t*t;
    float t3=t2*t;
    float t5=t3*t2;
    float rise=body*(0.041*t3+0.231*t5*t2);
    float2 ray=p+(float2(-0.173,-0.190)*xy+normal*rise)*power;
    float chroma=t5*smoothstep(-0.25,2.3,inset/stepSize);
    float2 split=chroma*power*stepSize*float2(
        2.15*normal.x-1.35*normal.y*(1.0-abs(normal.x)),
        1.45*normal.y*normal.x*normal.x);
    float4 color=float4(sourceLayer.eval(ray));
    if(chroma>0.035) {
        color.r=float(sourceLayer.eval(ray-split).r);
        color.b=float(sourceLayer.eval(ray+split).b);
    }
    float trayDepth=capsule(p-tray.xy,tray.zw);
    float freeRim=smoothstep(1.95,7.55,abs(trayDepth/stepSize-0.59));
    float crest=smoothstep(-0.53,1.92,inset/stepSize);
    float contact=smoothstep(0.0,6.2,inset/stepSize);
    float top=clamp(0.5-xy.y/(1.8*radius),0.0,1.0);
    float cap=smoothstep(0.32,0.88,abs(xy.x)/lens.z)*(1.0-0.4*abs(normal.x));
    float gap=stepSize*cap*(0.85+0.23*top)*power;
    float center=rail(trayDepth,inset,power,stepSize);
    float warm=rail(trayDepth-gap,inset,power,stepSize);
    float cool=rail(trayDepth+gap,inset,power,stepSize);
    float3 reflection=mix(float3(center),float3(warm,center,cool),0.28)*crest;
    float grazing=curve((inset/stepSize-0.62)/1.49);
    float shoulder=curve((inset/stepSize-3.35)/2.38);
    float brightness=dot(color.rgb,float3(0.21,0.72,0.07));
    float day=smoothstep(0.38,0.84,brightness);
    float shine=abs(dot(normal,float2(-0.47,-0.88)));
    float rim=grazing*mix(0.60,1.0,freeRim)*(0.58+0.42*shine);
    float fade=1.0-power;
    float gloss=(0.026+0.046*fade+0.24*isSwitch*fade+0.105*isSlider*fade)*contact;
    float3 highlight=float3(gloss+rim*(0.46+0.19*day))+reflection*(0.22+0.10*day)*power;
    float shade=shoulder*(0.08+0.05*day)+0.022*day*contact;
    color.rgb*=1.0-shade;
    color.rgb=mix(color.rgb,float3(0.985),clamp(highlight,0.0,0.95));
    float opacity=max(highlight.r,max(highlight.g,highlight.b));
    color.a=max(max(color.r,max(color.g,color.b)),color.a+(1.0-color.a)*opacity);
    return half4(mix(shaded,color,smoothstep(-0.55,0.54,inset)));
}
"""

internal enum class LensControl { TABS, TOGGLE, SLIDER }

private data class LensPose(
    val x:Float, val y:Float, val halfW:Float, val halfH:Float,
    val trayW:Float, val trayH:Float, val scale:Float, val power:Float
)

private fun LensControl.pose(size:Size, density:Float, fraction:Float, lift:Float, tension:Float):LensPose {
    val width=size.width
    val centerY=size.height/2f
    val unit=density
    val a=lift.coerceIn(0f,1f)
    val halfTray=when(this) {
        LensControl.TABS -> width*.5f-16f*unit
        LensControl.TOGGLE -> 28f*unit
        LensControl.SLIDER -> width*.5f-22f*unit
    }.coerceAtLeast(1f)
    val trayH=when(this) {
        LensControl.TABS -> 28f
        LensControl.TOGGLE -> 16f
        LensControl.SLIDER -> 3.5f
    }*unit
    val range=when(this) {
        LensControl.TABS -> (halfTray-4f*unit)*2f/3f
        LensControl.TOGGLE -> 12f*unit
        LensControl.SLIDER -> halfTray
    }
    val x=width*.5f+(2f*fraction.coerceIn(0f,1f)-1f)*range
    val halfWidth=when(this) {
        LensControl.TABS -> (halfTray-4f*unit)/3f+7f*unit*a
        LensControl.TOGGLE -> (13f+3.5f*a)*unit
        LensControl.SLIDER -> (17.5f+3f*a)*unit
    }
    val halfHeight=when(this) {
        LensControl.TABS -> 24f+9f*a
        LensControl.TOGGLE -> 13f+4.8f*a
        LensControl.SLIDER -> 12.5f+4f*a
    }*unit
    val stretch=.068f*tension.coerceIn(0f,1f)
    val hw=(halfWidth*(1f+stretch)).coerceAtMost(minOf(x,width-x)-.65f).coerceAtLeast(1f)
    val hh=minOf(halfHeight*(1f-.49f*stretch),centerY-1f,hw).coerceAtLeast(1f)
    return LensPose(x,centerY-a*unit*.6f,hw,hh,halfTray,trayH,
        (density*.82f).coerceIn(.85f,2f),.24f+a*.76f)
}

@RequiresApi(33)
private class MovingOptics {
    private val shader=RuntimeShader(MOVING_CAPSULE)
    fun effect(p:LensPose, control:LensControl, size:Size):androidx.compose.ui.graphics.RenderEffect {
        shader.setFloatUniform("lens",p.x,p.y,p.halfW,p.halfH)
        shader.setFloatUniform("tray",size.width*.5f,size.height*.5f,p.trayW,p.trayH)
        shader.setFloatUniform("timing",p.power,p.scale,
            if(control==LensControl.TOGGLE)1f else 0f,if(control==LensControl.SLIDER)1f else 0f)
        return android.graphics.RenderEffect.createRuntimeShaderEffect(shader,"sourceLayer").asComposeRenderEffect()
    }
}

private fun Modifier.lensTouch(press:(Boolean)->Unit):Modifier=pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
        press(true)
        try {
            while(awaitPointerEvent(PointerEventPass.Initial).changes.any{it.pressed}) Unit
        } finally {press(false)}
    }
}

// Tap timing from GlassTiming.java. Any new touch interrupts the old
// return curve from its current value, including while a tab is snapping.
@Composable
internal fun Modifier.dragLens(
    control:LensControl, active:Boolean=false, enabled:Boolean=true, key:Any?=null,
    position:()->Float
):Modifier {
    val view=LocalView.current
    val optics=remember(view) {
        if(Build.VERSION.SDK_INT>=33 && view.isHardwareAccelerated)
            runCatching{MovingOptics()}.getOrNull() else null
    }
    var pointer by remember{mutableStateOf(false)}
    val lift=remember{Animatable(0f)}
    val stretch=remember{Animatable(0f)}
    val held=enabled && (pointer || active)
    var previous by remember{mutableStateOf(key)}
    LaunchedEffect(held,key) {
        val moved=key!=previous
        previous=key
        val current=lift.value.coerceIn(0f,1f)
        if(held || moved)lift.animateTo(1f,tween(((1f-current)*112).roundToInt(),easing=FastOutSlowInEasing))
        if(!held && lift.value>0f)lift.animateTo(0f,tween(if(moved)292 else 205,easing=FastOutSlowInEasing))
    }
    LaunchedEffect(active,key) {
        if(active)stretch.animateTo(1f,tween(118))
        else {
            if(lift.value>0f && stretch.value<.03f)stretch.animateTo(.65f,tween(94))
            if(stretch.value>0f)stretch.animateTo(0f,tween(220))
        }
    }
    val rtl=androidx.compose.ui.platform.LocalLayoutDirection.current==LayoutDirection.Rtl
    fun geometry(extent:Size, density:Float):LensPose {
        val fraction=position()
        return control.pose(extent,density,if(rtl)1f-fraction else fraction,lift.value,stretch.value)
    }
    val observed=if(enabled)this.lensTouch{pointer=it} else this
    if(Build.VERSION.SDK_INT>=33 && optics!=null) {
        return observed.graphicsLayer {
            if(size.minDimension>0f)renderEffect=optics.effect(geometry(size,density),control,size)
        }
    }
    // Native AGSL is unavailable before Android 13. Keep the same geometry,
    // tactile timing, semantics and hit target using a light-weight lens.
    return observed.drawWithContent {
        drawContent()
        val p=geometry(size,density)
        val top=Offset(p.x-p.halfW,p.y-p.halfH)
        val box=Size(2*p.halfW,2*p.halfH)
        val arc=CornerRadius(p.halfH,p.halfH)
        val alpha=if(control==LensControl.TOGGLE).44f else .13f
        drawRoundRect(Brush.verticalGradient(listOf(Color.White.copy(alpha+.08f),
            Color.White.copy(alpha*.43f),Color.White.copy(alpha)),top.y,top.y+box.height),top,box,arc)
        drawRoundRect(Color.White.copy(.4f),top,box,arc,style=Stroke(density.coerceAtLeast(1f)))
    }
}
