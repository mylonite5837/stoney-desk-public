package desk.stoney

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val shortDate = DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.CHINA)
private val digits = DateTimeFormatter.ofPattern("HHmm", Locale.ROOT)

// Align on the actual digit cap and the Compose text baseline, not the font's
// line box. A constant reference keeps the stack still as 11 changes to 12.
@Composable
private fun Numerals(value:String, size:Dp, weight:FontWeight) {
    val px=with(LocalDensity.current){size.toPx()}
    val ink=remember(px,weight){
        val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{
            typeface=Typeface.create(Typeface.SANS_SERIF,weight.weight,false)
            textSize=px
        }
        Rect().also { paint.getTextBounds("08",0,2,it) }
    }
    val sp=with(LocalDensity.current){size.toSp()}
    Crossfade(value,animationSpec=tween(370),label="时间变化"){n->
        GlassText(n,sp,weight,Modifier.layout { measurable, constraints ->
            val line=measurable.measure(constraints.copy(minHeight=0,maxHeight=Constraints.Infinity))
            val baseline=line[FirstBaseline].takeIf{it!=AlignmentLine.Unspecified} ?: (px*.84f).roundToInt()
            layout(line.width,ink.height()){ line.place(0,-ink.top-baseline) }
        })
    }
}

@Composable
fun ClockStack(now:LocalDateTime, weather:Weather?, spacing:Float, modifier:Modifier=Modifier){
    BoxWithConstraints(modifier,contentAlignment=Alignment.Center) {
        val h=minOf(maxHeight,maxWidth*1.64f)
        val stamp=now.format(digits)
        Column(horizontalAlignment=Alignment.CenterHorizontally) {
            Numerals(stamp.take(2),h*.291f,FontWeight.Bold)
            Spacer(Modifier.height(h*.019f*spacing))
            Numerals(stamp.takeLast(2),h*.312f,FontWeight.Normal)
            Spacer(Modifier.height(h*.022f*spacing))
            Text(now.format(shortDate),fontSize=(h.value*.039f).sp,
                lineHeight=(h.value*.047f).sp,maxLines=1, softWrap=false)
            if(weather!=null) {
                Spacer(Modifier.height(h*.010f*spacing))
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Column(horizontalAlignment=Alignment.CenterHorizontally){
                        val icon=when(weather.symbol){
                            "sun"->Icons.Default.WbSunny
                            "moon"->Icons.Default.DarkMode
                            "part"->Icons.Default.WbCloudy
                            "cloud"->Icons.Default.Cloud
                            "fog"->Icons.Default.Waves
                            "snow"->Icons.Default.AcUnit
                            "storm"->Icons.Default.Thunderstorm
                            else->Icons.Default.Umbrella
                        }
                        Icon(icon,null,Modifier.size(h*.048f))
                        Text(weather.label,fontSize=(h.value*.0215f).sp,
                            lineHeight=(h.value*.027f).sp,color=Color.White.copy(.87f))
                    }
                    Spacer(Modifier.width(h*.024f))
                    Text("${weather.temp}°",fontSize=(h.value*.078f).sp,
                        lineHeight=(h.value*.085f).sp,fontWeight=FontWeight.Light)
                }
            }
        }
    }
}

@Composable
fun CalendarGrid(today:LocalDate,modifier:Modifier=Modifier){
    BoxWithConstraints(modifier,contentAlignment=Alignment.Center){
        val h=minOf(maxHeight,maxWidth*1.58f)
        val offset=today.withDayOfMonth(1).dayOfWeek.value-1
        val weeks=(offset+today.lengthOfMonth()+6)/7
        val cell=minOf(h*.092f,h*.548f/(weeks+1).toFloat())
        Column(horizontalAlignment=Alignment.CenterHorizontally){
            Text("${today.monthValue}月",fontSize=(h.value*.056f).sp,fontWeight=FontWeight.SemiBold)
            Spacer(Modifier.height(h*.018f))
            for(row in -1 until weeks){
                Row(Modifier.fillMaxWidth(.92f)){
                    for(col in 0..6){
                        val day=row*7+col-offset+1
                        val selected=day==today.dayOfMonth
                        Box(Modifier.weight(1f).height(cell),contentAlignment=Alignment.Center){
                            if(selected) Box(Modifier.size(cell*.94f).glass())
                            Text(when{row<0->"一二三四五六日"[col].toString()
                                day in 1..today.lengthOfMonth()->day.toString()
                                else->""},
                                fontSize=(h.value*if(row<0).031f else .038f).sp,
                                fontWeight=if(selected)FontWeight.Bold else FontWeight.Normal,
                                color=Color.White.copy(if(row<0).7f else 1f))
                        }
                    }
                }
            }
        }
    }
}
