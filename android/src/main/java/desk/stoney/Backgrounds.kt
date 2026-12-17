package desk.stoney

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sin
import kotlin.random.Random

// All three scenes are drawn on demand. The previews use the same geometry
// as full-size landscapes, without ever decoding or scaling a full wallpaper.
private object Landscapes {
    private val cache = object : LruCache<Int, Bitmap>(17 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount
    }

    @Synchronized
    fun load(index: Int, thumbnail: Boolean): ImageBitmap {
        val id = index * 2 + if (thumbnail) 1 else 0
        val w = if (thumbnail) 300 else 1800
        val result = cache.get(id) ?: Bitmap.createBitmap(w, w * 2 / 3, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.scale(w / 1500f, w / 1500f)
            Horizon(canvas, index).draw()
            cache.put(id, it)
        }
        return result.asImageBitmap()
    }
}

private class Horizon(val canvas: Canvas, val scene: Int) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val random = Random(208 + scene)
    private fun solid(argb: Int) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = argb
    }
    private fun gradient(top: Float, bottom: Float, vararg rgb: Int) {
        solid(Color.WHITE)
        val colors = IntArray(rgb.size) { rgb[it] or Color.BLACK }
        paint.shader = LinearGradient(0f, top, 0f, bottom, colors, null, Shader.TileMode.CLAMP)
    }
    private fun glow(x: Float, y: Float, r: Float, argb: Int) {
        solid(Color.WHITE)
        paint.shader = RadialGradient(x, y, r, argb, argb and 0x00ffffff, Shader.TileMode.CLAMP)
        canvas.drawCircle(x, y, r, paint)
    }
    private fun stars() {
        repeat(145) {
            val size = random.nextFloat()
            solid(Color.argb((size * 104).toInt(), 211, 235, 255))
            canvas.drawCircle(random.nextFloat() * 1500, random.nextFloat() * 340, size * 1.55f, paint)
        }
    }
    fun draw() {
        when (scene) {
            1 -> range()
            2 -> sunrise()
            3 -> tide()
        }
        glow(105f, 890f, 1000f, 0x44061327)
        glow(1450f, -50f, 650f, 0x2708091c)
    }

    // Different wavelengths keep the silhouettes irregular even at thumbnail size.
    private fun range() {
        gradient(0f, 810f, 0x101931, 0x343760, 0x99637d, 0xe99a78)
        canvas.drawPaint(paint)
        glow(1140f, 525f, 600f, 0x77ffac79)
        stars()
        glow(1020f, 219f, 115f, 0x33fff3dd)
        solid(0xfff1ded5.toInt())
        canvas.drawCircle(1020f, 219f, 24f, paint)
        val palette = intArrayOf(0x8e6180, 0x684f77, 0x4b416a, 0x34355a, 0x222a4b, 0x131c34)
        palette.forEachIndexed { layer, color ->
            val ridge = Path()
            ridge.moveTo(-5f, 1010f)
            for (x in -5..1505 step 3) {
                val p = x / 230.0 + layer * 1.7
                val height = 402 + layer * 89 + sin(p) * 80 + sin(2.7 * p) * 36 +
                    sin(6.5 * p) * 21 + sin(p * 17.1) * 5 + sin(p * 53.7) * 2 + random.nextFloat() * 2
                ridge.lineTo(x.toFloat(), height.toFloat())
            }
            ridge.lineTo(1505f, 1010f)
            ridge.close()
            gradient(320f + 89 * layer, 630f + 89 * layer, color, color + 0x100c10)
            canvas.drawPath(ridge, paint)
        }
    }

    private fun sunrise() {
        gradient(0f, 560f, 0x131c3e, 0x573f72, 0xb25e79, 0xf49c72)
        canvas.drawPaint(paint)
        glow(974f, 465f, 510f, 0x6affc66b)
        glow(974f, 465f, 185f, 0x60ffdf8d)
        solid(0xffffdfa8.toInt())
        canvas.drawCircle(974f, 465f, 67f, paint)
        gradient(558f, 1000f, 0x965971, 0x514572, 0x252e56, 0x0d1c36)
        canvas.drawRect(0f, 558f, 1500f, 1000f, paint)
        repeat(1300) {
            val d = random.nextFloat()
            val x = random.nextFloat() * 1500
            val y = 559f + 440f * d * d
            val w = 4 + random.nextFloat() * (12f + d * 52)
            solid(0x19ffd4d2)
            canvas.drawRoundRect(x, y, x + w, y + 1 + d * 2, 2f, 2f, paint)
        }
        repeat(325) {
            val d = random.nextFloat()
            val y = 560f + 421f * d * d
            val x = 974f + (random.nextFloat() - .5f) * (143f + 220f * d)
            val w = 4f + random.nextFloat() * (20 + 78 * d)
            solid(Color.argb((168 * (1 - d)).toInt(), 255, 203, 137))
            canvas.drawRoundRect(x - w / 2, y, x + w / 2, y + 2 + d, 2f, 2f, paint)
        }
        val land = Path().apply {
            moveTo(0f, 350f)
            cubicTo(350f, 302f, 455f, 555f, 778f, 562f)
            lineTo(0f, 562f)
            close()
        }
        gradient(340f, 563f, 0x503660, 0x774562)
        canvas.drawPath(land, paint)
        val coast = Path().apply {
            moveTo(0f, 443f)
            cubicTo(168f, 404f, 276f, 586f, 609f, 589f)
            lineTo(0f, 589f)
            close()
        }
        gradient(444f, 590f, 0x2b294e, 0x443053)
        canvas.drawPath(coast, paint)
    }

    private fun tide() {
        gradient(0f, 960f, 0x051631, 0x113b5a, 0x127178, 0x072740)
        canvas.drawPaint(paint)
        glow(1150f, 218f, 575f, 0x6042b9bb)
        stars()
        val colors = intArrayOf(0x238b94, 0x2fa7a6, 0x15818e, 0x155675, 0x16415a, 0x102644)
        colors.forEachIndexed { i, tint ->
            val wave = Path().apply {
                moveTo(-20f, 683f - i * 59)
                cubicTo(470f, 180f + i * 40, 925f, 880f + i * 70, 1520f, 159f + i * 119)
                lineTo(1520f, 1020f)
                lineTo(-20f, 1020f)
                close()
            }
            gradient(330f + i * 49, 850f + 47 * i, tint, 0x092039)
            canvas.drawPath(wave, paint)
            solid(0x33a2f2e8)
            paint.strokeWidth = 1.6f
            paint.style = Paint.Style.STROKE
            canvas.drawPath(wave, paint)
            solid(0x0ab3efe8)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = .9f
            canvas.save()
            repeat(12) {
                canvas.translate(0f, 3f + it * .5f)
                canvas.drawPath(wave, paint)
            }
            canvas.restore()
        }
    }
}

@Composable
internal fun landscape(index: Int, thumbnail: Boolean = false): ImageBitmap? =
    key(index, thumbnail) {
        val image by produceState<ImageBitmap?>(null) {
            value = withContext(Dispatchers.Default) { Landscapes.load(index, thumbnail) }
        }
        image
    }

@Suppress("UNUSED_PARAMETER")
@Composable
fun backgroundImage(context: Context, index: Int, album: ImageBitmap?, revision: Int = 0): ImageBitmap? =
    when (index) {
        in 1..3 -> landscape(index)
        4 -> album
        else -> null
    }
