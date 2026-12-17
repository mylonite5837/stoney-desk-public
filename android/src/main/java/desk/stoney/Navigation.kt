package desk.stoney

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val widgets=listOf("calendar","music","photo")
internal val faces=listOf("desk","digital","world","gallery","night")
internal fun cycle(items:List<String>,active:String,step:Int):String=
    items[Math.floorMod(items.indexOf(active)+step,items.size)]

internal data class Page(
    val mode:String="desk", val widget:String="calendar", val fallback:String="calendar",
    val overlay:String=""
){
    fun select(id:String):Page=when(id){
        "focus","settings","player"->copy(overlay=id)
        in widgets->copy(mode="desk",widget=id,fallback=if(id=="music")fallback else id,overlay="")
        in faces->copy(mode=id,overlay="")
        else->this
    }
    fun close()=copy(overlay="")
    fun onPlay(allowed:Boolean):Page=if(allowed&&overlay.isEmpty())select("music") else this
    fun idle(pinned:Boolean,playing:Boolean,elapsed:Long):Page=
        if(!pinned&&!playing&&mode=="desk"&&widget=="music"&&overlay.isEmpty()&&elapsed>=300000L)
            select(fallback) else this
}

private val hhmm=DateTimeFormatter.ofPattern("HH:mm",Locale.ROOT)
internal fun ruleAt(now:LocalDateTime,prefs:DeskPrefs,charging:Boolean,page:Page,playing:Boolean):SceneRule? {
    if(prefs.pinned||page.overlay=="settings")return null
    val time=hhmm.format(now)
    return prefs.rules.lastOrNull{
        it.enabled && now.dayOfWeek.value in it.days && it.time==time && (!it.chargingOnly||charging) &&
            (it.interrupt || (page.overlay.isEmpty() && !(playing&&page.mode=="desk"&&page.widget=="music")))
    }
}
