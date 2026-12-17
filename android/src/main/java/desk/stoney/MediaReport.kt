package desk.stoney

internal typealias DiagnosticSectionData = Pair<String,List<Pair<String,String>>>

// Only presentation-safe facts cross into the UI or the clipboard. No metadata
// values, queue IDs, URIs, session tokens, exception messages or custom labels.
internal data class MediaReport(
    val headline:String, val detail:String, val sections:List<DiagnosticSectionData>,
    val success:Boolean=false
) {
    fun shareText()=buildString {
        appendLine("Stoney Desk · 本地媒体诊断")
        appendLine(headline)
        appendLine(detail)
        for ((title,rows) in sections) {
            appendLine()
            appendLine("【$title】")
            for ((label,value) in rows) appendLine("$label　$value")
        }
    }.trimEnd()
}

internal data class QueueEvidence(
    val size:Int?, val queueFailed:Boolean, val hasState:Boolean,
    val jump:Boolean, val activeKnown:Boolean, val activeIndex:Int,
    val invalidIds:Int, val duplicates:Int, val matchedSession:Boolean,
    val prepared:Int, val loaded:Int, val consistent:Boolean
)

internal data class QueueVerdict(val headline:String,val detail:String,val success:Boolean=false)

internal fun assessQueue(e:QueueEvidence):QueueVerdict = with(e) {
    when {
        queueFailed -> QueueVerdict("播放队列读取失败",
            "本次查询出错，无法判断队列是否存在。请等播放稳定后重新检测。")
        size==null -> QueueVerdict("本次未提供播放队列",
            "系统返回了空值，无法获得前后曲目。可以换到普通歌单中间的一首歌再测。")
        size==0 -> QueueVerdict("播放队列为空",
            "播放器返回了列表，里面有 0 首歌。请切换到有多首歌的歌单再测。")
        size==1 -> QueueVerdict("队列只有一首歌",
            "本次列表里没有相邻曲目。可以从较长歌单的中间开始播放再测。")
        !hasState -> QueueVerdict("已读到队列，缺少播放状态",
            "系统没有返回可用的播放状态，暂时无法判断跳转能力和当前位置。")
        !jump && matchedSession && consistent && prepared>0 -> QueueVerdict(
            "已定位当前曲目，未声明按曲目跳转",
            "第 ${activeIndex+1} 项，侧边封面已加载 $loaded / $prepared。通过上一首、下一首切换，随机播放顺序可能不同。",true)
        !jump && (!matchedSession || prepared>0) -> QueueVerdict("有队列，桌面状态正在变化",
            "此次查询未声明按曲目跳转，与桌面记录暂时不一致。请稍后重新检测。")
        !jump -> QueueVerdict("有队列，未声明按曲目跳转",
            "系统返回了 ${size} 首歌。尚未确认唯一的当前曲目，请切换歌曲后重试。")
        !activeKnown -> QueueVerdict("缺少当前队列编号",
            "播放器给出了列表，但没有标出正在播放哪一项。可参考下方的匹配结果。")
        invalidIds>0 || duplicates>0 -> QueueVerdict("队列编号有缺失或重复",
            "当前版本要求整个队列的编号都有效且唯一，以免点选时播放到其他歌曲。")
        activeIndex<0 -> QueueVerdict("当前编号不在队列中",
            "列表和播放状态可能还没同步。请等几秒后重新检测。")
        !matchedSession || !consistent -> QueueVerdict("队列可用，桌面数据尚未同步",
            "已读到第 ${activeIndex+1} 项，桌面当前记录与这次查询不同。请等几秒再测。")
        loaded<prepared -> QueueVerdict("已定位当前曲目，部分封面缺图",
            "桌面已准备 ${prepared} 张侧边唱片，其中 ${loaded} 张有图。其余使用音符占位。")
        else -> QueueVerdict("已定位当前曲目",
            "队列共 ${size} 首，当前是第 ${activeIndex+1} 首。桌面已准备 ${prepared} 张可点选的侧边封面。",true)
    }
}
