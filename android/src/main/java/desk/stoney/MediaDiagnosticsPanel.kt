package desk.stoney

import android.content.ClipData
import android.content.ClipboardManager
import android.media.session.MediaSession
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.collect
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val secondaryText = Color(0xffc6cce0)
private val panelAccent = Color(0xffbdceff)

@Composable
internal fun MediaDiagnosticsPanel(native: NativeMusic, close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    var request by remember { mutableIntStateOf(0) }
    var result by remember(request) { mutableStateOf<MediaReport?>(null) }
    var checking by remember(request) { mutableStateOf(true) }
    var feedback by remember(request) { mutableStateOf("") }
    val scroll = rememberScrollState()

    var deep by remember { mutableStateOf(false) }
    var snapshotToken by remember(request) { mutableStateOf<MediaSession.Token?>(null) }
    var sample by remember(request) { mutableStateOf<TrackSample?>(null) }
    var watching by remember(request) { mutableStateOf(false) }
    var run by remember(request) { mutableIntStateOf(0) }

    // Opening the page still takes only a basic snapshot. Only the explicit
    // deep check makes a short-lived connection to the media library.
    LaunchedEffect(request) {
        val token = native.sessionToken
        val song = native.song
        snapshotToken = token
        scroll.scrollTo(0)
        result = try {
            val basic = withContext(Dispatchers.IO) { readMediaReport(app, token, song) }
            if (deep) {
                val browser = probeMediaBrowser(app, token)
                val fields = withContext(Dispatchers.IO) { inspectMediaFields(app, token) }
                val queue=basic.sections.firstOrNull{it.first=="播放队列"}?.second?.firstOrNull()?.second
                val connection=browser.firstOrNull()?.second?.firstOrNull()?.second?:"未检测"
                basic.copy(headline="深度检测完成",
                    detail="桌面队列　${queue?:"无法读取"}　·　媒体库　$connection。浏览目录的顺序可能与实际播放顺序不同。",
                    sections=browser+fields+basic.sections,success=connection=="已连接")
            } else basic
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        checking = false
    }

    // Passive callback only. Do not store the track identity or run a
    // background service. The final summary is retained until a new test.
    LaunchedEffect(request,run,watching) {
        if (!watching) return@LaunchedEffect
        scroll.scrollTo(0)
        try {
            val completed = withTimeoutOrNull(60_000L) {
                trackMediaChanges(app,snapshotToken).collect { sample=it }
                true
            }
            feedback=if(completed==null)"跟踪满 60 秒，已自动停止。" else "跟踪已结束。"
        } catch(e:CancellationException) {
            throw e
        } catch(_:Exception) {
            feedback="跟踪中断，请确认播放状态。"
        }
        watching=false
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.widthIn(max = 1032.dp).fillMaxWidth(.91f).fillMaxHeight(.91f).glass(RoundedCornerShape(24.dp),pressable=false),
            shape = RoundedCornerShape(24.dp), color = glassPanel, contentColor = Color.White
        ) {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("媒体诊断", fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                    Text("网易云音乐", Modifier.weight(1f).padding(start = 14.dp),
                        color = secondaryText, fontSize = 15.sp)
                    Row(Modifier.widthIn(max=400.dp).horizontalScroll(rememberScrollState()),
                        verticalAlignment=Alignment.CenterVertically) {
                        GlassAction(enabled=!checking && !watching,onClick={deep=!deep;request++}){
                            Text(if(deep)"基础检测" else "深度检测",color=if(checking || watching)Color.Gray else panelAccent,fontSize=16.sp)
                        }
                        if(deep && snapshotToken!=null && !checking && result!=null) {
                            GlassAction(onClick={
                                if(watching) {
                                    watching=false
                                    feedback="已停止跟踪，结果已加入报告。"
                                } else {
                                    feedback=""
                                    sample=null
                                    run++
                                    watching=true
                                }
                            }){Text(if(watching)"停止跟踪" else "跟踪切歌",color=panelAccent,fontSize=16.sp)}
                        }
                    }
                    GlassAction(onClick = close) { Text("关闭", color = panelAccent, fontSize = 16.sp) }
                }
                val report = result?.let { base ->
                    val snapshot=sample
                    if(snapshot==null)base else base.copy(sections=listOf(snapshot.section)+base.sections)
                }
                if (report == null) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        if (checking) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(22.dp), color = panelAccent, strokeWidth = 2.dp)
                                Text(if(deep)"正在连接网易云媒体库…" else "正在读取播放信息…", Modifier.padding(start = 12.dp))
                            }
                        } else Text("读取失败，请确认网易云音乐正在播放后重新检测。")
                    }
                } else {
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                        val columns = if (maxWidth >= 740.dp) 2 else 1
                        val tint = if (report.success) Color(0xff94e6ce) else Color(0xffffd39f)
                        Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(Modifier.fillMaxWidth().background(tint.copy(alpha = .09f),
                                RoundedCornerShape(16.dp)).padding(horizontal = 18.dp, vertical = 14.dp)) {
                                Text(if(watching)"已记录 ${sample?.changes?:0} 次切歌" else report.headline, color = tint, fontSize = 20.sp,
                                    lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
                                Text(if(watching)"请用网易云音乐或系统媒体控件切歌。60 秒后自动停止，报告仅记录变化类型和次数。" else report.detail, Modifier.padding(top = 4.dp), fontSize = 15.sp, lineHeight = 22.sp)
                            }
                            for (group in report.sections.chunked(columns)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    for ((title, rows) in group) {
                                        DiagnosticSection(title, rows, Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(color = Color.White.copy(alpha = .12f))
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(feedback.ifEmpty { if(deep)"本机只读检测。报告不含歌名、歌手和地址。" else "仅在本机检测。深度检测会尝试连接网易云媒体库。" },
                        Modifier.weight(1f), color = secondaryText, fontSize = 14.sp, lineHeight = 20.sp)
                    GlassAction(onClick = { request++ }, enabled = !checking && !watching) {
                        Text("重新检测", fontSize = 15.sp, color = if (checking || watching) Color.Gray else panelAccent)
                    }
                    GlassAction(enabled = report != null && !watching,primary=true,
                        onClick = {
                            if (report != null) {
                                feedback = try {
                                    val clipboard = checkNotNull(app.getSystemService(ClipboardManager::class.java))
                                    clipboard.setPrimaryClip(ClipData.newPlainText("媒体诊断", report.shareText()))
                                    "诊断结果已复制，可以直接粘贴。"
                                } catch (_: Exception) {
                                    "复制失败，请重试或截图。"
                                }
                            }
                        }) { Text("复制诊断结果", fontSize = 15.sp) }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticSection(title: String, rows: List<Pair<String, String>>, modifier: Modifier) {
    Column(modifier.background(Color.White.copy(alpha = .055f), RoundedCornerShape(16.dp))
        .padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(title, Modifier.padding(bottom = 6.dp), color = panelAccent,
            fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        for ((label, value) in rows) {
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(label, Modifier.weight(.44f), color = secondaryText, fontSize = 15.sp, lineHeight = 21.sp)
                Text(value, Modifier.weight(.56f), textAlign = TextAlign.End, fontSize = 15.sp, lineHeight = 21.sp)
            }
        }
    }
}
