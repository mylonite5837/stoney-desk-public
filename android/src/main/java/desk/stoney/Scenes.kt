package desk.stoney

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val clockStamp = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val dayStamp = DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.CHINA)

// Design in physical proportions, including when Android's system font scale is large.
@Composable
private fun Dp.clockSize(): TextUnit = with(LocalDensity.current) { this@clockSize.toSp() }

// These modes cover the album backdrop. Sample their own surface instead.
@Composable
private fun ClockSurface(night:Boolean=false, ground:@Composable BoxScope.()->Unit,
                         clocks:@Composable BoxScope.()->Unit) {
    val layer=rememberGraphicsLayer()
    val view=LocalView.current
    val surface=remember(layer,view,night){GlassScene(layer,view,night)}
    Box(Modifier.fillMaxSize()){
        val capture=if(android.os.Build.VERSION.SDK_INT>=33 && view.isHardwareAccelerated)
            Modifier.onGloballyPositioned{surface.origin=it.positionInRoot()}.drawWithContent{
                layer.record{this@drawWithContent.drawContent()}
                surface.ready=true
                drawLayer(layer)
            } else Modifier
        Box(Modifier.matchParentSize().then(capture),content=ground)
        CompositionLocalProvider(LocalGlassScene provides surface){clocks()}
    }
}

@Composable
private fun FaceTime(time:String,size:TextUnit,weight:FontWeight=FontWeight.Medium) {
    val night=LocalGlassScene.current?.night==true
    Crossfade(time,animationSpec=tween(420),label="时间变化"){stamp->
        if(night && (android.os.Build.VERSION.SDK_INT<33 || !LocalView.current.isHardwareAccelerated))
            Text(stamp,color=Color(0xffa12522),fontSize=size,fontWeight=weight,maxLines=1)
        else GlassText(stamp,size,weight)
    }
}

@Composable
fun DigitalScene(now: LocalDateTime) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val extent = minOf(maxWidth, maxHeight * 1.64f)
        val gap = maxHeight * .05f
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Crossfade(now.format(clockStamp), animationSpec = tween(510), label = "digital minute") { stamp ->
                GlassText(stamp, (extent * .263f).clockSize(), FontWeight.SemiBold)
            }
            Spacer(Modifier.height(gap))
            Text(now.format(dayStamp), color = Color.White.copy(alpha = .93f),
                fontSize = (extent * .038f).clockSize(), maxLines = 1)
        }
    }
}

@Composable
fun NightScene(now: LocalDateTime) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        val extent = minOf(maxWidth, maxHeight * 1.75f)
        val size=(extent * .195f).clockSize()
        ClockSurface(night=true,ground={Spacer(Modifier.fillMaxSize().background(Color.Black))}){
            Box(Modifier.align(Alignment.Center)){FaceTime(now.format(clockStamp),size)}
        }
    }
}

@Composable
private fun PlanetClock(
    city:DeskCity, instant:java.time.Instant, sun:EarthView, maps:EarthMaps?, diameter:Dp,
    modifier:Modifier
) {
    val here=LocalDateTime.ofInstant(instant,ZoneId.of(city.zone))
    val view=EarthView(city.latitude,city.longitude)
    val lit=lightAtGlobe(view,sun)
    val accent=if(lit.front>0.0)Color(0xffffce94) else Color(0xffa3caff)
    Column(modifier,horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.Center) {
        Text(city.name, color=Color.White.copy(.95f),maxLines=1,
            modifier=Modifier.fillMaxWidth(.9f),textAlign=androidx.compose.ui.text.style.TextAlign.Center,
            overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            fontWeight=FontWeight.Medium,fontSize=(diameter*.066f).clockSize())
        FaceTime(here.format(clockStamp),(diameter*.235f).clockSize(),weight=FontWeight.Normal)
        Text(here.format(dayStamp),color=accent,fontSize=(diameter*.046f).clockSize(),maxLines=1)
        Spacer(Modifier.height(diameter*.076f))
        EarthDisc(view,sun,maps,Modifier.size(diameter).drawWithCache {
            val radius=size.minDimension*.5f
            val glow=Brush.radialGradient(.0f to Color.Transparent,
                .82f to Color(0x000f4489),.886f to Color(0x66286bb0),
                .90f to Color(0x2e327ed6),1f to Color.Transparent,
                radius=radius*1.129f)
            onDrawWithContent{
                drawCircle(glow,radius*1.13f)
                drawContent()
            }
        })
    }
}

@Composable
fun WorldScene(now:LocalDateTime) {
    val cities=rememberDeskCities()
    // Local wall-clock times are ambiguous during the autumn DST fold.
    // Read one UTC instant for both displays and their shared sun vector.
    val instant=remember(now.withSecond(0).withNano(0),ZoneId.systemDefault()){
        java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
    }
    val sun=remember(instant){subsolarPoint(instant)}
    val maps=rememberEarthMaps()
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xff030710))) {
        val edgePadding=maxWidth*.022f
        val diameter=minOf(maxWidth*.422f,maxHeight*.578f)
        ClockSurface(ground={
            Spacer(Modifier.fillMaxSize().drawWithCache {
                val random=kotlin.random.Random(317)
                val stars=List(360){ Offset(random.nextFloat()*size.width,random.nextFloat()*size.height) }
                val haze=Brush.radialGradient(listOf(Color(0xff11223b),Color(0xff090f21),Color(0xff030710)),
                    center=Offset(size.width*.5f,size.height*.68f),radius=size.width*.67f)
                onDrawBehind {
                    drawRect(haze)
                    stars.forEachIndexed{i,p->
                        drawCircle(Color.White.copy(.09f+(i%11)*.029f),size.height*(if(i%13==0).00135f else .0007f),p)
                    }
                }
            })
        }){
            Row(Modifier.fillMaxSize().padding(horizontal=edgePadding),
                verticalAlignment=Alignment.CenterVertically) {
                PlanetClock(cities.first,instant,sun,maps,diameter,Modifier.weight(1f))
                PlanetClock(cities.second,instant,sun,maps,diameter,Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun PhotoFrame(photo: ImageBitmap?, fallback: Int) {
    Crossfade(photo, Modifier.fillMaxSize().clipToBounds(), animationSpec = tween(960),
        label = "gallery change") { picture ->
        // One brief settling movement, then stop drawing until the next photo.
        val scale = remember(picture) { Animatable(1.035f) }
        LaunchedEffect(picture) { scale.animateTo(1f, animationSpec = tween(4300)) }
        val surface = Modifier.fillMaxSize().graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }
        if (picture == null) {
            landscape(fallback)?.let { Image(it, null, surface, contentScale = ContentScale.Crop) }
        } else {
            Image(picture, null, surface, contentScale = ContentScale.Crop)
        }
    }
}

@Composable
fun GalleryScene(now: LocalDateTime, photo: ImageBitmap? = null) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val left=maxWidth*.055f
        val bottomInset=maxHeight*.08f
        val extent = minOf(maxWidth,maxHeight * 1.8f)
        ClockSurface(ground={
            PhotoFrame(photo, 2)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                .58f to Color.Transparent, 1f to Color(0x84030C23))))
        }){
            Box(Modifier.align(Alignment.BottomStart).padding(start = left, bottom = bottomInset)) {
                FaceTime(now.format(clockStamp), (extent * .095f).clockSize())
            }
        }
    }
}

@Composable
fun PhotoWidget(photo: ImageBitmap? = null, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val height = minOf(maxHeight * .64f, maxWidth * 1.04f)
        Box(Modifier.height(height).aspectRatio(.8f).clip(RoundedCornerShape(9))) {
            PhotoFrame(photo, 3)
        }
    }
}
