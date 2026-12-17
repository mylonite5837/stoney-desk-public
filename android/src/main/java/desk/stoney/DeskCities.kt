package desk.stoney

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

data class DeskCity(val name:String, val latitude:Double, val longitude:Double, val zone:String) {
    init {
        require(name.isNotBlank() && name.length <= 120)
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0)
        ZoneId.of(zone)
    }
    internal fun encode()=JSONObject().put("name",name).put("lat",latitude)
        .put("lon",longitude).put("zone",zone).toString()
}

internal fun decodeCity(json:String?):DeskCity? {
    if(json.isNullOrEmpty())return null
    return runCatching { JSONObject(json).run {
        DeskCity(getString("name"),getDouble("lat"),getDouble("lon"),getString("zone"))
    }}.getOrNull()
}

internal val Context.placePrefs:SharedPreferences
    get()=getSharedPreferences("desk_places",Context.MODE_PRIVATE)

@Composable
internal fun rememberPlace(key:String):String {
    val prefs=LocalContext.current.placePrefs
    var value by remember(prefs,key) { mutableStateOf(prefs.getString(key,null).orEmpty()) }
    DisposableEffect(prefs,key){
        val listener=SharedPreferences.OnSharedPreferenceChangeListener { p,k->
            if(k==null || k==key)value=p.getString(key,null).orEmpty()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        value=prefs.getString(key,null).orEmpty()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return value
}

private const val LEFT_CITY="clock.left"
private const val RIGHT_CITY="clock.right"
private val initialLeft=DeskCity("武汉",30.5931,114.3054,"Asia/Shanghai")
private val initialRight=DeskCity("佛罗伦萨",43.7696,11.2558,"Europe/Rome")

@Composable
internal fun rememberDeskCities():Pair<DeskCity,DeskCity> {
    val left=rememberPlace(LEFT_CITY)
    val right=rememberPlace(RIGHT_CITY)
    return remember(left,right){(decodeCity(left)?:initialLeft) to (decodeCity(right)?:initialRight)}
}

// Keep the most common destinations usable offline. Search aliases never leave
// the device unless the user explicitly requests an online search.
private data class Place(val city:DeskCity, val detail:String)
private val presets by lazy {
    fun city(name:String,alias:String,lat:Double,lon:Double,zone:String="Asia/Shanghai") =
        Place(DeskCity(name,lat,lon,zone),alias)
    listOf(
        city("北京","Beijing",39.9042,116.4074),city("上海","Shanghai",31.2304,121.4737),
        city("广州","Guangzhou",23.1291,113.2644),city("深圳","Shenzhen",22.5431,114.0579),
        city("重庆","Chongqing",29.5630,106.5516),Place(initialLeft,"Wuhan"),
        city("成都","Chengdu",30.5728,104.0668),city("杭州","Hangzhou",30.2741,120.1551),
        city("南京","Nanjing",32.0603,118.7969),city("西安","Xi'an Xian",34.3416,108.9398),
        city("长沙","Changsha",28.2282,112.9388),city("天津","Tianjin",39.0842,117.2009),
        city("郑州","Zhengzhou",34.7466,113.6254),city("青岛","Qingdao",36.0671,120.3826),
        city("济南","Jinan",36.6512,117.1201),city("厦门","Xiamen",24.4798,118.0894),
        city("福州","Fuzhou",26.0745,119.2965),city("苏州","Suzhou",31.2990,120.5853),
        city("昆明","Kunming",25.0389,102.7183),city("大连","Dalian",38.9140,121.6147),
        city("沈阳","Shenyang",41.8057,123.4315),city("哈尔滨","Harbin",45.8038,126.5350),
        city("香港","Hong Kong",22.3193,114.1694,"Asia/Hong_Kong"),
        city("澳门","Macau",22.1987,113.5439,"Asia/Macau"),
        city("台北","Taipei",25.0330,121.5654,"Asia/Taipei"),
        city("东京","Tokyo",35.6762,139.6503,"Asia/Tokyo"),
        city("首尔","Seoul",37.5665,126.9780,"Asia/Seoul"),
        city("新加坡","Singapore",1.3521,103.8198,"Asia/Singapore"),
        city("吉隆坡","Kuala Lumpur",3.1390,101.6869,"Asia/Kuala_Lumpur"),
        city("曼谷","Bangkok",13.7563,100.5018,"Asia/Bangkok"),
        city("迪拜","Dubai",25.2048,55.2708,"Asia/Dubai"),
        city("新德里","New Delhi",28.6139,77.2090,"Asia/Kolkata"),
        Place(initialRight,"Firenze Florence"),city("罗马","Roma Rome",41.9028,12.4964,"Europe/Rome"),
        city("米兰","Milano Milan",45.4642,9.1900,"Europe/Rome"),
        city("巴黎","Paris",48.8566,2.3522,"Europe/Paris"),
        city("伦敦","London",51.5074,-.1278,"Europe/London"),
        city("柏林","Berlin",52.5200,13.4050,"Europe/Berlin"),
        city("马德里","Madrid",40.4168,-3.7038,"Europe/Madrid"),
        city("阿姆斯特丹","Amsterdam",52.3676,4.9041,"Europe/Amsterdam"),
        city("莫斯科","Moscow",55.7558,37.6173,"Europe/Moscow"),
        city("悉尼","Sydney",-33.8688,151.2093,"Australia/Sydney"),
        city("墨尔本","Melbourne",-37.8136,144.9631,"Australia/Melbourne"),
        city("奥克兰","Auckland",-36.8509,174.7645,"Pacific/Auckland"),
        city("纽约","New York",40.7128,-74.0060,"America/New_York"),
        city("洛杉矶","Los Angeles",34.0522,-118.2437,"America/Los_Angeles"),
        city("旧金山","San Francisco",37.7749,-122.4194,"America/Los_Angeles"),
        city("芝加哥","Chicago",41.8781,-87.6298,"America/Chicago"),
        city("多伦多","Toronto",43.6532,-79.3832,"America/Toronto"),
        city("温哥华","Vancouver",49.2827,-123.1207,"America/Vancouver"),
        city("圣保罗","São Paulo Sao Paulo",-23.5505,-46.6333,"America/Sao_Paulo"),
        city("开罗","Cairo",30.0444,31.2357,"Africa/Cairo"),
        city("开普敦","Cape Town",-33.9249,18.4241,"Africa/Johannesburg")
    )
}

internal fun localCities(input:String):List<DeskCity>{
    val q=input.trim().replace(" ","").removeSuffix("市")
    return presets.filter { it.city.name.contains(q) || it.detail.replace(" ","").contains(q,true) }.map{it.city}
}

private val climateHttp by lazy {
    OkHttpClient.Builder().callTimeout(12,TimeUnit.SECONDS).followRedirects(false).build()
}
internal suspend fun climateJson(url:HttpUrl):JSONObject = withContext(Dispatchers.IO) {
    require(url.isHttps && url.host in setOf("api.open-meteo.com","geocoding-api.open-meteo.com"))
    val call=climateHttp.newCall(Request.Builder().url(url).build())
    kotlinx.coroutines.suspendCancellableCoroutine { continuation->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object:okhttp3.Callback {
            override fun onFailure(call:okhttp3.Call,e:java.io.IOException){
                continuation.resumeWith(Result.failure(e))
            }
            override fun onResponse(call:okhttp3.Call,response:okhttp3.Response){
                continuation.resumeWith(runCatching {
                    response.use {
                        check(it.isSuccessful)
                        val body=checkNotNull(it.body)
                        check(!body.source().request(512001L))
                        JSONObject(body.string())
                    }
                })
            }
        })
    }
}

private suspend fun searchPlaces(name:String):List<Place>{
    val url=HttpUrl.Builder().scheme("https").host("geocoding-api.open-meteo.com")
        .addPathSegments("v1/search").addQueryParameter("name",name)
        .addQueryParameter("count","20").addQueryParameter("language","zh").build()
    val list=climateJson(url).optJSONArray("results")?:return emptyList()
    return (0 until list.length()).mapNotNull { i->
        val obj=list.optJSONObject(i)?:return@mapNotNull null
        runCatching {
            val city=DeskCity(obj.getString("name"),obj.getDouble("latitude"),
                obj.getDouble("longitude"),obj.getString("timezone"))
            val detail=listOf("country","admin1","admin2").mapNotNull {
                key->if(obj.isNull(key))null else obj.optString(key).takeIf{it.isNotBlank() && it!=city.name}
            }.distinct().joinToString(" · ")
            Place(city,detail)
        }.getOrNull()
    }.distinctBy{it.city}
}

private fun offset(city:DeskCity):String {
    val off=ZoneId.of(city.zone).rules.getOffset(Instant.now()).id
    return "UTC"+if(off=="Z")"+00:00" else off
}

@Composable
internal fun CityPreferences() {
    val (left,right)=rememberDeskCities()
    val prefs=LocalContext.current.placePrefs
    var edit by remember{ mutableStateOf<String?>(null) }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text("双城时钟",Modifier.weight(1f),fontSize=19.sp,fontWeight=FontWeight.Medium)
        GlassAction(onClick={prefs.edit().putString(LEFT_CITY,right.encode())
            .putString(RIGHT_CITY,left.encode()).apply()}){Text("交换")}
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        for((key,label,place) in listOf(Triple(LEFT_CITY,"左侧城市",left),Triple(RIGHT_CITY,"右侧城市",right))){
            Row(Modifier.weight(1f).glass(fieldShape).clickable{edit=key}.padding(14.dp),
                verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(label,fontSize=14.sp,color=Color.White.copy(.7f))
                    Text(place.name,fontSize=19.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                Icon(Icons.Default.ExpandMore,null)
            }
        }
    }
    edit?.let { key->
        PlacePicker(if(key==LEFT_CITY)"左侧城市" else "右侧城市", {edit=null}){city->
            prefs.edit().putString(key,city.encode()).apply()
            edit=null
        }
    }
}

@Composable
internal fun PlacePicker(title:String,close:()->Unit,select:(DeskCity)->Unit) {
    var query by remember{mutableStateOf("")}
    var online by remember{mutableStateOf<List<Place>?>(null)}
    var note by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val keyboard=LocalSoftwareKeyboardController.current
    val offline=remember(query){localCities(query).map{Place(it,"")}}
    val list=online?:offline
    fun search(){
        if(busy)return
        val name=query.trim()
        if(name.length<2){note="在线搜索至少输入两个字符";return}
        keyboard?.hide()
        busy=true
        note="正在搜索…"
        scope.launch {
            try {
                val result=searchPlaces(name)
                if(query.trim()==name){
                    online=result.ifEmpty { null }
                    note=if(result.isEmpty())"没有找到匹配城市，试试英文名或附近大城市。" else "在线结果 · Open-Meteo / GeoNames"
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){if(query.trim()==name)note="暂时无法联网，仍可选择离线城市。"}
            finally{busy=false}
        }
    }
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.widthIn(max=740.dp).fillMaxWidth(.9f).fillMaxHeight(.9f)
            .imePadding().glass(fieldShape,pressable=false),color=glassPanel,contentColor=Color.White,shape=fieldShape){
            Column(Modifier.padding(horizontal=22.dp,vertical=14.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text(title,Modifier.weight(1f),fontSize=22.sp,fontWeight=FontWeight.SemiBold)
                    GlassAction(onClick=close){Text("取消")}
                }
                Row(verticalAlignment=Alignment.CenterVertically){
                    OutlinedTextField(query,{query=it.take(72);note="";online=null},
                        Modifier.weight(1f).glass(fieldShape,pressable=false),
                        placeholder={Text("输入中文或英文城市名")},singleLine=true,
                        shape=fieldShape,colors=glassFieldColors(),
                        keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                        keyboardActions=KeyboardActions(onSearch={search()}))
                    Spacer(Modifier.width(10.dp))
                    GlassAction(onClick={search()},enabled=!busy,primary=true){Text("在线搜索")}
                }
                Text(note.ifBlank{"常用城市可离线选择。在线搜索会将城市名发给 Open-Meteo。"},
                    Modifier.padding(vertical=10.dp),fontSize=14.sp,color=Color.White.copy(.72f))
                LazyColumn(Modifier.weight(1f)){
                    items(list){option->
                        Row(Modifier.fillMaxWidth().clickable{select(option.city)}.padding(horizontal=8.dp,vertical=12.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Text(option.city.name,fontSize=18.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                                if(option.detail.isNotEmpty())Text(option.detail,color=Color.White.copy(.7f),
                                    fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                            Text(offset(option.city),fontSize=15.sp,color=Color.White.copy(.74f))
                        }
                    }
                }
            }
        }
    }
}
