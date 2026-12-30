package org.mobilerf

import android.content.ContentUris
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock.elapsedRealtime
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.math.abs

class MainActivity:ComponentActivity(){
    private val radio by viewModels<Radio>()
    override fun onCreate(b:Bundle?){
        super.onCreate(b)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xff89efcc),secondaryContainer=Color(0xff204e49),
                background=Color(0xff10151c),surface=Color(0xff161e28))){
                Desk(radio)
            }
        }
    }
    override fun onPause(){radio.stop();super.onPause()}
}

@Composable private fun Desk(r:Radio){
    var page by rememberSaveable{mutableIntStateOf(0)}
    val request=rememberLauncherForActivityResult(RequestMultiplePermissions()){
        if(it.values.all{v->v})r.scanNow() else r.status="需要附近设备权限才能连接"
    }
    val view=LocalView.current
    DisposableEffect(r.busy){view.keepScreenOn=r.busy;onDispose{view.keepScreenOn=false}}
    if(r.showing)Devices(r)
    if(r.ota.open)UpgradeScreen(r)
    BackHandler(r.busy){r.stop()}
    Scaffold(bottomBar={NavigationBar{
        listOf("接收","灯控","档案","协议库").forEachIndexed{i,t->
            NavigationBarItem(page==i,{page=i},enabled=!r.busy,icon={Text(listOf("RX","TX","☷","{}")[i],fontWeight=FontWeight.Bold)},label={Text(t)})
        }
    }}) {pads->
        Column(Modifier.fillMaxSize().padding(pads).padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.title?:"MobileRF",maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).background(if(r.ready)MaterialTheme.colorScheme.primary else Color.Gray,CircleShape))
                        Text("  "+r.status,style=MaterialTheme.typography.labelMedium)
                    }
                }
                if(r.busy) Button({r.stop()},colors=ButtonDefaults.buttonColors(containerColor=Color(0xffffb4a9))){Text("停止")}
                else if(r.ready||r.connecting) OutlinedButton({r.showing=true}){Text("我的设备")}
                else Button({request.launch(permissions)}){Text("选择设备")}
            }
            if(r.ready && !r.busy)r.release?.let{release->
                TextButton({r.ota.open=true},Modifier.fillMaxWidth()){
                    Text("发现新固件 ${release.version} · 查看升级")
                }
            }
            if(r.busy && r.mode==2)Text("可在手机停止，也可短按 BOOT 急停。",color=MaterialTheme.colorScheme.primary)
            if(page==1 || (page==0 && !r.guided))Text("${r.show.name}  ·  ${r.show.groups} 区  ·  ${r.show.modulation} / ${r.show.kind}",
                Modifier.clickable(enabled=!r.busy){page=3},style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
            Box(Modifier.weight(1f).fillMaxWidth()){
                when(page){
                    0->Column {
                        if(!r.busy)Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                            FilterChip(r.guided,{r.guided=true},{Text("荧光棒向导")})
                            FilterChip(!r.guided,{r.guided=false},{Text("手动接收")})
                        }
                        if(r.guided)GuidePanel(r){if(r.connecting)r.showing=true else request.launch(permissions)}
                        else Receiver(r)
                    }
                    1->key(r.show){StageDesk(r,r.out)}
                    2->Library(r){page=3}
                    else->Protocols(r){page=1}
                }
            }
        }
    }
}

@Composable private fun Frequency(r:Radio,value:String=r.lightFrequency,reset:Long=r.show.hz,change:(String)->Unit={r.lightFrequency=it}){
    OutlinedTextField(value,change,Modifier.fillMaxWidth(),singleLine=true,
        label={Text("中心频率 MHz")},trailingIcon={TextButton({change(dialText(reset))}){Text("复位")}})
}
@Composable internal fun TxSettings(r:Radio,value:String=r.lightFrequency,reset:Long=r.show.hz,change:(String)->Unit={r.lightFrequency=it}){
    Frequency(r,value,reset,change)
    Text("发射功率 · 433 MHz 标称值（dBm）")
    val expanded=r.expandedPower
    for(levels in txPowers.chunked(4)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            for(g in levels) FilterChip(
                selected=r.gain==g, onClick={r.gain=g}, enabled=!r.busy && (g<=-15 || !r.ready || expanded),
                label={Text(powerLabel(g),maxLines=1)},modifier=Modifier.weight(1f)
            )
        }
    }
    if(r.ready && !expanded)Text("使用更高功率需在「我的设备」升级至 0.4.2 或以上。",style=MaterialTheme.typography.bodySmall)
    Text("模块范围 387–464 MHz。未选区发送黑色。",style=MaterialTheme.typography.bodySmall)
}

@Composable private fun Lamps(spec:Show,hex:String){
    val values=remember(hex,spec){spec.decode(hex)}
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        repeat(spec.groups){i->
            val v=values?.get(i)?:0
            Column(Modifier.width(80.dp)){
                Box(Modifier.fillMaxWidth().height(52.dp).background(Color(0xff000000.toInt() or v),MaterialTheme.shapes.medium))
                Text("${i+1} 区 · ${colorText(v)}",style=MaterialTheme.typography.labelSmall)
            }
        }
    }
    Text(hex.ifEmpty{"等待匹配报文"},fontFamily=FontFamily.Monospace)
}
@Composable private fun Trace(v:CaptureView){
    Card(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("${v.edges} 边沿    ${v.frames} 帧    ${v.gaps} 处间断")
            Canvas(Modifier.fillMaxWidth().height(88.dp).background(Color(0xff0d131c))){
                val total=v.wave.sumOf{minOf(abs(it),2500)}.coerceAtLeast(1)
                var x=0f;var y=size.height*0.8f
                for(w in v.wave){
                    val end=x+minOf(abs(w),2500)*size.width/total
                    val top=size.height*(if(w>0)0.2f else 0.8f)
                    drawLine(Color(0xff89efcc),Offset(x,y),Offset(x,top),2f)
                    drawLine(Color(0xff89efcc),Offset(x,top),Offset(end,top),2f)
                    x=end;y=top
                }
            }
            Text("脉冲分析 · 候选位串",fontWeight=FontWeight.Bold)
            Text(v.candidate.ifBlank{"等待脉冲序列"},style=MaterialTheme.typography.bodySmall,fontFamily=FontFamily.Monospace)
        }
    }
}

@Composable private fun Readings(v:CaptureView){
    Text("rtl_433 · 最近识别结果",fontWeight=FontWeight.Bold)
    if(v.readings.isEmpty())Text("暂未识别到设备，请检查频率和解调方式。")
    v.readings.forEach { reading->
        Card(Modifier.fillMaxWidth()){Text(reading,Modifier.padding(12.dp))}
    }
}

@Composable private fun Receiver(r:Radio){
    Column(Modifier.verticalScroll(rememberScrollState()).fillMaxWidth().padding(bottom=20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        if(!r.busy){
            Text("接收 · 300–348 / 387–464 / 779–928 MHz",fontWeight=FontWeight.Bold)
            Text("扩展频段需固件 0.5.0，433 MHz 天线在其他频段可能收不到信号。",style=MaterialTheme.typography.bodySmall)
            Frequency(r)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                for(f in listOf("433.92","315","345","868.3","915","433.42","434.04","390","418","450"))
                    FilterChip(r.lightFrequency==f,{r.lightFrequency=f},{Text(f)})
            }
            Text("解调方式 · kb/s")
            profiles.chunked(2).forEachIndexed{j,l->
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    l.forEachIndexed{k,name->val i=j*2+k;FilterChip(r.profile==i,{r.profile=i},{Text(name)},Modifier.weight(1f))}
                }
            }
            Text("记录门限   ${r.gate} dBm")
            Slider(r.gate.toFloat(),{r.gate=it.toInt()},valueRange=-124f..-40f)
            Button({r.receiveStart()},Modifier.fillMaxWidth(),enabled=r.ready){Text("开始接收并保存")}
            Text("保持前台。原始脉冲和已验证报文自动写入 Download/MobileRF。",style=MaterialTheme.typography.bodySmall)
        }else{
            Text("${r.lightFrequency} MHz · ${profiles[r.profile]} · ${r.dbm} dBm")
            LinearProgressIndicator(progress={((r.dbm+120)/100f).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
            Text("设备丢失 ${r.overflow} 个边沿 · 门限 ${r.gate} dBm")
        }
        if(r.saved.isNotBlank()){
            Text(r.saved,style=MaterialTheme.typography.labelMedium)
            Readings(r.view)
            Lamps(r.show,r.view.hex)
            Trace(r.view)
        }
    }
}

@Composable private fun Library(r:Radio,edit:()->Unit){
    val scope=rememberCoroutineScope()
    var error by remember{mutableStateOf("")}
    var files by remember{mutableStateOf(listOf<Pair<String,Uri>>())}
    fun open(uri:Uri?,spec:Show?=null){
        if(r.reading)return
        scope.launch{
            r.reading=true;error="";r.sourceUri=uri
            try{r.file=withContext(Dispatchers.IO){load(r.app,uri,spec)}}
            catch(e:Exception){error="打开失败 · ${e.message}"}
            finally{r.reading=false}
        }
    }
    val picker=rememberLauncherForActivityResult(OpenDocument()){it?.let{u->open(u)}}
    LaunchedEffect(r.archiveRevision){
        files=withContext(Dispatchers.IO){
            val table=MediaStore.Downloads.EXTERNAL_CONTENT_URI
            buildList{
                r.app.contentResolver.query(table,arrayOf("_id","_display_name"),"relative_path=?",arrayOf("Download/MobileRF/"),"_id DESC")?.use {c->
                    while(c.moveToNext())if(c.getString(1).endsWith(".jsonl"))add(c.getString(1) to ContentUris.withAppendedId(table,c.getLong(0)))
                }
            }
        }
    }
    val file=r.file
    if(file!=null){
        key(file){Player(r,file,error,{r.sourceUri?.let{open(it,r.show)}},edit)}
        return
    }
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Button({picker.launch(arrayOf("*/*"))},Modifier.fillMaxWidth(),enabled=!r.reading){Text(if(r.reading)"读取中…" else "打开 JSONL")}
        OutlinedButton({open(null)},Modifier.fillMaxWidth(),enabled=!r.reading){Text("试灯样例 · 红绿渐变 10 秒")}
        Text("档案优先使用录制时的协议。可用当前场次重新解码原始脉冲，兼容旧版 PWM81 文件。")
        if(error.isNotBlank())Text(error)
        for((name,uri) in files) OutlinedCard(onClick={open(uri)},modifier=Modifier.fillMaxWidth()){
            Text(name,Modifier.padding(16.dp))
        }
    }
}

@Composable private fun Player(r:Radio,file:Recording,error:String,reanalyze:()->Unit,edit:()->Unit){
    var tune by remember{mutableStateOf(dialText(file.frequency))}
    val spec=file.spec
    val marks=file.frames
    val first=remember{marks.firstOrNull{spec.decode(it.hex)?.any{v->v!=0}==true}?:marks.firstOrNull()}
    var offset by remember{mutableStateOf(((first?.us?:0)/1000/1000.0).toString())}
    var length by remember{mutableStateOf("10")}
    var loop by remember{mutableStateOf(true)}
    var preview by remember{mutableStateOf(false)}
    var slow by remember{mutableStateOf(false)}
    var confirm by remember{mutableStateOf(false)}
    val clip=remember(offset,length){
        runCatching {
            val start=offset.toBigDecimal().movePointRight(6).longValueExact()
            val span=length.toBigDecimal().movePointRight(6).longValueExact()
            require(start>=0 && span in 1000..3600000000L)
            val chosen=marks.filter{it.us>=start && it.us-start<span}
            chosen.map{Mark(it.us-chosen.first().us,it.hex)}
        }.getOrDefault(emptyList())
    }
    var display by remember{mutableStateOf("")}
    LaunchedEffect(preview,clip){
        display=clip.firstOrNull()?.hex.orEmpty()
        if(preview&&clip.isNotEmpty()){
            val origin=elapsedRealtime()
            val period=clip.last().us+spec.interval
            var i=0
            while(isActive){
                val us=(elapsedRealtime()-origin)*(if(slow)250 else 1000)
                if(!loop&&us>=period){preview=false;break}
                val pos=us%period
                if(pos<clip[i].us)i=0
                while(i<clip.lastIndex&&clip[i+1].us<=pos)i++
                display=clip[i].hex
                delay(20)
            }
        }
    }
    BackHandler(!r.busy){r.file=null}
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom=16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        TextButton({r.file=null},enabled=!r.busy){Text("返回档案")}
        Text(file.config+" · ${marks.size} 帧"+if(marks.isNotEmpty())" · ${marks.last().us/1000000.0} 秒" else "")
        if(file.lightOff.isNotEmpty())Text("手动标记熄灯 · "+file.lightOff.joinToString("、",limit=12){"${it/1000.0} 秒"})
        if(file.observations.isNotEmpty())Text("现场标记\n"+file.observations.joinToString("\n",limit=20))
        if(file.raw.edges>0 && !file.rawOnly)Readings(file.raw)
        else if(marks.isEmpty() && file.raw.edges==0L)Text("这段录制没有收到信号。")
        if(marks.isNotEmpty()){
            Lamps(spec,if(r.busy)r.replayHex else display)
            if(!r.busy){
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedTextField(offset,{offset=it},Modifier.weight(1f),label={Text("起点（秒）")},singleLine=true)
                    OutlinedTextField(length,{length=it},Modifier.weight(1f),label={Text("时长（秒）")},singleLine=true)
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    FilterChip(loop,{loop=!loop},{Text("循环")})
                    FilterChip(slow,{slow=!slow},{Text("预览 ×0.25")})
                    TextButton({preview=!preview},enabled=clip.isNotEmpty()){Text(if(preview)"停止预览" else "屏幕预览")}
                }
                Button({confirm=true},Modifier.fillMaxWidth(),enabled=r.ready&&clip.isNotEmpty()){Text("射频回放 · ${clip.size} 帧")}
                TxSettings(r,tune,file.frequency){tune=it}
            }
        }else if(file.raw.edges>0 && !file.rawOnly)Text("没有通过校验的灯控帧。")
        if(file.raw.edges>0){
            if(!r.busy){
                OutlinedButton(reanalyze,enabled=!r.reading){Text(if(r.reading)"重新解码中…" else "用「${r.show.name}」重新解码")}
                if(error.isNotBlank())Text(error)
            }
            Text("录制总计 · ${file.raw.edges} 边沿 · ${file.raw.gaps} 处间断")
            Text("设备丢失边沿 · ${file.loss?.toString()?:"未记录"}")
            if(file.windows.size>1){
                var pos by remember{mutableFloatStateOf(0f)}
                val w=file.windows[pos.toInt()]
                Text("脉冲快照 · ${w.at/1000.0} s · ${w.view.dbm} dBm")
                Slider(pos,{pos=it},valueRange=0f..file.windows.lastIndex.toFloat())
                Trace(w.view)
                if(!r.busy)TextButton({r.draft=candidate(file,w.view);edit()}){Text("从此快照生成候选配置")}
            }else {
                Trace(file.raw)
                if(!r.busy)TextButton({r.draft=candidate(file,file.raw);edit()}){Text("生成候选配置")}
            }
        }
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("确认回放？")},
        text={Text("${spec.name} · ${spec.modulation} / ${spec.kind}\n$tune MHz · ${powerLabel(r.gain)} dBm · ${if(spec.repeats>0)"限 ${spec.repeats} 帧" else if(loop)"循环" else "一次"}\n确认后立即发射，按记录节奏更新灯色，空档保持上一颜色。仅在获准的屏蔽环境测试。")},
        confirmButton={TextButton({confirm=false;preview=false;r.transmit(clip.first().hex,clip,loop,spec,frequency=tune)}){Text("开始发射")}},
        dismissButton={TextButton({confirm=false}){Text("取消")}})
}
