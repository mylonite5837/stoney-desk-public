package desk.stoney

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random

// Only record this RenderNode again when the weather clock ticks. The sky
// never reads or copies the wallpaper or the music layer beneath it.
@Composable
internal fun WeatherSky(snow:Boolean, light:Boolean=false, time:()->Float) {
    val field=remember(snow){Precipitation(snow)}
    ComposeCanvas(Modifier.fillMaxSize().graphicsLayer()){
        field.draw(drawContext.canvas.nativeCanvas, size.width, size.height, time(),light)
    }
}

// A depth plane shares a single tiny texture. Generate optical falloff once,
// avoiding per-frame gradients, blur passes and full-screen intermediate images.
private fun sprite(snow:Boolean,softness:Float):Bitmap {
    val w=if(snow)32 else 28
    val h=if(snow)32 else 84
    val pixels=IntArray(w*h)
    for(j in 0 until h) for(i in 0 until w){
        val x=(i+.5f)/w
        val y=(j+.5f)/h
        val light=if(snow){
            val u=x*2-1
            val v=y*2-1
            val d=u*u+v*v
            val core=exp(-d*d*13f)
            val halo=exp(-d*4.7f)
            (core+(halo-core)*softness)*(1f-d*d).coerceAtLeast(0f)
        }else{
            // The leading end is lower left. The faint trail falls away
            // in both width and brightness towards the upper right.
            val u=(x-(.81f-.62f*y))/(.065f+.076f*softness+.035f*y)
            val fade=((1f-y)*6f).coerceAtMost(1f)
            exp(-u*u)*y*fade
        }
        val alpha=(light*255f+.5f).toInt().coerceIn(0,255)
        pixels[j*w+i]=(alpha shl 24) or 0xECF6FF
    }
    return Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
}

private class Plane(
    snow:Boolean, random:Random, count:Int, val speed:Float, val extent:Float,
    softness:Float, val intensity:Int
){
    val image=sprite(snow,softness)
    // Store independent fall periods, sizes and flutter phases in flat arrays.
    val x=FloatArray(count){random.nextFloat()}
    val y=FloatArray(count){random.nextFloat()}
    val velocity=FloatArray(count){speed*(.78f+.44f*random.nextFloat())}
    val length=FloatArray(count){extent*(.73f+.52f*random.nextFloat())}
    val phase=FloatArray(count){random.nextFloat()*6.283185f}
}

private class Precipitation(val snow:Boolean){
    private val planes=Random(0x5A17).run{
        if(snow) arrayOf(
            Plane(true,this,44,.023f,.0032f,.35f,112),
            Plane(true,this,30,.040f,.0050f,.18f,181),
            Plane(true,this,17,.057f,.0082f,.50f,163),
            Plane(true,this, 8,.079f,.0210f,1.0f, 65)
        ) else arrayOf(
            Plane(false,this,42,.22f,.012f,.30f, 62),
            Plane(false,this,32,.36f,.022f,.05f, 91),
            Plane(false,this,14,.53f,.035f,.74f, 58)
        )
    }
    private val dst=RectF()
    private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
    private fun wrap(x:Float)=x-floor(x)

    fun draw(canvas:Canvas,w:Float,h:Float,t:Float,light:Boolean){
        if(w<1f || h<1f)return
        val fade=(t*.8f).coerceIn(0f,1f)
        // Shared crosswind. Rain trails use the derivative of horizontal
        // displacement so that their angle follows the actual motion.
        val gust=sin(t*.61f)
        val wind=if(snow) .16f*t+.30f*gust+.14f*sin(t*.27f)
                 else -.19f*t+.053f*gust
        val slope=(.19f-.053f*.61f*cos(t*.61f))/.62f
        for(p in planes){
            paint.alpha=(p.intensity*fade*(if(light).88f else 1f)).toInt()
            // Wrap outside the visible screen, including the longest trail.
            val pad=p.extent*.72f
            val span=w/h+2f*pad
            val fall=1f+2f*pad
            val count=if(light)(p.x.size*2+2)/3 else p.x.size
            for(i in 0 until count){
                val v=p.velocity[i]
                var x=v*wind
                var y=t*v
                val length=p.length[i]*h
                if(snow){
                    val drift=t*(.56f+v*6f)+p.phase[i]
                    x+=v*(.20f*sin(drift)+.085f*cos(drift*1.63f))
                    y+=v*.063f*cos(drift*1.4f)
                }
                val cx=(wrap(p.x[i]+x/span)*span-pad)*h
                val cy=(wrap(p.y[i]+y/fall)*fall-pad)*h
                val rx=if(snow)length*.5f else length*.5f*slope
                val ry=length*.5f
                dst.set(cx-rx,cy-ry,cx+rx,cy+ry)
                canvas.drawBitmap(p.image,null,dst,paint)
            }
        }
    }
}
