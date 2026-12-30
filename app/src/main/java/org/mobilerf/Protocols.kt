package org.mobilerf

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

internal fun candidate(file:Recording,view:CaptureView):String{
    val doc=JSONObject(file.spec.doc.toString())
    doc.put("name","待验证 · ${file.frequency/1000} kHz").put("template","脉冲候选")
    for(k in listOf("city","artist","year","commands"))doc.remove(k)
    val radio=doc.getJSONObject("radio")
    radio.put("frequency",file.frequency)
    val profile=profiles.indexOfFirst{file.config.endsWith(it)}
    if(profile>=0)radio.put("modulation",listOf("OOK","OOK","2-FSK","GFSK")[profile]).put("rate",if(profile==1)38400 else 9600)
    val train=view.wave.zipWithNext().filter{(a,b)->a in 20..2000 && -b in 20..2000}
    if(train.size>=10){
        val hi=train.map{it.first}.sorted()
        val lo=train.map{-it.second}.sorted()
        val deltaH=hi[hi.size*4/5]-hi[hi.size/5]
        val deltaL=lo[lo.size*4/5]-lo[lo.size/5]
        val ppm=deltaL>deltaH*1.5
        val sorted=train.sortedBy{if(ppm)-it.second else it.first}
        fun symbol(p:Pair<Int,Int>)=JSONArray(listOf(p.first,-p.second))
        val a=sorted[sorted.size/5]
        val b=sorted[sorted.size*4/5]
        if(max(deltaH,deltaL)>=10){
            doc.getJSONObject("encoding").put("type",if(ppm)"PPM" else "PWM")
                .put("periodNs",0).put("zero",symbol(a)).put("one",symbol(b))
            val needed=file.spec.bitCount*max(a.first-a.second,b.first-b.second)+file.spec.pairs[2].sum()
            radio.put("frameIntervalUs",max(needed,file.spec.interval))
        }
    }
    return doc.toString(2)
}

@Composable internal fun SpecialCommands(r:Radio){
    var command by remember {mutableStateOf<String?>(null)}
    if(r.show.commands.isEmpty())return
    Text("特殊指令 · 单帧发送")
    Row(Modifier.horizontalScroll(rememberScrollState())){
        for(name in r.show.commands.keys)OutlinedButton({command=name},enabled=r.ready){Text(name)}
    }
    command?.let{name->
        val hex=r.show.commands.getValue(name)
        AlertDialog(onDismissRequest={command=null},title={Text("发送「$name」？")},
            text={Text("${r.lightFrequency} MHz · ${powerLabel(r.gain)} dBm · ${r.show.modulation}\n$hex\n仅在获准的屏蔽环境中测试。")},
            confirmButton={TextButton({command=null;r.transmit(hex,null,false,r.show,true)}){Text("发送一次")}},
            dismissButton={TextButton({command=null}){Text("取消")}})
    }
}

@Composable private fun Summary(s:Show){
    Text("${dialText(s.hz)} MHz   ·   ${s.modulation} / ${s.kind}   ·   ${s.groups} 区")
    Text("${s.format}   ·   ${s.bitCount} 位${if(s.stop)" + 结束位" else ""}   ·   ${s.algorithms}",
        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable internal fun Protocols(r:Radio,stage:()->Unit){
    val book=r.book
    var tab by rememberSaveable{mutableIntStateOf(0)}
    var editing by rememberSaveable{mutableStateOf<String?>(null)}
    var msg by rememberSaveable{mutableStateOf("")}
    var export by remember{mutableStateOf("")}
    var delete by remember{mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    fun create(s:Show){
        val o=JSONObject(s.doc.toString()).put("name","新演唱会")
        for(k in listOf("artist","year","city"))o.remove(k)
        editing=null;r.draft=o.toString(2)
    }
    val save=rememberLauncherForActivityResult(CreateDocument("application/json")){uri->
        if(uri!=null)runCatching{
            checkNotNull(r.app.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use{it.write(export)}
        }.onSuccess{msg="配置已导出"}.onFailure{msg="导出失败 · ${it.message}"}
    }
    val import=rememberLauncherForActivityResult(OpenDocument()){uri->
        if(uri!=null)scope.launch {
            try{
                val content=withContext(Dispatchers.IO){
                    checkNotNull(r.app.contentResolver.openInputStream(uri)).bufferedReader().use{stream->
                        val buf=CharArray(65537)
                        var n=0
                        while(n<buf.size){
                            val k=stream.read(buf,n,buf.size-n)
                            if(k<0)break
                            n+=k
                        }
                        require(n in 1..65536){"配置文件为空或过大"}
                        String(buf,0,n)
                    }
                }
                editing=null;r.draft=JSONObject(content).toString(2)
            }catch(e:Exception){msg="导入失败 · ${e.message}"}
        }
    }
    if(r.draft!=null){
        fun close(){r.draft=null;editing=null}
        BackHandler{close()}
        Editor(r,editing!=null,::close){s,template->
            if(template){book.template(s);tab=1;msg="已添加模板"}
            else{
                val id=book.save(s,editing)
                r.use(id);tab=0;msg="已启用 ${s.name}"
            }
            close()
        }
        return
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom=24.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
            Text("协议库",style=MaterialTheme.typography.headlineSmall)
            TextButton({import.launch(arrayOf("*/*"))}){Text("导入 JSON")}
            FilledTonalButton({create(r.show)}){Text("＋ 新建")}
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            listOf("演唱会","协议模板","我的棒子").forEachIndexed{i,t->FilterChip(tab==i,{tab=i;msg=""},{Text(t)})}
        }
        if(msg.isNotEmpty())Text(msg,color=MaterialTheme.colorScheme.primary)
        if(tab==0){
            for((id,s) in book.events.toMap().entries.sortedBy{it.key!=book.activeId}){
                val active=id==book.activeId
                OutlinedCard(Modifier.fillMaxWidth()){
                    Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                        Text(if(active)"当前使用   ·   ${s.template}" else s.template,style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                        Text(s.name,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                        Summary(s)
                        if(id=="dongguan")Text("内置 · 1 区已实测",style=MaterialTheme.typography.bodySmall)
                        Row(Modifier.horizontalScroll(rememberScrollState())){
                            if(active)Button(stage){Text("灯控")} else Button({r.use(id);msg="已切换至 ${s.name}"}){Text("启用")}
                            TextButton({editing=if(id=="dongguan")null else id;r.draft=s.doc.toString(2)}){Text(if(id=="dongguan")"查看 / 复制" else "编辑")}
                            TextButton({export=s.doc.toString(2);save.launch(s.name.replace('/','-')+".json")}){Text("导出")}
                            TextButton({r.app.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply{
                                type="text/plain";putExtra(Intent.EXTRA_TEXT,s.doc.toString(2))
                            },"分享协议").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}){Text("分享")}
                            if(id!="dongguan"&&!active)TextButton({delete=id}){Text("删除")}
                        }
                    }
                }
            }
        }else if(tab==1){
            Text("用同一套帧格式创建不同场次。修改新场次不会影响原模板。")
            for((name,s) in book.templates){
                OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Text(name,style=MaterialTheme.typography.titleMedium)
                    Summary(s)
                    TextButton({create(s)}){Text("使用模板新建")}
                }}
            }
        }else Collection(r,stage)
    }
    delete?.let{id->
        AlertDialog(onDismissRequest={delete=null},title={Text("删除「${book.events[id]?.name}」？")},
            text={Text("已保存的录制文件仍保留协议快照。")},
            confirmButton={TextButton({runCatching{book.remove(id)}.onFailure{msg="请先移除关联的荧光棒"};delete=null}){Text("删除")}},
            dismissButton={TextButton({delete=null}){Text("取消")}})
    }
}

@Composable private fun Collection(r:Radio,stage:()->Unit){
    val book=r.book
    var zone by remember{mutableIntStateOf(1)}
    var name by remember{mutableStateOf("")}
    Text("登记到 · ${r.show.name}",style=MaterialTheme.typography.titleMedium)
    OutlinedTextField(name,{name=it.take(48)},Modifier.fillMaxWidth(),label={Text("荧光棒名称")},singleLine=true)
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        for(i in 1..r.show.groups)FilterChip(zone==i,{zone=i},{Text("$i 区")})
    }
    Button({book.addStick(name,zone);name=""},enabled=name.isNotBlank()){Text("加入收藏")}
    val owned=book.sticks.values.filter{it.event==book.activeId}.fold(0){m,v->m or (1 shl (v.zone-1))}
    if(owned!=0)OutlinedButton({r.use(book.activeId,owned);stage()}){Text("点亮已收藏分区 · 预览")}
    for((id,s) in book.sticks){
        val show=book.events[s.event]?:continue
        OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
            Text(s.name,fontWeight=FontWeight.Bold)
            Text("${show.name} · ${s.zone} 区")
            Row{
                TextButton({r.use(s.event,1 shl (s.zone-1));stage()}){Text("单区预览")}
                TextButton({book.removeStick(id)}){Text("移除")}
            }
        }}
    }
}

@Composable private fun Editor(r:Radio,editing:Boolean,close:()->Unit,save:(Show,Boolean)->Unit){
    val text=r.draft!!
    var raw by rememberSaveable{mutableStateOf(false)}
    var feedback by remember{mutableStateOf("")}
    val result=remember(text){runCatching{Show(text)}}
    val o=remember(text){runCatching{JSONObject(text)}.getOrNull()}
    val radio=o?.optJSONObject("radio")
    val enc=o?.optJSONObject("encoding")
    val lighting=o?.optJSONObject("lighting")
    fun change(obj:JSONObject,k:String,v:Any){
        obj.put(k,v);r.draft=o!!.toString(2);feedback=""
    }
    fun submit(template:Boolean){
        runCatching{save(result.getOrThrow(),template)}.onFailure{feedback=it.message?:"请检查配置"}
    }
    Column(Modifier.fillMaxSize().imePadding(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
            TextButton(close){Text("取消")}
            Text(if(editing)"编辑演唱会" else "新建演唱会",fontWeight=FontWeight.Bold)
            TextButton({raw=!raw}){Text(if(raw)"表单" else "JSON")}
        }
        if(raw||o==null||radio==null||enc==null||lighting==null){
            OutlinedTextField(text,{if(it.length<=65536)r.draft=it},Modifier.fillMaxWidth().weight(1f),
                textStyle=MaterialTheme.typography.bodySmall.copy(fontFamily=FontFamily.Monospace),label={Text("协议 JSON")})
        }else Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(o.optString("template")=="脉冲候选")Text("仅估计了脉宽。帧格式、颜色及校验来自原模板，需要核对。")
            @Composable fun field(obj:JSONObject,k:String,label:String,number:Boolean=false){
                OutlinedTextField(obj.optString(k,""),{s->
                    if(s.length<=80)change(obj,k,if(number)s.toIntOrNull()?:s else s)
                },Modifier.fillMaxWidth(),label={Text(label)},singleLine=true)
            }
            field(o,"name","场次名称")
            field(o,"template","模板名称")
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Box(Modifier.weight(1f)){field(o,"artist","艺人")}
                Box(Modifier.weight(1f)){field(o,"city","城市")}
                Box(Modifier.weight(1f)){field(o,"year","年份",true)}
            }
            field(radio,"frequency","中心频率 Hz",true)
            @Composable fun pick(obj:JSONObject,k:String,options:List<String>){
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    for(x in options)FilterChip(obj.optString(k)==x,{
                        if(k=="modulation" && x in listOf("2-FSK","GFSK"))radio.put("rate",9600)
                        if(k=="type"){
                            enc.put("periodNs",0)
                            val fixed=x in listOf("Manchester","NRZ")
                            enc.put("zero",JSONArray(if(fixed)listOf(150,150) else listOf(140,281)))
                            enc.put("one",JSONArray(when{x=="PPM"->listOf(140,560);fixed->listOf(150,150);else->listOf(280,141)}))
                        }
                        change(obj,k,x)
                    },{Text(x)})
                }
            }
            pick(radio,"modulation",listOf("OOK","ASK","2-FSK","GFSK"))
            field(radio,"rate","空口速率 9600 或 38400",true)
            field(lighting,"groups","分区数量 1–16",true)
            pick(lighting,"colorFormat",formats)
            field(lighting,"brightness","初始亮度 0–15",true)
            pick(enc,"type",codecs)
            pick(enc,"bitOrder",listOf("MSB","LSB"))
            for((k,title) in listOf("zero" to "0","one" to "1","stop" to "结束")){
                val a=enc.optJSONArray(k)?:JSONArray(listOf(0,0))
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    for(i in 0..1)OutlinedTextField(a.optString(i,""),{s->
                        if(s.length<=6){a.put(i,s.toIntOrNull()?:s);if(k!="stop")enc.put("periodNs",0);change(enc,k,a)}
                    },Modifier.weight(1f),singleLine=true,label={Text("$title · 第 ${i+1} 段 μs")})
                }
            }
            field(enc,"periodNs","固定位周期 ns · 0 按两段求和",true)
            field(radio,"frameIntervalUs","帧间隔 μs",true)
            field(radio,"repeat","重复帧数 · 0 持续",true)
            Text("帧结构",style=MaterialTheme.typography.titleMedium)
            val fields=o.optJSONArray("frame")
            if(fields!=null)for(i in 0 until fields.length()){
                val f=fields.optJSONObject(i)?:continue
                when(f.optString("type")){
                    "checksum"->pick(f,"algorithm",listOf("XOR8","SUM8","CRC8","CRC16","NONE"))
                    "constant","address","preamble","sync"->field(f,"hex","字段 ${i+1} · ${f.optString("type")} (HEX)")
                    else->Text("字段 ${i+1} · ${f.optString("type")}")
                }
            }
            Text("在 JSON 中调整字段顺序、校验范围、调色板和特殊指令。")
        }
        val s=result.getOrNull()
        val detail=result.exceptionOrNull()?.message.orEmpty()
        if(s!=null)Summary(s) else {
            Text(detail.take(130).ifBlank{"配置不完整"},color=MaterialTheme.colorScheme.error)
            if(radio!=null && detail.startsWith("帧间隔至少")){
                val min=detail.substringAfter("至少 ").substringBefore(" ").toIntOrNull()
                if(min!=null && min<200000) TextButton({change(radio,"frameIntervalUs",min+500)}){Text("自动调整帧间隔")}
            }
        }
        if(feedback.isNotEmpty())Text(feedback,color=MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            OutlinedButton({submit(true)},enabled=s!=null){Text("另存为模板")}
            Button({submit(false)},enabled=s!=null){Text("保存并启用")}
        }
    }
}
