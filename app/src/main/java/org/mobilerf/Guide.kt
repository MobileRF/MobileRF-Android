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

internal data class SignalLock(val khz:Int,val profile:Int,val gate:Int,val dbm:Int,val attenuation:Int)
internal fun parseLock(p:ByteArray):SignalLock {
    require(p.size==9 && p[0]==76.toByte())
    val khz=p.word(1) or (p.word(3) shl 16)
    val lock=SignalLock(khz,p[5].toInt(),p[6].toInt(),p[7].toInt(),p[8].toInt())
    require(receiveBand(khz*1000L) && lock.profile in 1..3 && lock.gate in -92..-18 &&
        lock.dbm in -92..0 && lock.attenuation in 0..18 step 6)
    return lock
}

internal val colorChoices=listOf("红","橙","黄","绿","蓝","紫","粉","白","其他")
internal val neighborChoices=listOf("相同","不同","看不清")

internal class Guide(val uri:Uri,val name:String){
    private var start:Long?=null
    var seconds by mutableIntStateOf(20)
    var marks by mutableIntStateOf(0)
    var result by mutableStateOf<CaptureView?>(null)
    var lost by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var color by mutableStateOf("")
    var nearby by mutableStateOf("")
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
    val scanning=r.searching
    val upgrade=r.ready && !r.scanSupported
    fun prepare(state:String){
        r.waitLights=false;r.guideReady=true;r.lightState=state
        if(r.ready && !upgrade)r.search()
    }
    val context=LocalContext.current
    val final=g?.result
    val live=g!=null && final==null && !g.failed
    val sample=final?:r.view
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
                if(g==null && !scanning){
                    Row(Modifier.fillMaxWidth().height(76.dp),horizontalArrangement=Arrangement.spacedBy(12.dp,Alignment.CenterHorizontally),verticalAlignment=Alignment.CenterVertically){
                        listOf(0x75ebc4,0x8cbcff,0xc39afa,0xff9abb,0xffcf84).forEachIndexed{i,c->
                            Box(Modifier.width(18.dp).height((72-12*kotlin.math.abs(i-2)).dp)
                                .background(Color(0xff000000.toInt() or c),RoundedCornerShape(12.dp)))
                        }
                    }
                }
                val title=when{
                    scanning->if(r.mode==4)"正在尝试不同接收方式" else "正在搜索现场信号"
                    g==null && r.waitLights->"亮起来就可以录"
                    g==null && !r.guideReady->"你的荧光棒亮着吗？"
                    g==null && !r.ready->"连接你的 MobileRF 接收器"
                    g==null && upgrade->"请先更新接收器"
                    g==null && r.searchError.isNotEmpty()->r.searchError
                    g==null->"准备好搜索信号了吗？"
                    g.failed->"录制没有完整保存"
                    live && (!r.busy || r.ending)->"正在保存…"
                    live && r.mode!=1->"正在等待接收器响应…"
                    live->"正在采集 · 还剩 ${g.seconds} 秒"
                    sample.edges>0->"原始信号已保存"
                    else->"这次没收到信号"
                }
                Text(title,style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                Text(when{
                    scanning->"从最强的频点开始尝试接收。读到数据后会自动录制 20 秒，请保持页面打开。"
                    g==null && !r.guideReady->"只要现场控制的荧光棒亮着就能录，一直亮同一种颜色也可以。"
                    g==null && !r.ready->"给接收器通电，打开手机蓝牙，选择自己的设备。首次配对请核对数字并短按接收器上的 BOOT 键。"
                    g==null && upgrade->"自动搜索需要 0.6.1 或更新固件。打开固件升级，选择随 App 提供的固件。"
                    g==null->"请让天线保持无遮挡。收到数据后会自动录制 20 秒。"
                    g.failed->"请检查剩余空间和连接状态，再试一次。"
                    live->"可以点选你看到的颜色，颜色变了可以再点。一直亮着也能录，不回答也会保存。"
                    sample.edges>0->"录制可能包含其他无线信号。可以分享给开发者，也可以重新搜索。"
                    else->"检查接收器的天线。荧光棒还亮着就可以马上再试。"
                })
                if(scanning)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(live){
                    LinearProgressIndicator(progress={1-g.seconds/20f},modifier=Modifier.fillMaxWidth())
                    Text(if(sample.edges>0)"正在记录无线信号" else "正在等待信号")
                }
                if(g!=null && (g.color.isNotEmpty() || g.nearby.isNotEmpty()))
                    Text("现场标记 · "+listOfNotNull(g.color.takeIf{it.isNotEmpty()},g.nearby.takeIf{it.isNotEmpty()}?.let{"周围$it"}).joinToString(" · "))
                if(g!=null && g.marks>0)Text("已标记 ${g.marks} 次熄灯")
                if(final!=null){
                    if(g.seconds>0 || g.lost)Text("录制提前结束或数据有缺失，建议再录一次。",color=MaterialTheme.colorScheme.error)
                    Text("已存入「档案」\n${g.name}",style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        when{
            scanning->Choice("取消搜索"){r.stop()}
            g==null && !r.guideReady->{
                Choice(if(r.waitLights)"现在亮了" else if(r.ready && !upgrade)"亮着，开始搜索" else "亮着，继续",true){prepare("on")}
                if(!r.waitLights)Choice("还没亮"){r.waitLights=true}
                Choice("不确定，先试试"){prepare("unsure")}
            }
            g==null->{
                if(!r.ready)Choice("选择接收器",true,connect)
                else if(upgrade)Choice("打开固件升级",true){r.ota.open=true}
                else Choice("自动搜索并录制",true){r.search()}
                Choice("返回上一步"){r.guideReady=false}
            }
            live->if(r.mode==1 && !r.ending){
                Text("你手里的荧光棒是什么颜色？",fontWeight=FontWeight.Bold)
                colorChoices.chunked(3).forEach { row->
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        row.forEach{color->
                            FilterChip(g.color==color,{r.observe("color",color)},{Text(color)},Modifier.weight(1f))
                        }
                    }
                }
                Text("旁边人的荧光棒和你颜色一样吗？",fontWeight=FontWeight.Bold)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    neighborChoices.forEach{value->
                        FilterChip(g.nearby==value,{r.observe("nearby",value)},{Text(value)},Modifier.weight(1f))
                    }
                }
                Choice("荧光棒刚熄灭了"){r.observe("light_off")}
                Choice("提前结束并保存"){r.stop()}
            }
            else->{
                if(final!=null && sample.edges>0)Choice("分享这段录制",true){
                    val intent=Intent(Intent.ACTION_SEND).apply{
                        type="application/x-ndjson";putExtra(Intent.EXTRA_STREAM,g.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent,"分享录制"))
                }
                if(r.ready)Choice("重新搜索并录制",final==null || sample.edges==0L){r.search()}
                else Choice("重新连接接收器",true,connect)
                Choice("完成"){r.guide=null;r.guideReady=false}
            }
        }
    }
}
