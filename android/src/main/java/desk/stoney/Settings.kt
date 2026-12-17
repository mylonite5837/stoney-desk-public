package desk.stoney

import android.app.TimePickerDialog
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.util.Locale

private val softWhite=Color.White.copy(alpha=.74f)
private val faintWhite=Color.White.copy(alpha=.13f)
private val pillShape=RoundedCornerShape(22.dp)

@Composable
private fun PrefSwitch(title:String, enabled:Boolean, onChange:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp).clickable { onChange(!enabled) },
        verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f).padding(end=12.dp),fontSize=17.sp)
        GlassSwitch(enabled,onChange)
    }
}

@Composable
private fun PrefHeading(text:String) {
    Text(text,fontSize=25.sp,fontWeight=FontWeight.SemiBold)
}

@Composable
private fun Note(text:String) {
    Text(text,color=softWhite,fontSize=14.sp,lineHeight=21.sp)
}

@Composable
private fun OptionPill(text:String,active:Boolean=true,action:()->Unit) {
    val style=if(active)Modifier.glass(pillShape).background(Color(0x344d91e9),pillShape) else Modifier.glass(pillShape,selection=true)
    Box(style.clip(pillShape).clickable(onClick=action).heightIn(min=44.dp)
            .padding(horizontal=18.dp,vertical=9.dp),contentAlignment=Alignment.Center) {
        Text(text,fontSize=16.sp,fontWeight=if(active) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun DividerLine() = HorizontalDivider(color=faintWhite)

private val daysOfWeek="一二三四五六日"
private val allDays = (1..7).toSet()
private val scenes = linkedMapOf("calendar" to "日历", "music" to "音乐", "photo" to "照片",
    "digital" to "数字时钟", "world" to "双城时钟", "gallery" to "艺术时钟",
    "night" to "夜间", "focus" to "专注")
private val papers = listOf("暮色","叠峦","晨曦","潮汐","个人相册")
private val timeRegex = Regex("""(?:[01]\d|2[0-3]):[0-5]\d""")
private fun dayLabel(days:Set<Int>)=when(days) {
    allDays -> "每天"
    (1..5).toSet() -> "周一至周五"
    setOf(6,7) -> "周末"
    else -> "周"+days.sorted().joinToString("、"){daysOfWeek[it-1].toString()}
}

data class SceneRule(
    val time:String="08:30", val scene:String="calendar", val enabled:Boolean=true,
    val days:Set<Int> = (1..7).toSet(), val brightness:Float?=null, val wallpaper:Int?=null,
    val chargingOnly:Boolean=false, val interrupt:Boolean=false
) {
    internal fun encode()=JSONObject().apply{
        put("time",time); put("scene",scene); put("enabled",enabled)
        put("days",JSONArray(days.sorted()))
        brightness?.let{put("brightness",it.toDouble())}
        wallpaper?.let{put("wallpaper",it)}
        put("chargingOnly",chargingOnly); put("interrupt",interrupt)
    }
}

data class DeskPrefs(
    val autoBrightness:Boolean=true, val brightness:Float=.58f,
    val rules:List<SceneRule> = emptyList(), val wallpaper:Int=0,
    val pinned:Boolean=false, val autoMusic:Boolean=true, val weather:Boolean=true,
    val movingLight:Boolean=true, val weatherFx:String="auto", val lightWeather:Boolean=false, val photoMinutes:Int=5, val spacing:Float=1f
) {
    fun save(prefs:SharedPreferences) {
        val json=JSONObject().apply{
            put("autoBrightness",autoBrightness); put("brightness",brightness.toDouble())
            put("rules",JSONArray().also{array->rules.forEach{array.put(it.encode())}})
            put("wallpaper",wallpaper); put("pinned",pinned); put("autoMusic",autoMusic)
            put("weather",weather); put("movingLight",movingLight); put("weatherFx",weatherFx); put("lightWeather",lightWeather); put("photoMinutes",photoMinutes); put("spacing",spacing.toDouble())
        }
        prefs.edit().putString("desk.v2",json.toString()).apply()
    }
    companion object {
        fun load(prefs:SharedPreferences):DeskPrefs {
            val defaults=DeskPrefs()
            val data=prefs.getString("desk.v2",null)?:return defaults
            return runCatching {
                val obj=JSONObject(data)
                val list=obj.optJSONArray("rules")?:JSONArray()
                val rules=buildList {
                    for(i in 0 until list.length()){
                        val r=list.optJSONObject(i)?:continue
                        val time=r.optString("time")
                        val scene=r.optString("scene")
                        if(scene !in scenes || !timeRegex.matches(time))continue
                        val a=r.optJSONArray("days")?:continue
                        val days=(0 until a.length()).map { a.optInt(it) }.filter{it in 1..7}.toSet()
                        if(days.isEmpty())continue
                        add(SceneRule(time,scene,r.optBoolean("enabled",true),days,
                            r.optDouble("brightness",Double.NaN).toFloat().takeIf{it in .05f..1f},
                            r.optInt("wallpaper",-1).takeIf{it in papers.indices},
                            r.optBoolean("chargingOnly"),r.optBoolean("interrupt")))
                    }
                }
                defaults.copy(
                    autoBrightness=obj.optBoolean("autoBrightness",true),
                    brightness=obj.optDouble("brightness",.58).toFloat().coerceIn(.05f,1f),
                    rules=rules,wallpaper=obj.optInt("wallpaper",0).coerceIn(papers.indices),
                    pinned=obj.optBoolean("pinned"),autoMusic=obj.optBoolean("autoMusic",true),
                    weather=obj.optBoolean("weather",true),movingLight=obj.optBoolean("movingLight",true),
                    lightWeather=obj.optBoolean("lightWeather",false),
                    weatherFx=obj.optString("weatherFx","auto").takeIf{it in listOf("auto","rain","snow","off")}?:"auto",
                    spacing=obj.optDouble("spacing",1.0).toFloat().coerceIn(.55f,2f),photoMinutes=obj.optInt("photoMinutes",5).coerceIn(1,60))
            }.getOrDefault(defaults)
        }
    }
}

@Composable
internal fun Settings(prefs:DeskPrefs, update:(DeskPrefs)->Unit, status:String,
             localMode:Boolean,native:NativeMusic,mediaTab:Boolean,selectSource:(Boolean)->Unit,
             connect:(String,String)->Unit,disconnect:()->Unit,pick:()->Unit,close:()->Unit) {
    var tab by remember { mutableIntStateOf(if(mediaTab || (localMode && !native.permission)) 2 else 0) }
    val store=LocalContext.current.getSharedPreferences("desk",android.content.Context.MODE_PRIVATE)
    var address by remember(localMode){mutableStateOf(store.getString("lan.host","").orEmpty())}
    var code by remember(localMode){mutableStateOf("")}
    var hint by remember(localMode){mutableStateOf("")}
    var edit by remember{mutableStateOf<Int?>(null)}
    var showDiagnostics by remember{mutableStateOf(false)}
    val menus=listOf("外观","定时场景","媒体连接","通用")
    val icons=listOf(Icons.Default.Wallpaper,Icons.Default.Schedule,Icons.Default.Devices,Icons.Default.Tune)
    val titles=listOf("外观","定时场景","媒体连接","通用")
    BackHandler { close() }
    CompositionLocalProvider(LocalContentColor provides Color.White){
        Row(Modifier.fillMaxSize().background(Color(0xff080d25).copy(alpha=.54f))
            .imePadding().padding(horizontal=22.dp,vertical=18.dp)){
            Column(Modifier.weight(.3f).fillMaxHeight().glass(pillShape,pressable=false).background(Color(0x39101b34),pillShape)
                .verticalScroll(rememberScrollState()).padding(horizontal=14.dp,vertical=20.dp),
                verticalArrangement=Arrangement.spacedBy(9.dp)){
                Text("设置",Modifier.padding(12.dp),fontSize=28.sp,fontWeight=FontWeight.SemiBold)
                menus.forEachIndexed{i,name->
                    val shape=RoundedCornerShape(16.dp)
                    val selected=if(tab==i) Modifier.glass(shape,selection=true) else Modifier
                    Row(Modifier.fillMaxWidth().then(selected).clip(shape).clickable{tab=i}
                        .heightIn(min=54.dp).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
                        Icon(icons[i],null,modifier=Modifier.size(23.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(name,fontWeight=if(tab==i) FontWeight.SemiBold else FontWeight.Normal,fontSize=17.sp)
                    }
                }
            }
            Column(Modifier.weight(.7f).fillMaxHeight().padding(start=30.dp,end=8.dp)){
                Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                    PrefHeading(titles[tab])
                    Spacer(Modifier.weight(1f))
                    if(tab==1) IconButton(onClick={edit=-1},modifier=Modifier.glass()){
                        Icon(Icons.Default.Add,"新增定时场景")
                    }
                    Spacer(Modifier.width(12.dp))
                    IconButton(onClick=close,modifier=Modifier.glass()){Icon(Icons.Default.Close,"关闭设置")}
                }
                Crossfade(targetState=tab,animationSpec=tween(180),label="设置页面"){page->
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom=24.dp),
                        verticalArrangement=Arrangement.spacedBy(12.dp)){
                        when(page){
                            0->{
                                BackgroundChoice(prefs,update,pick)
                                if(status.isNotBlank()) Note(status)
                                DividerLine()
                                PrefSwitch("让专辑环境光流动",prefs.movingLight){update(prefs.copy(movingLight=it))}
                                Note("播放时环境光覆盖壁纸，暂停后恢复所选壁纸。")
                                DropChoice("天气动效",linkedMapOf("auto" to "跟随当地天气","rain" to "雨滴","snow" to "积雪","off" to "关闭"),prefs.weatherFx){
                                    update(prefs.copy(weatherFx=it))
                                }
                                Note("指定雨滴或积雪可以随时体验动效，气温和天气文字仍显示实况。")
                                if(prefs.weatherFx!="off"){
                                    PrefSwitch("始终使用轻量天气",prefs.lightWeather){update(prefs.copy(lightWeather=it))}
                                    Note("开启后减少雨雪数量，放缓环境光变化。关闭时会在持续掉帧、发热或省电时自动启用。")
                                }
                                PrefSwitch("亮度跟随系统",prefs.autoBrightness){update(prefs.copy(autoBrightness=it))}
                                if(!prefs.autoBrightness)
                                    GlassSlider(value=prefs.brightness,onValueChange={update(prefs.copy(brightness=it))},valueRange=.05f..1f)
                                DropChoice("时钟间距",linkedMapOf(.65f to "更紧凑",1f to "紧凑",1.8f to "宽松"),prefs.spacing){
                                    update(prefs.copy(spacing=it))
                                }
                                DropChoice("照片轮播",listOf(1,3,5,10,15,30,60).associateWith{"每 ${it} 分钟"},prefs.photoMinutes){
                                    update(prefs.copy(photoMinutes=it))
                                }
                            }
                            1->{
                                Note(if(prefs.pinned)"当前已固定界面，取消固定后恢复自动切换。" else "按平板本地时间执行。轻点一行可以修改场景。")
                                if(prefs.rules.isEmpty())OptionPill("添加定时场景"){edit=-1}
                                prefs.rules.forEachIndexed{i,r->
                                    Row(Modifier.fillMaxWidth().clickable{edit=i}.padding(vertical=10.dp),
                                        verticalAlignment=Alignment.CenterVertically) {
                                        Text(r.time,Modifier.weight(.32f),fontSize=28.sp,fontWeight=FontWeight.Medium)
                                        Column(Modifier.weight(.68f)){
                                            Text(scenes[r.scene].orEmpty(),fontSize=18.sp)
                                            Note(dayLabel(r.days)+if(r.chargingOnly)" · 充电时" else "")
                                        }
                                        GlassSwitch(r.enabled,onCheckedChange={value->
                                            update(prefs.copy(rules=prefs.rules.toMutableList().also{it[i]=r.copy(enabled=value)}))
                                        })
                                    }
                                    DividerLine()
                                }
                            }
                            2->{
                                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                                    OptionPill("本地 · 网易云音乐",localMode){selectSource(true)}
                                    OptionPill("同一网络",!localMode){selectSource(false)}
                                }
                                DividerLine()
                                if(localMode){
                                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                        Text("平板播放",Modifier.weight(1f),fontSize=19.sp,fontWeight=FontWeight.Medium)
                                        OptionPill("媒体诊断",false){showDiagnostics=true}
                                    }
                                    Note(status.ifBlank{native.status})
                                    if(!native.permission){
                                        Note("如需显示歌曲和控制播放，请在系统中允许 Stoney Desk 访问通知。系统会授予通知访问权限，本应用只使用网易云音乐的媒体会话，不读取通知正文。")
                                    }
                                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                        if(!native.permission)OptionPill("设置通知访问权"){native.allow()}
                                        if(native.installed)OptionPill("打开网易云音乐",native.permission){native.open()}
                                        if(native.permission)OptionPill("管理权限",false){native.allow()}
                                    }
                                    Note("在平板的网易云音乐里选歌，回到桌面即可控制播放。每次重新启动默认使用本地模式。")
                                    if(native.connected && native.song.queue.size<2)Note("目前仅显示当前封面。左右滑动可切歌，点「媒体诊断」可查看原因。")
                                }else{
                                Note(status)
                                Note("电脑上打开 YesPlayMusic 和同一网络工具。两台设备需在同一家庭网络并允许互访。")
                                OutlinedTextField(shape=fieldShape,colors=glassFieldColors(),value=address,onValueChange={address=it.trim();hint=""},
                                    label={Text("电脑地址，如 192.168.1.23:8766")},singleLine=true,
                                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri),modifier=Modifier.fillMaxWidth().glass(fieldShape,pressable=false))
                                OutlinedTextField(shape=fieldShape,colors=glassFieldColors(),value=code,onValueChange={code=it.trim().take(48);hint=""},
                                    label={Text("20 位配对码，可粘贴")},singleLine=true,modifier=Modifier.fillMaxWidth().glass(fieldShape,pressable=false),
                                    visualTransformation=PasswordVisualTransformation(),
                                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
                                if(hint.isNotEmpty())Text(hint,color=Color(0xffffd1ae))
                                Row(horizontalArrangement=Arrangement.spacedBy(14.dp)){
                                    OptionPill("连接"){
                                            val pin=runCatching{lanPairCode(code)}.getOrNull()
                                            if(runCatching{lanEndpoint(address)}.isFailure)hint="请输入工具显示的局域网地址和端口"
                                            else if(pin==null)hint="请输入 20 位配对码"
                                            else {
                                                store.edit().putString("lan.host",address).apply()
                                                connect(address,pin)
                                                code=""
                                            }
                                    }
                                    OptionPill("断开",false){code="";disconnect()}
                                }
                                Note("仅保存电脑地址。关闭电脑端工具后，配对码失效。")
                                }
                                DividerLine()
                                PrefSwitch("播放时自动打开音乐组件",prefs.autoMusic){update(prefs.copy(autoMusic=it))}
                            }
                            3->{
                                PrefSwitch("固定当前界面",prefs.pinned){update(prefs.copy(pinned=it))}
                                CityPreferences()
                                DividerLine()
                                PrefSwitch("显示天气",prefs.weather){update(prefs.copy(weather=it))}
                                if(prefs.weather)WeatherPreferences()
                                val handler=LocalUriHandler.current
                                Text("天气与地名数据来自 Open-Meteo 和 GeoNames ↗",Modifier.clickable{handler.openUri("https://open-meteo.com/")},color=softWhite)
                                DividerLine()
                                Text("手势",fontWeight=FontWeight.SemiBold,fontSize=20.sp)
                                for((gesture,action) in listOf("空白处左右滑动" to "切换主模式","右栏上下滑动" to "切换组件",
                                    "横滑唱片" to "浏览队列，轻点封面播放","点按当前歌曲" to "展开播放器","双击时间" to "进入专注","长按空白处" to "打开设置","下滑" to "退出二级页面")){
                                    Row(Modifier.fillMaxWidth()){Text(gesture,modifier=Modifier.weight(1f));Note(action)}
                                }
                            }
                        }
                    }
                }
            }
        }
        if(showDiagnostics && localMode)MediaDiagnosticsPanel(native){showDiagnostics=false}
        edit?.let{i->
            RuleEditor(prefs.rules.getOrNull(i),onClose={edit=null}){next->
                val rules=prefs.rules.toMutableList()
                if(i>=0)rules.removeAt(i)
                if(next!=null)rules.add(next)
                update(prefs.copy(rules=rules.sortedBy{it.time}))
                edit=null
            }
        }
    }
}

@Composable
private fun BackgroundChoice(prefs:DeskPrefs,update:(DeskPrefs)->Unit,pick:()->Unit){
    val pictures=listOf(0,1,2,3)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
        pictures.forEachIndexed{i,id->
            val shape=RoundedCornerShape(18.dp)
            val selected=prefs.wallpaper==i
            Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally){
                Box(Modifier.fillMaxWidth().aspectRatio(1.2f).clip(shape)
                    .background(Brush.verticalGradient(listOf(Color(0xff585ccb),Color(0xffdf83ac),Color(0xff113573))))
                    .border(2.dp,if(selected) Color.White else faintWhite,shape)
                    .clickable{update(prefs.copy(wallpaper=i))}){
                    if(id!=0)landscape(id,thumbnail=true)?.let{ Image(it,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop) }
                    if(selected)Icon(Icons.Default.CheckCircle,"已选中",Modifier.align(Alignment.BottomEnd).padding(8.dp))
                }
                Text(papers[i],Modifier.padding(top=6.dp),fontSize=15.sp,color=if(selected)Color.White else softWhite)
            }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(12.dp)){
        OptionPill("选择照片",prefs.wallpaper==4,pick)
    }
}

@Composable
private fun <T> DropChoice(title:String,values:Map<T,String>,selected:T,change:(T)->Unit){
    var show by remember{mutableStateOf(false)}
    Row(Modifier.fillMaxWidth().clickable{show=true}.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
        Text(title,Modifier.weight(1f),fontSize=17.sp)
        Box{
            Row(Modifier.glass(pillShape).padding(horizontal=12.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically){
                Text(values[selected].orEmpty(),color=softWhite)
                Icon(Icons.Default.ExpandMore,"展开")
            }
            DropdownMenu(modifier=Modifier.glass(fieldShape,pressable=false),shape=fieldShape,containerColor=glassPanel,expanded=show,onDismissRequest={show=false}){
                values.forEach{(id,name)->
                    DropdownMenuItem(text={Text(name)},onClick={change(id);show=false})
                }
            }
        }
    }
}

@Composable
private fun RuleEditor(original:SceneRule?,onClose:()->Unit,save:(SceneRule?)->Unit){
    var rule by remember{mutableStateOf(original?:SceneRule())}
    val ctx=LocalContext.current
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(modifier=Modifier.fillMaxWidth(.73f).widthIn(max=780.dp).fillMaxHeight(.92f).glass(pillShape,pressable=false),
            shape=pillShape,color=glassPanel,contentColor=Color.White) {
            Column(Modifier.padding(horizontal=24.dp,vertical=16.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    PrefHeading(if(original==null)"新增场景" else "修改场景")
                    Spacer(Modifier.weight(1f))
                    GlassAction(onClick=onClose){Text("取消")}
                    GlassAction(primary=true,onClick={save(rule)},enabled=rule.days.isNotEmpty()){Text("完成")}
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text("开始时间",Modifier.weight(1f),fontSize=17.sp)
                        OptionPill(rule.time){
                            TimePickerDialog(ctx,{_,h,m->
                                rule=rule.copy(time=String.format(Locale.ROOT,"%02d:%02d",h,m))
                            },rule.time.take(2).toInt(),rule.time.takeLast(2).toInt(),true).show()
                        }
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        for(day in 1..7){
                            val checked=day in rule.days
                            val style=if(checked)Modifier.glass(pillShape).background(Color(0x664d91e9),pillShape) else Modifier.glass(pillShape,selection=true)
                            Box(Modifier.weight(1f).then(style).clip(pillShape).clickable{
                                rule=rule.copy(days=if(checked)rule.days-day else rule.days+day)
                            }.height(46.dp),contentAlignment=Alignment.Center){
                                Text(daysOfWeek[day-1].toString(),color=if(checked) Color.White else Color.White.copy(alpha=.54f))
                            }
                        }
                    }
                    if(rule.days.isEmpty())Note("请选择至少一天")
                    DropChoice("切换至",scenes,rule.scene){rule=rule.copy(scene=it)}
                    DropChoice("壁纸",mapOf(-1 to "保持当前")+papers.indices.associateWith{papers[it]},rule.wallpaper?:-1){
                        rule=rule.copy(wallpaper=it.takeIf{i->i>=0})
                    }
                    PrefSwitch("自定义亮度",rule.brightness!=null){rule=rule.copy(brightness=if(it) .45f else null)}
                    rule.brightness?.let{b->GlassSlider(value=b,onValueChange={rule=rule.copy(brightness=it)},valueRange=.05f..1f)}
                    PrefSwitch("仅在充电时执行",rule.chargingOnly){rule=rule.copy(chargingOnly=it)}
                    PrefSwitch("允许打断当前界面",rule.interrupt){rule=rule.copy(interrupt=it)}
                    if(original!=null)GlassAction(onClick={save(null)}){Text("删除场景",color=Color(0xffffb3b0))}
                }
            }
        }
    }
}
