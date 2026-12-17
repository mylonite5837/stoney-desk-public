package desk.stoney

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import kotlin.math.roundToInt

private const val SOURCE="weather.source"
private const val RETRY="weather.retry"
private const val HERE="device"
private const val COARSE=Manifest.permission.ACCESS_COARSE_LOCATION
private const val REFRESH_MS=30*60*1000L
private const val EXPIRE_MS=3*60*60*1000L
private val weatherStatus by lazy { mutableStateOf("") }

private fun Context.mayLocate()=checkSelfPermission(COARSE)==PackageManager.PERMISSION_GRANTED

@Composable
internal fun WeatherPreferences(){
    val app=LocalContext.current.applicationContext
    val source=rememberPlace(SOURCE)
    val selected=remember(source){decodeCity(source)}
    var picking by remember{mutableStateOf(false)}
    var denied by remember{mutableStateOf(false)}
    fun use(choice:String){
        denied=false
        app.placePrefs.edit().putString(SOURCE,choice)
            .putString(RETRY,SystemClock.elapsedRealtimeNanos().toString()).apply()
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){allowed->
        if(allowed)use(HERE) else denied=true
    }
    val title=when{
        selected!=null -> "天气城市 · ${selected.name}"
        source==HERE -> "天气位置 · 跟随设备"
        else -> "天气位置 · 尚未设置"
    }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text(title,fontSize=17.sp)
        Text("使用定位时，仅在前台获取大致位置，取整到约 0.1° 后发送给 Open-Meteo。也可以手动选择城市。",fontSize=14.sp,lineHeight=20.sp,color=Color.White.copy(.75f))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment=Alignment.CenterVertically){
            GlassAction(onClick={if(app.mayLocate())use(HERE) else permission.launch(COARSE)},
                primary=source==HERE){Text("使用定位")}
            GlassAction(onClick={picking=true},primary=selected!=null){Text("选择城市")}
            if(source.isNotEmpty()){
                GlassAction(onClick={use("")}){ Text(if(source==HERE)"停用定位" else "清除城市") }
                GlassAction(onClick={use(source)}){Text("刷新天气")}
            }
        }
        val message=if(denied)"未获得权限，可手动选择城市，或在系统设置中允许大致位置。" else weatherStatus.value
        if(message.isNotBlank())Text(message,fontSize=14.sp,lineHeight=20.sp,color=Color.White.copy(.85f))
    }
    if(picking)PlacePicker("天气城市",{picking=false}) { city->
        use(city.encode())
        picking=false
    }
}

// All requests use this grid, even if a system provider returns a finer fix.
// The device's coordinates are never written to the preferences or logs.
internal fun weatherGrid(value:Double)=(value*10.0).roundToInt()/10.0
private data class GridPoint(val lat:Double,val lon:Double)
private fun Location.toGrid():GridPoint? {
    if(latitude !in -90.0..90.0 || longitude !in -180.0..180.0)return null
    if(SystemClock.elapsedRealtimeNanos()-elapsedRealtimeNanos !in 0L..900_000_000_000L)return null
    return GridPoint(weatherGrid(latitude),weatherGrid(longitude))
}

@Suppress("DEPRECATION")
@SuppressLint("MissingPermission")
private suspend fun currentPoint(app:Context):GridPoint? {
    if(!app.mayLocate())return null
    val manager=app.getSystemService(LocationManager::class.java)?:return null
    if(!manager.isLocationEnabled)return null
    val providers=buildList {
        if(Build.VERSION.SDK_INT>=31)add(LocationManager.FUSED_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
    }.filter { runCatching{manager.isProviderEnabled(it)}.getOrDefault(false) }
    val cached=(providers+LocationManager.PASSIVE_PROVIDER).mapNotNull {
        runCatching{manager.getLastKnownLocation(it)}.getOrNull()
    }.maxByOrNull{it.elapsedRealtimeNanos}?.toGrid()
    if(cached!=null)return cached
    for(provider in providers){
        val fix=try {
            withTimeoutOrNull(7000L){
                suspendCancellableCoroutine<Location?> { result->
                    val signal=androidx.core.os.CancellationSignal()
                    result.invokeOnCancellation { signal.cancel() }
                    LocationManagerCompat.getCurrentLocation(manager,provider,signal,app.mainExecutor){location->
                        result.resumeWith(Result.success(location))
                    }
                }
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){null}
        fix?.toGrid()?.let{return it}
    }
    return null
}

internal fun weatherFromCode(temp:Int,code:Int,day:Boolean):Weather {
    val (symbol,label)=when(code){
        0 -> (if(day)"sun" else "moon") to "晴"
        1,2 -> (if(day)"part" else "cloud") to "多云"
        3 -> "cloud" to "阴"
        45,48 -> "fog" to "雾"
        in 71..77,85,86 -> "snow" to "雪"
        in 95..99 -> "storm" to "雷雨"
        in 51..67,in 80..82 -> "rain" to "雨"
        else -> "cloud" to "阴"
    }
    return Weather(temp,symbol,label)
}

private suspend fun fetchWeather(point:GridPoint):Weather{
    val url=HttpUrl.Builder().scheme("https").host("api.open-meteo.com")
        .addPathSegments("v1/forecast").addQueryParameter("latitude",point.lat.toString())
        .addQueryParameter("longitude",point.lon.toString())
        .addQueryParameter("current","temperature_2m,weather_code,is_day").build()
    val current=climateJson(url).getJSONObject("current")
    val temp=current.getDouble("temperature_2m")
    require(temp in -100.0..70.0)
    return weatherFromCode(temp.roundToInt(),current.getInt("weather_code"),current.getInt("is_day")==1)
}

private data class Forecast(val point:GridPoint,val observation:Weather,val received:Long)
internal fun weatherRetryMs(failures:Int)=minOf(REFRESH_MS,60_000L shl (failures-1).coerceIn(0,5))

@Composable
internal fun rememberLocalWeather(active:Boolean, enabled:Boolean):Weather? {
    val app=LocalContext.current.applicationContext
    val source=rememberPlace(SOURCE)
    val retry=rememberPlace(RETRY)
    val manual=remember(source){decodeCity(source)}
    // Forget previous city immediately on change. Cache is in memory only.
    var cache by remember(source,enabled){mutableStateOf<Forecast?>(null)}
    var handledRetry by remember(source){mutableStateOf(retry)}
    LaunchedEffect(active,enabled,source,retry){
        if(!enabled || source.isEmpty()){weatherStatus.value="";return@LaunchedEffect}
        if(!active)return@LaunchedEffect
        if(manual==null && source!=HERE)return@LaunchedEffect
        var failures=0
        while(isActive){
            if(source==HERE && !app.mayLocate()){
                cache=null
                weatherStatus.value="请点「使用定位」授权，或手动选择城市。"
                return@LaunchedEffect
            }
            val age=cache?.let{SystemClock.elapsedRealtime()-it.received}?:EXPIRE_MS
            if(handledRetry==retry && age in 0L until REFRESH_MS){
                weatherStatus.value=""
                delay(REFRESH_MS-age)
                continue
            }
            handledRetry=retry
            if(age>=EXPIRE_MS)cache=null
            var missing=false
            try{
                val point=if(manual!=null)GridPoint(weatherGrid(manual.latitude),weatherGrid(manual.longitude)) else {
                    weatherStatus.value="正在获取大致位置…"
                    currentPoint(app)
                }
                if(point==null)missing=true else {
                    if(cache?.point!=point)cache=null
                    if(source==HERE && !app.mayLocate())throw SecurityException()
                    weatherStatus.value="正在更新天气…"
                    val next=fetchWeather(point)
                    cache=Forecast(point,next,SystemClock.elapsedRealtime())
                    weatherStatus.value=""
                    failures=0
                    delay(REFRESH_MS)
                    continue
                }
            }catch(e:CancellationException){throw e}
            catch(_:SecurityException){cache=null;missing=true}
            catch(_:Exception){ /* Timeout, invalid payload or disconnected device. */ }
            val note=if(missing)"暂时无法定位，请检查系统定位服务或选择城市。" else "天气更新失败，将自动重试。"
            weatherStatus.value=note+if(cache!=null)"当前显示最近一次天气。" else ""
            val untilExpiry=cache?.let{EXPIRE_MS-(SystemClock.elapsedRealtime()-it.received)}?:EXPIRE_MS
            delay(minOf(weatherRetryMs(++failures),untilExpiry.coerceAtLeast(1000L)))
        }
    }
    return if(enabled)cache?.observation else null
}
