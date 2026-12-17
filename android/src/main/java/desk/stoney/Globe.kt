// Day and night are two equirectangular maps of the same sphere. Source
// acknowledgments and the redistribution license are in assets/earth-credits.txt.
package desk.stoney

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.math.*

internal data class EarthView(val lat:Double, val lon:Double)
internal data class SolarVector(val east:Double,val north:Double,val front:Double)

internal fun longitudeArc(degrees:Double):Double = degrees-360.0*floor((degrees+180.0)/360.0)

// USNO low-precision solar ephemeris and mean Greenwich sidereal time.
// https://aa.usno.navy.mil/faq/sun_approx and https://aa.usno.navy.mil/faq/GAST
// UTC as UT1 is adequate on a display refreshed once a minute. All angles in
// EarthView use degrees north/east. No dependence on either clock's time zone.
internal fun subsolarPoint(time:Instant):EarthView {
    val d=(time.epochSecond-946728000L)/86400.0
    val anomaly=Math.toRadians(357.529+.98560028*d)
    val lambda=Math.toRadians(280.459+.98564736*d+1.915*sin(anomaly)+.020*sin(2*anomaly))
    val obliquity=Math.toRadians(23.439-.00000036*d)
    val dec=asin(sin(obliquity)*sin(lambda))
    val ra=atan2(cos(obliquity)*sin(lambda),cos(lambda))
    val sidereal=280.46061837+360.98564736629*d
    return EarthView(Math.toDegrees(dec),longitudeArc(Math.toDegrees(ra)-sidereal))
}

// Rotate the sun and globe into the city's local east/north/up basis.
internal fun lightAtGlobe(city:EarthView,sun:EarthView):SolarVector {
    val delta=Math.toRadians(sun.lon-city.lon)
    val lat=Math.toRadians(city.lat)
    val dec=Math.toRadians(sun.lat)
    val h=cos(dec)*cos(delta)
    return SolarVector(cos(dec)*sin(delta),cos(lat)*sin(dec)-sin(lat)*h,
        sin(lat)*sin(dec)+cos(lat)*h)
}

internal class EarthMaps(val day:Bitmap,val night:Bitmap)

@Composable
internal fun rememberEarthMaps():EarthMaps? {
    val app=LocalContext.current.applicationContext
    val maps by produceState<EarthMaps?>(null,app){
        value=withContext(Dispatchers.IO) {
            runCatching {
                fun load(name:String)=app.assets.open(name).use{
                    checkNotNull(BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply {
                        // A global 2048 px equatorial circumference resolves a
                        // 652 px wide globe at centre. Both maps total 16 MiB.
                        inSampleSize=2
                        inScaled=false
                        inPreferredConfig=Bitmap.Config.ARGB_8888
                    }))
                }
                EarthMaps(load("earth-blue-marble.jpg"),load("earth-night.jpg"))
            }.getOrNull()
        }
    }
    return maps
}

private const val PLANET="""
uniform shader dayMap;
uniform shader nightMap;
uniform float2 tex;
uniform float side;
uniform float3 pose;
uniform float3 sun;
half4 main(float2 p){
    float2 xy=(p-0.5*side)*float2(2.0,-2.0)/side;
    float r=length(xy);
    if (r>1.0) return half4(0.0);
    float z=sqrt(max(0.0,1.0-r*r));
    float3 n=float3(xy,z);
    float lat=asin(clamp(pose.x*z+pose.y*xy.y,-1.0,1.0));
    float lon=pose.z+atan(xy.x,pose.y*z-pose.x*xy.y);
    float2 uv=float2(fract(0.5+lon*0.15915494309),0.5-lat*0.31830988618);
    float3 land=float3(dayMap.eval(uv*tex).rgb);
    float3 dark=float3(nightMap.eval(uv*tex).rgb);
    float a=dot(sun,n);
    float daylight=smoothstep(-0.105,0.105,a);
    float brightness=0.39+0.78*sqrt(max(a,0.0));
    float ocean=smoothstep(0.025,0.125,land.b-land.r);
    float specular=pow(max(0.0,dot(reflect(-sun,n),float3(0.0,0.0,1.0))),22.0);
    float3 noon=land*brightness+float3(.095,.19,.28)*ocean*specular;
    float lights=smoothstep(.12,.48,dark.r);
    float3 midnight=dark*float3(.64,.75,.85)+land*.051+float3(.008,.019,.057);
    midnight+=lights*float3(.81,.48,.15);
    float3 c=mix(midnight,noon,daylight);
    float dusk=1.0-smoothstep(.0,.125,abs(a+.01));
    c+=float3(.15,.068,.025)*dusk*dusk;
    float air=pow(1.0-z,3.0);
    c+=float3(.25,.55,.93)*air*(.48+.54*daylight);
    c+=float3(.65,.83,1.0)*pow(1.0-z,14.0);
    float mask=clamp((1.0-r)*side*.5,0.0,1.0);
    return half4(clamp(c,0.0,1.0)*mask,mask);
}
"""

@RequiresApi(33)
private class GlobeLens(maps:EarthMaps) {
    val shader=RuntimeShader(PLANET).apply {
        fun texture(bitmap:Bitmap)=BitmapShader(bitmap,Shader.TileMode.REPEAT,Shader.TileMode.CLAMP).apply {
            filterMode=BitmapShader.FILTER_MODE_LINEAR
        }
        setInputShader("dayMap",texture(maps.day))
        setInputShader("nightMap",texture(maps.night))
        setFloatUniform("tex",maps.day.width.toFloat(),maps.day.height.toFloat())
    }
    val brush=ShaderBrush(shader)
    fun set(diameter:Float,view:EarthView,solar:SolarVector){
        val lat=Math.toRadians(view.lat)
        shader.setFloatUniform("side",diameter)
        shader.setFloatUniform("pose",sin(lat).toFloat(),cos(lat).toFloat(),Math.toRadians(view.lon).toFloat())
        shader.setFloatUniform("sun",solar.east.toFloat(),solar.north.toFloat(),solar.front.toFloat())
    }
}

// Legacy devices paint a stationary orthographic globe on a worker. A failed
// AGSL compile never removes the map. No frame loop or GL surface is required.
private fun cpuPlanet(maps:EarthMaps,city:EarthView,sun:EarthView):ImageBitmap {
    val light=lightAtGlobe(city,sun)
    val size=512
    val pixels=IntArray(size*size)
    val lat=Math.toRadians(city.lat)
    val lon=Math.toRadians(city.lon)
    val sl=sin(lat)
    val cl=cos(lat)
    for(j in 0 until size)for(i in 0 until size){
        val x=(i+.5)*2/size-1
        val y=1-(j+.5)*2/size
        val radius=x*x+y*y
        if(radius>1.0)continue
        val z=sqrt(1-radius)
        val u=((lon+atan2(x,cl*z-sl*y))/(2*PI)+1.5)%1
        val v=.5-asin((sl*z+cl*y).coerceIn(-1.0,1.0))/PI
        val ix=(u*maps.day.width).toInt().coerceIn(0,maps.day.width-1)
        val iy=(v*maps.day.height).toInt().coerceIn(0,maps.day.height-1)
        val day=maps.day.getPixel(ix,iy)
        val night=maps.night.getPixel(ix,iy)
        val a=x*light.east+y*light.north+z*light.front
        val t=(.5+5*a).coerceIn(0.0,1.0)
        val k=t*t*(3-2*t)
        val bright=k*(.39+.78*sqrt(max(a,0.0)))+.05*(1-k)
        val air=(1-z).pow(3.0)
        val lit=(((night shr 16 and 255)-31)/91.0).coerceIn(0.0,1.0)
        fun channel(shift:Int,haze:Int,glow:Int,base:Int):Int {
            val value=(day shr shift and 255)*bright+air*haze+
                (1-k)*((night shr shift and 255)*.75+lit*glow+base)
            return value.roundToInt().coerceIn(0,255) shl shift
        }
        pixels[j*size+i]=0xff000000.toInt() or channel(16,66,210,2) or channel(8,140,123,5) or channel(0,235,39,14)
    }
    return Bitmap.createBitmap(pixels,size,size,Bitmap.Config.ARGB_8888).asImageBitmap()
}

@Composable
internal fun EarthDisc(city:EarthView,sun:EarthView,maps:EarthMaps?,modifier:Modifier) {
    val hardware=LocalView.current.isHardwareAccelerated
    val lens=remember(maps,hardware){
        if(Build.VERSION.SDK_INT>=33 && hardware && maps!=null)runCatching{GlobeLens(maps)}.getOrNull() else null
    }
    val still by produceState<ImageBitmap?>(null,city,sun,maps,lens){
        if(lens==null && maps!=null)value=withContext(Dispatchers.Default){cpuPlanet(maps,city,sun)}
    }
    // The map stops exactly on the selected city, including across the date line.
    val latitude=remember{Animatable(city.lat.toFloat())}
    val longitude=remember{Animatable(city.lon.toFloat()-18f)}
    LaunchedEffect(city,lens) {
        if(lens!=null) {
            val delta=longitudeArc(city.lon-longitude.value).toFloat()
            kotlinx.coroutines.coroutineScope {
                launch { latitude.animateTo(city.lat.toFloat(),tween(1150)) }
                launch { longitude.animateTo(longitude.value+delta,tween(1150)) }
            }
        }
    }
    Canvas(modifier.graphicsLayer{}) {
        val rad=size.minDimension*.5f
        if(rad<=0f)return@Canvas
        if(Build.VERSION.SDK_INT>=33 && lens!=null){
            val view=EarthView(latitude.value.toDouble(),longitude.value.toDouble())
            lens.set(rad*2,view,lightAtGlobe(view,sun))
            drawRect(lens.brush)
        }else if(still!=null){
            drawImage(still!!,dstSize=IntSize(size.width.roundToInt(),size.height.roundToInt()))
        }else {
            drawCircle(Brush.radialGradient(listOf(Color(0xff243d5d),Color(0xff102443),Color(0xff356093)),
                center=center,radius=rad),rad)
        }
        drawCircle(Color(0x668dccff),rad,style=Stroke(rad*.004f))
        val mark=rad*.0175f
        drawCircle(Color(0x50021630),mark*2.3f)
        drawCircle(Color.White,mark*1.65f,style=Stroke(rad*.005f))
        drawCircle(Color(0xffffc980),mark*.84f)
    }
}
