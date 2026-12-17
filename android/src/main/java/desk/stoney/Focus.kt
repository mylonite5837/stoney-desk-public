package desk.stoney

import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import kotlin.math.roundToInt
import kotlin.math.abs
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Locale

internal enum class TimerKind(val label: String) { UP("正向计时"), DOWN("倒计时"), POMODORO("番茄钟") }
internal enum class TimerState { READY, RUNNING, PAUSED, DONE }

// Each tomato covers exactly one work period followed by one break.
// Reconstruct from monotonic time, including deep sleep and time outside the screen.
internal data class WorkTimer(
    val kind: TimerKind = TimerKind.UP,
    val work: Int = 25,
    val rest: Int = 5,
    val task: String = "",
    val status: TimerState = TimerState.READY,
    val held: Long = 0L,
    val since: Long = 0L
) {
    val workMs get() = work * 60000L
    val duration get() = when (kind) {
        TimerKind.UP -> Long.MAX_VALUE
        TimerKind.DOWN -> workMs
        TimerKind.POMODORO -> workMs + rest * 60000L
    }
    fun elapsed(now:Long):Long {
        val active = if(status == TimerState.RUNNING) (now - since).coerceAtLeast(0L) else 0L
        return (held + active).coerceIn(0L,duration)
    }
    fun onBreak(now:Long) = kind == TimerKind.POMODORO && elapsed(now) in workMs until duration
    fun tick(now:Long) = if(status == TimerState.RUNNING && elapsed(now) >= duration)
        copy(status = TimerState.DONE, held = duration, since = 0L) else this
    fun play(now:Long): WorkTimer = when(status) {
        TimerState.RUNNING -> this
        TimerState.DONE -> reset().play(now)
        else -> copy(status = TimerState.RUNNING, since = now)
    }
    fun pause(now:Long): WorkTimer = if(status == TimerState.RUNNING)
        tick(now).let { if(it.status == TimerState.DONE) it else copy(status = TimerState.PAUSED, held = elapsed(now), since = 0L) }
        else this
    fun reset() = copy(status = TimerState.READY, held = 0L, since = 0L)
    fun seconds(now:Long): Long {
        val e = elapsed(now)
        if(kind == TimerKind.UP) return e / 1000
        val limit = if(e < workMs) workMs else duration
        return (limit - e + 999L) / 1000L
    }
    fun progress(now:Long): Float {
        val e = elapsed(now)
        return when {
            kind == TimerKind.UP -> (e % 60000L) / 60000f
            e < workMs -> e.toFloat() / workMs
            onBreak(now) -> (e-workMs) / (rest*60000f)
            else -> 1f
        }
    }
}

internal fun timerText(seconds: Long): String {
    val mmss = String.format(Locale.ROOT, "%02d:%02d", seconds / 60 % 60, seconds % 60)
    return if (seconds < 3600) mmss else String.format(Locale.ROOT, "%02d:", seconds / 3600) + mmss
}

private fun WorkTimer.saveTo(p: SharedPreferences, boot: Int) {
    p.edit().putString("kind",kind.name).putInt("work",work).putInt("rest",rest)
        .putString("task",task).putString("status",status.name).putLong("held",held)
        .putLong("since",since).putInt("boot",boot).apply()
}

private fun readTimer(p: SharedPreferences, boot: Int) = runCatching {
    val restored = WorkTimer(
        TimerKind.valueOf(p.getString("kind",TimerKind.UP.name)!!),
        p.getInt("work",25).coerceIn(1,180),
        p.getInt("rest",5).coerceIn(1,60),
        p.getString("task","").orEmpty(),
        TimerState.valueOf(p.getString("status",TimerState.READY.name)!!),
        p.getLong("held",0L),p.getLong("since",0L)
    )
    if(p.getInt("boot",boot) != boot || restored.since > SystemClock.elapsedRealtime()) restored.reset() else restored
}.getOrDefault(WorkTimer())

@Composable
private fun TimerButton(icon:ImageVector,label:String,action:()->Unit) {
    IconButton(onClick=action, modifier=Modifier.size(54.dp).glass()) {
        Icon(icon,label,Modifier.size(26.dp),tint=Color.White)
    }
}

// The segmented control tracks the finger directly. A gesture in the
// body moves one page in the opposite direction, like a horizontal pager.
internal fun selectTimerMode(initial:TimerKind,position:Float,strip:Boolean):TimerKind {
    val start=initial.ordinal
    val distance=position-start
    val target=if(strip)position.roundToInt() else when {
        distance >= .34f -> start+1
        distance <= -.34f -> start-1
        else -> start
    }
    return TimerKind.entries[target.coerceIn(0,TimerKind.entries.lastIndex)]
}

internal fun WorkTimer.display(now:Long):String {
    val seconds=seconds(now)
    // Keep the hour column until the end of the current phase, including
    // the first tick from 01:00:00 to 00:59:59.
    val hours=kind!=TimerKind.UP && (if(onBreak(now))rest else work)>=60
    return (if(hours && seconds<3600)"00:" else "") + timerText(seconds)
}

@Composable
private fun ModeStrip(kind:TimerKind,drag:Float?,width:androidx.compose.ui.unit.Dp,change:(TimerKind)->Unit) {
    val pill=RoundedCornerShape(50)
    var hover by remember{mutableStateOf<Float?>(null)}
    val position=animateFloatAsState(drag?:hover?:kind.ordinal.toFloat(),
        if(drag!=null)snap() else spring(dampingRatio=.92f,stiffness=440f),label="切换计时模式")
    // Leave the optical layer a small guard band. The lens can rise
    // outside the tray without clipping its shadow or the displaced rim.
    Box(Modifier.width(width+32.dp).requiredHeight(80.dp)
        .dragLens(LensControl.TABS,active=drag!=null,key=kind){position.value*.5f}
        .glassGround(),contentAlignment=Alignment.Center) {
        Row(Modifier.width(width).height(56.dp).glass(pill,pressable=false)
            .padding(4.dp).selectableGroup()){
            TimerKind.entries.forEach { item ->
                Box(Modifier.weight(1f).fillMaxHeight().clip(pill)
                    .pointerInput(item){
                        // Preview the pressed tab before committing it. Do not
                        // consume input; our parent's pager owns the drag.
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                            hover=item.ordinal.toFloat()
                            try {
                                while(awaitPointerEvent(PointerEventPass.Initial).changes.any{it.pressed}) Unit
                            } finally {hover=null}
                        }
                    }
                    .selectable(selected=kind==item,role=Role.Tab,onClick={change(item)}),
                    contentAlignment=Alignment.Center) {
                    Text(item.label,color=Color.White.copy(alpha=if(kind==item)1f else .76f),
                        fontWeight=if(kind==item)FontWeight.SemiBold else FontWeight.Normal,fontSize=17.sp,maxLines=1)
                }
            }
        }
    }
}

@Composable
fun Focus(onExit:()->Unit, playing:Boolean, connected:Boolean, onAction:(String)->Unit) {
    val ctx=LocalContext.current
    val p=remember{ctx.getSharedPreferences("desk_focus",0)}
    val haptic=LocalHapticFeedback.current
    val boot=remember{runCatching { Settings.Global.getInt(ctx.contentResolver,Settings.Global.BOOT_COUNT) }.getOrDefault(-1)}
    var clock by remember{mutableStateOf(SystemClock.elapsedRealtime())}
    var timer by remember{mutableStateOf(readTimer(p,boot).tick(clock))}
    var editing by remember{mutableStateOf(false)}
    var stopping by remember{mutableStateOf(false)}
    fun update(next:WorkTimer){
        clock=SystemClock.elapsedRealtime()
        timer=next
        timer.saveTo(p,boot)
    }
    BackHandler(onBack=onExit)
    LaunchedEffect(timer.status){
        if(timer.status!=TimerState.RUNNING) return@LaunchedEffect
        while(true){
            val wasRest=timer.onBreak(clock)
            clock=SystemClock.elapsedRealtime()
            val next=timer.tick(clock)
            if(!wasRest && next.onBreak(clock) || next.status==TimerState.DONE)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            if(next.status==TimerState.DONE){update(next);break}
            delay(1000L - timer.elapsed(clock)%1000L)
        }
    }
    val running=timer.status==TimerState.RUNNING
    val ready=timer.status==TimerState.READY
    val done=timer.status==TimerState.DONE
    val rest=timer.onBreak(clock)
    val time=timer.display(clock)
    val progress=animateFloatAsState(timer.progress(clock),tween(340),label="计时进度")
    var dragging by remember(ready){mutableStateOf<Float?>(null)}
    val currentTimer by rememberUpdatedState(timer)
    BoxWithConstraints(Modifier.fillMaxSize().pointerInput(Unit){
        var dy=0f
        detectVerticalDragGestures(onDragStart={dy=0f},onDragEnd={if(dy>size.height*.12f)onExit()}){_,d->dy+=d}
    }) {
        val h=maxHeight
        val w=maxWidth
        val stripWidth=minOf(456.dp,w*.68f)
        val timeSize=minOf(h.value*(if(time.length>5).172f else .224f),
            (w.value-142f).coerceAtLeast(150f)/(if(time.length>5)4.3f else 2.85f))
        val select:(TimerKind)->Unit={newMode->
            val actual=currentTimer
            if(actual.status==TimerState.READY && actual.kind!=newMode)update(actual.copy(kind=newMode))
        }
        val swipe=if(!ready)Modifier else Modifier.pointerInput(timer.kind,stripWidth){
            val cell=(stripWidth.toPx()-8.dp.toPx())/3f
            val origin=(size.width-stripWidth.toPx())/2f+4.dp.toPx()
            var onStrip=false
            var position=0f
            val initial=timer.kind
            detectHorizontalDragGestures(onDragStart={start->
                onStrip=abs(start.y-size.height*.142f)<34.dp.toPx() &&
                    start.x in (origin-8.dp.toPx())..(origin+3*cell+8.dp.toPx())
                position=if(onStrip)((start.x-origin)/cell-.5f).coerceIn(0f,2f) else initial.ordinal.toFloat()
            },onDragEnd={
                dragging=null
                select(selectTimerMode(initial,position,onStrip))
            },onDragCancel={dragging=null}){change,delta->
                position=if(onStrip) ((change.position.x-origin)/cell-.5f).coerceIn(0f,2f)
                    else (position-delta/(size.width*.32f)).coerceIn(
                        maxOf(0f,initial.ordinal-1f),minOf(2f,initial.ordinal+1f))
                dragging=position
            }
        }
        // Keep all vertical anchors fixed even if an optional row is empty.
        // Only the indicator and mode-specific details animate.
        Column(Modifier.fillMaxSize().then(swipe).padding(top=h*.072f,bottom=h*.05f),
            horizontalAlignment=Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().weight(.14f),contentAlignment=Alignment.Center) {
                if(ready)ModeStrip(timer.kind,dragging,stripWidth,select) else {
                    val label=when{
                        done -> if(timer.kind==TimerKind.POMODORO)"休息结束" else "计时结束"
                        !running -> if(rest)"休息已暂停" else "已暂停"
                        rest -> "休息"
                        else -> "专注"
                    }
                    Crossfade(label,label="计时阶段"){phase->
                        Text(phase,fontSize=(h.value*.044f).sp,fontWeight=FontWeight.Medium)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().weight(.092f),contentAlignment=Alignment.Center) {
                if(ready || timer.task.isNotBlank()){
                    Text(timer.task.ifBlank{"＋  添加专注事项"},
                        Modifier.widthIn(max=w*.68f).glass(RoundedCornerShape(20.dp),selection=true)
                            .clickable{editing=true}.padding(horizontal=12.dp,vertical=5.dp),
                        fontSize=(h.value*.03f).coerceIn(16f,27f).sp,
                        color=Color.White.copy(.84f),maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.fillMaxWidth().weight(.306f),contentAlignment=Alignment.Center){
                TimerGlass(time,timeSize.sp)
                val adjustable=ready && timer.kind!=TimerKind.UP
                val delta=minOf((w-64.dp)/2, (timeSize*(if(time.length>5)2.18f else 1.54f)).dp+42.dp)
                androidx.compose.animation.AnimatedVisibility(adjustable,modifier=Modifier.offset(x=-delta),enter=fadeIn(tween(190)),exit=fadeOut(tween(130))){
                    TimerButton(Icons.Default.Remove,"减少一分钟"){update(timer.copy(work=(timer.work-1).coerceAtLeast(1)))}
                }
                androidx.compose.animation.AnimatedVisibility(adjustable,modifier=Modifier.offset(x=delta),enter=fadeIn(tween(190)),exit=fadeOut(tween(130))){
                    TimerButton(Icons.Default.Add,"增加一分钟"){update(timer.copy(work=(timer.work+1).coerceAtMost(180)))}
                }
            }
            Box(Modifier.fillMaxWidth().weight(.105f),contentAlignment=Alignment.Center){
                if(ready){
                    Crossfade(timer.kind,animationSpec=tween(190),label="计时选项"){kind->
                        val tomato=kind==TimerKind.POMODORO
                        val hint=when(kind){
                            TimerKind.UP->"不限时"
                            TimerKind.DOWN->"计时 ${timer.work} 分钟"
                            TimerKind.POMODORO->"休息 ${timer.rest} 分钟  ›"
                        }
                        Box(Modifier.width(stripWidth),contentAlignment=Alignment.Center){
                            Text(hint,Modifier.then(if(tomato)Modifier.glass(RoundedCornerShape(24.dp),selection=true) else Modifier)
                                .clickable(enabled=tomato){ editing=true }.padding(horizontal=16.dp,vertical=9.dp),
                                fontSize=17.sp,color=Color.White.copy(.8f))
                        }
                    }
                }else {
                    Box(Modifier.width(minOf(w*.58f,h*.86f)).height(4.dp).clip(CircleShape).background(Color.White.copy(.22f))){
                        Box(Modifier.fillMaxWidth(progress.value.coerceIn(0f,1f)).fillMaxHeight().clip(CircleShape).background(Color.White))
                    }
                }
            }
            Row(Modifier.weight(.157f),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(22.dp)){
                if(ready || done) {
                    Text(if(done)"再来一轮" else "开始",Modifier.glass(RoundedCornerShape(50))
                        .clickable{update(timer.play(SystemClock.elapsedRealtime()))}.padding(horizontal=58.dp,vertical=13.dp),
                        fontWeight=FontWeight.SemiBold,fontSize=21.sp)
                    if(done)TimerButton(Icons.Default.Refresh,"重置"){update(timer.reset())}
                }else{
                    TimerButton(if(running)Icons.Default.Pause else Icons.Default.PlayArrow,if(running)"暂停" else "继续"){
                        val now=SystemClock.elapsedRealtime()
                        update(if(running)timer.pause(now) else timer.play(now))
                    }
                    TimerButton(Icons.Default.Stop,"结束"){stopping=true}
                }
            }
            Box(Modifier.fillMaxWidth().weight(.14f),contentAlignment=Alignment.Center){
                if(connected)Row(Modifier.glass(RoundedCornerShape(50)).padding(horizontal=8.dp)) {
                    IconButton(onClick={onAction("prev")}){Icon(Icons.Default.SkipPrevious,"上一首")}
                    IconButton(onClick={onAction(if(playing)"pause" else "play")}){
                        Icon(if(playing)Icons.Default.Pause else Icons.Default.PlayArrow,if(playing)"暂停音乐" else "播放音乐")
                    }
                    IconButton(onClick={onAction("next")}){Icon(Icons.Default.SkipNext,"下一首")}
                }
            }
        }
        IconButton(modifier=Modifier.align(Alignment.TopStart).padding(18.dp).glass(),onClick=onExit){
            Icon(Icons.Default.KeyboardArrowDown,"收起专注",tint=Color.White)
        }
    }
    if(stopping)AlertDialog(modifier=Modifier.glass(fieldShape,pressable=false),shape=fieldShape,containerColor=glassPanel,onDismissRequest={stopping=false},title={Text("结束本次专注？")},
        text={Text("已专注 "+timerText(minOf(timer.elapsed(clock),timer.workMs.takeUnless{timer.kind==TimerKind.UP}?:Long.MAX_VALUE)/1000))},
        confirmButton={GlassAction(onClick={update(timer.reset());stopping=false}){Text("结束")}},
        dismissButton={GlassAction(onClick={stopping=false}){Text("取消")}})
    if(editing){
        var task by remember{mutableStateOf(timer.task)}
        var minutes by remember{mutableStateOf(timer.rest.toFloat())}
        AlertDialog(modifier=Modifier.glass(fieldShape,pressable=false),shape=fieldShape,containerColor=glassPanel,onDismissRequest={editing=false},title={Text("专注事项")},
            text={
                Column(Modifier.verticalScroll(rememberScrollState())){
                    OutlinedTextField(task,{task=it.take(60)},modifier=Modifier.glass(fieldShape,pressable=false),shape=fieldShape,colors=glassFieldColors(),singleLine=true,placeholder={Text("选填")})
                    if(ready && timer.kind==TimerKind.POMODORO){
                        Spacer(Modifier.height(14.dp))
                        Text("休息 ${Math.round(minutes)} 分钟")
                        GlassSlider(minutes,{minutes=it},valueRange=1f..60f,steps=58)
                    }
                }
            },confirmButton={GlassAction(onClick={
                update(timer.copy(task=task.trim(),rest=Math.round(minutes)));editing=false
            }){Text("完成")}},dismissButton={GlassAction(onClick={editing=false}){Text("取消")}})
    }
}
