package org.mobilerf

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal data class Tune(val hz:Long,val profile:Int)
internal fun guideTunes(s:Show)=listOf(
    Tune(s.hz,s.profile),Tune(433920000,0),Tune(433920000,1),
    Tune(433420000,0),Tune(434040000,0),Tune(433920000,2),Tune(433920000,3)
).distinct()

internal enum class Evidence { EMPTY, RAW, LIGHTS }
internal fun evidence(edges:Long,frames:Int)=when {
    frames>=3 -> Evidence.LIGHTS
    edges>0 -> Evidence.RAW
    else -> Evidence.EMPTY
}

internal class Guide(val attempt:Int,val uri:Uri,val name:String){
    private var start:Long?=null
    var seconds by mutableIntStateOf(20)
    var marks by mutableIntStateOf(0)
    var result by mutableStateOf<CaptureView?>(null)
    var lost by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var answer by mutableStateOf("")
    fun expired(now:Long):Boolean {
        val first=start?:now.also{start=it}
        seconds=(20-((now-first)/1000).toInt()).coerceIn(0,20)
        return seconds==0
    }
}

@Composable private fun Choice(label:String,primary:Boolean=false,action:()->Unit){
    val m=Modifier.fillMaxWidth().heightIn(min=52.dp)
    if(primary)Button(action,m){Text(label)}
    else OutlinedButton(action,m){Text(label)}
}

@Composable internal fun GuidePanel(r:Radio,connect:()->Unit){
    val g=r.guide
    val context=LocalContext.current
    val final=g?.result
    val live=g!=null && final==null && !g.failed
    val sample=final?:r.view
    val lights=evidence(sample.edges,sample.frames)==Evidence.LIGHTS
    val colors=if(g!=null && lights)r.show.decode(sample.hex) else null
    val step=when{g!=null->if(live)3 else 4;r.guideReady->2;else->1}
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom=16.dp),
        verticalArrangement=Arrangement.spacedBy(14.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("荧光棒采集",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
            Text("$step / 4",color=MaterialTheme.colorScheme.primary)
        }
        LinearProgressIndicator(progress={step/4f},modifier=Modifier.fillMaxWidth())
        Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(22.dp)){
            Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
                if(g==null || colors!=null){
                    Row(Modifier.fillMaxWidth().height(76.dp),horizontalArrangement=Arrangement.spacedBy(12.dp,Alignment.CenterHorizontally),verticalAlignment=Alignment.CenterVertically){
                        (colors?:listOf(0x75ebc4,0x8cbcff,0xc39afa,0xff9abb,0xffcf84)).take(8).forEachIndexed{i,c->
                            Box(Modifier.width(18.dp).height(if(colors!=null)64.dp else (72-12*kotlin.math.abs(i-2)).dp)
                                .background(Color(0xff000000.toInt() or c),RoundedCornerShape(12.dp)))
                        }
                    }
                }
                val title=when{
                    g==null && r.waitLights->"亮起来就可以录"
                    g==null && !r.guideReady->"你的荧光棒亮着吗？"
                    g==null && !r.ready->"连接你的 MobileRF 接收器"
                    g==null->"准备好录 20 秒了吗？"
                    g.failed->"录制没有完整保存"
                    live && (!r.busy || r.ending)->"正在保存…"
                    live && r.mode!=1->"正在等待接收器响应…"
                    live->"正在采集 · 还剩 ${g.seconds} 秒"
                    lights && g.answer.isEmpty()->"有和荧光棒相近的颜色吗？"
                    lights && g.answer=="yes"->"颜色对上了，录制已保存"
                    lights->"已保存录制，颜色还没确认"
                    sample.edges>0->"收到了信号，还不能确认是灯控"
                    else->"这次没收到信号"
                }
                Text(title,style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                Text(when{
                    g==null && !r.guideReady->"只要现场控制的荧光棒亮着就能录，一直亮同一种颜色也可以。"
                    g==null && !r.ready->"给接收器通电，打开手机蓝牙，选择自己的设备。首次配对请核对数字并短按接收器上的 BOOT 键。"
                    g==null->"把接收器拿在手里，别遮住天线。保持这个页面打开，到时自动保存。全程只接收。"
                    g.failed->"请检查剩余空间和连接状态，再试一次。"
                    live && lights->"上方是各区灯光。看看哪一种颜色和你的荧光棒最接近。保持常亮也能继续采集。"
                    live->"保持这个页面打开，等倒计时结束即可。如果荧光棒熄灭了，可以点下方按钮标记。"
                    lights->"上方是最后收到的分区颜色。不确定也可以分享这段录制，留给开发者分析。"
                    sample.edges>0->"已保留原始录制，可以分享给开发者分析。下一次会换一种接收设置。"
                    else->"检查接收器的天线。荧光棒还亮着就可以马上再试。"
                })
                if(live){
                    LinearProgressIndicator(progress={1-g.seconds/20f},modifier=Modifier.fillMaxWidth())
                    Text(if(lights)"已识别灯光数据" else if(sample.edges>0)"发现无线信号，正在辨认" else "正在等待信号")
                }
                if(g!=null && g.marks>0)Text("已标记 ${g.marks} 次熄灯")
                if(final!=null){
                    if(g.seconds>0 || g.lost)Text("录制提前结束或数据有缺失，建议再录一次。",color=MaterialTheme.colorScheme.error)
                    Text("已存入「档案」\n${g.name}",style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        when{
            g==null && !r.guideReady->{
                Choice(if(r.waitLights)"现在亮了" else "亮着，开始准备",true){r.waitLights=false;r.guideReady=true}
                if(!r.waitLights)Choice("还没亮"){r.waitLights=true}
                Choice("不确定，先试试"){r.waitLights=false;r.guideReady=true}
            }
            g==null->{
                if(!r.ready)Choice("选择接收器",true,connect)
                else Choice("开始采集 20 秒",true){r.receiveStart(0)}
                Choice("返回上一步"){r.guideReady=false}
            }
            live->if(r.mode==1 && !r.ending){
                Choice("荧光棒刚熄灭了"){r.markLightOff()}
                Choice("提前结束并保存"){r.stop()}
            }
            lights && !g.failed && g.answer.isEmpty()->{
                Choice("有，颜色对得上",true){g.answer="yes"}
                Choice("没有，颜色不一样"){g.answer="no"}
                Choice("没看清，先保留"){g.answer="unsure"}
            }
            else->{
                if(final!=null && sample.edges>0)Choice("分享这段录制",true){
                    val intent=Intent(Intent.ACTION_SEND).apply{
                        type="application/x-ndjson";putExtra(Intent.EXTRA_STREAM,g.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent,"分享录制"))
                }
                val next=if(g.failed || g.answer=="yes")g.attempt else (g.attempt+1)%guideTunes(r.show).size
                if(r.ready)Choice(if(next==g.attempt)"再录 20 秒" else "换一种方式再录 20 秒",final==null || sample.edges==0L){r.receiveStart(next)}
                else Choice("重新连接接收器",true,connect)
                Choice("完成"){r.guide=null;r.guideReady=false}
            }
        }
    }
}
