package org.mobilerf

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock.elapsedRealtime
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import kotlinx.coroutines.*
import kotlin.math.roundToInt

@Composable
private fun Scale(label:String,value:Int,low:Int,high:Int,step:Int=1,change:(Int)->Unit) {
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text("$label  $value",Modifier.width(110.dp),style=MaterialTheme.typography.labelLarge)
        Slider(value.toFloat(),{change((it/step).roundToInt()*step)},Modifier.weight(1f),
            valueRange=low.toFloat()..high.toFloat())
    }
}

@Composable
private fun Swatch(n:Int,selected:Boolean=false,onTap:()->Unit) {
    val ring=if(selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Box(Modifier.size(42.dp).clickable(onClick=onTap).padding(2.dp)
        .border(if(selected) 3.dp else 1.dp,ring,CircleShape).padding(5.dp)
        .background(Color(0xff000000.toInt() or n),CircleShape))
}

@Composable
private fun StageMonitor(spec:Show,s:Stage,out:StageOutput,restart:Int,selected:Int,select:(Int)->Unit) {
    var values by remember { mutableStateOf(s.colors(0)) }
    var previous by remember{mutableStateOf(emptyList<Int>())}
    val current by rememberUpdatedState(s)
    LaunchedEffect(restart) {
        val start=elapsedRealtime()
        while(isActive) {
            val now=elapsedRealtime()
            val next=current.colors(now-start,out.pulse)
            if(next!=previous || out.packet==null) {
                previous=next
                val packet=spec.encode(next)
                values=spec.decode(packet)?:next
                out.packet=packet
            }
            out.updated=now
            delay(24)
        }
    }
    Surface(color=Color(0xff101320),contentColor=Color.White,shape=MaterialTheme.shapes.large) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(10.dp)) {
            val cols=(values.size+1)/2
            val gap=6.dp
            val width=((maxWidth+gap)/cols-gap).coerceAtLeast(98.dp)
            Column(verticalArrangement=Arrangement.spacedBy(gap)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    Text("点选分区编辑",style=MaterialTheme.typography.labelMedium)
                    Text(if(out.playing)"现场输出" else "屏幕预览",style=MaterialTheme.typography.labelMedium)
                }
                Column(Modifier.horizontalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(gap)) {
                    values.chunked(cols).forEachIndexed { row,cells ->
                        Row(horizontalArrangement=Arrangement.spacedBy(gap)) {
                            cells.forEachIndexed { col,v ->
                                val i=row*cols+col
                                val track=s.tracks[i]
                                val active=i==selected
                                val shape=MaterialTheme.shapes.medium
                                val accent=if(active) Color.White else Color(0xff434859)
                                Column(Modifier.width(width).border(if(active)2.dp else 1.dp,accent,shape)
                                    .clickable { select(i) }.padding(6.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                                    Box(Modifier.fillMaxWidth().height(28.dp)
                                        .background(Color(0xff000000.toInt() or v),MaterialTheme.shapes.small))
                                    Text("${i+1} 区 · ${if(track.enabled)track.effect.title else "关闭"}",
                                        fontWeight=if(active) FontWeight.Bold else FontWeight.Normal,
                                        style=MaterialTheme.typography.labelMedium,color=if(track.enabled)Color.White else Color.LightGray)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun StageDesk(r:Radio,out:StageOutput) {
    val prefs=remember { r.app.getSharedPreferences("stage",0) }
    val spec=r.show
    val program="program:"+r.book.activeId
    val legacy=if(r.book.activeId=="dongguan")prefs.getString("program","") else ""
    var stage by remember {
        val saved=decodeStage(prefs.getString(program,legacy).orEmpty(),spec)
        mutableStateOf(if(r.selectedZones!=0)saved.select(r.selectedZones) else saved)
    }
    LaunchedEffect(Unit){ r.selectedZones=0 }
    var selected by remember { mutableIntStateOf(stage.tracks.indexOfFirst { it.enabled }.coerceAtLeast(0)) }
    val s=stage.tracks[selected]
    fun change(track:Track){ stage=stage.update(selected,track) }
    var restart by remember { mutableIntStateOf(0) }
    var edit by remember { mutableIntStateOf(0) }
    var custom by remember { mutableStateOf(false) }
    var copyAll by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }

    val view=LocalView.current
    val owner=view.findViewTreeLifecycleOwner()!!
    var resumed by remember { mutableStateOf(owner.lifecycle.currentState==Lifecycle.State.RESUMED) }
    DisposableEffect(view) {
        val old=view.keepScreenOn
        val observer=LifecycleEventObserver { _,_->resumed=owner.lifecycle.currentState==Lifecycle.State.RESUMED }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            view.keepScreenOn=old
            out.packet=null
            if(out.playing) r.stop()
        }
    }
    SideEffect { view.keepScreenOn=out.playing;out.sensitivity=stage.sensitivity;out.decay=stage.decay }
    LaunchedEffect(stage) { prefs.edit().putString(program,stage.encode()).apply() }
    var allowed by remember { mutableStateOf(false) }
    val request=rememberLauncherForActivityResult(RequestPermission()) { allowed=it
        if(!it) out.audioStatus="未授权，无法跟随手机音乐"
    }
    LaunchedEffect(stage.music,resumed,allowed) {
        if(stage.music && resumed && allowed) out.listen()
    }
    val hz=runCatching { dialHz(r.lightFrequency) }.getOrDefault(0)
    val gain=r.gain
    val scoring=s.effect==Effect.SCORE
    val cue=s.score[edit]
    fun replaceCue(c:Cue) { change(s.copy(score=s.score.toMutableList().apply { set(edit,c) })) }
    val paint=if(scoring)cue.color else s.paint
    fun setColor(color:Int) {
        if(scoring) replaceCue(cue.copy(color=color)) else change(s.copy(paint=color))
    }
    val scroll=rememberScrollState()
    val scope=rememberCoroutineScope()
    fun select(i:Int) {
        selected=i
        edit=0
        scope.launch { scroll.scrollTo(0) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val pinned=maxHeight>=360.dp
        Column {
            if(pinned) StageMonitor(spec,stage,out,restart,selected,::select)
            Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(bottom=24.dp),
                verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if(!pinned) StageMonitor(spec,stage,out,restart,selected,::select)
                if(!r.busy) Button({confirm=true},Modifier.fillMaxWidth(),
                    enabled=r.ready && hz in 387000000L..464000000L && (!stage.music || allowed)) {
                    Text("发送至 CC1101 · ${dialText(hz)} MHz")
                }
                if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text(if(spec.repeats==0)"启动连续灯控？" else "发送 ${spec.repeats} 帧？")},
                    text={Text("${dialText(hz)} MHz · ${powerLabel(gain)} dBm\n${spec.name} · ${spec.modulation} / ${spec.kind}\n确认后立即发射。修改灯效会立即生效。关闭区发送黑色，可能熄灭对应荧光棒。请仅在获准的屏蔽环境使用。切到后台会停止发射。")},
                    confirmButton={TextButton({confirm=false;if(resumed) r.playStage(out)}){Text("开始发送")}},
                    dismissButton={TextButton({confirm=false}){Text("取消")}})
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("${selected+1} 区",style=MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.width(8.dp))
                    Switch(s.enabled,{change(s.copy(enabled=it))})
                    Spacer(Modifier.weight(1f))
                    TextButton({stage=stage.select(if(stage.tracks.all{it.enabled})1 shl selected else (1 shl spec.groups)-1)},
                        enabled=spec.groups>1){Text(if(stage.tracks.all{it.enabled})"只开本区" else "全开")}
                    TextButton({copyAll=true},enabled=spec.groups>1){Text("复制到全场")}
                }
                if(copyAll) AlertDialog(onDismissRequest={copyAll=false},title={Text("复制到全场？")},
                    text={Text("用 ${selected+1} 区的灯效、颜色、亮度、速度和编排覆盖其他区。各区开关保持不变。")},
                    confirmButton={TextButton({stage=stage.copy(tracks=stage.tracks.map { s.copy(enabled=it.enabled) });copyAll=false}){Text("复制")}},
                    dismissButton={TextButton({copyAll=false}){Text("取消")}})
                for(row in Effect.entries.chunked(3)) Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    for(e in row) FilterChip(s.effect==e,{change(s.copy(effect=e,enabled=true))},{Text(e.title)},Modifier.weight(1f))
                }
                if(s.effect==Effect.MUSIC || (stage.music && !allowed)) {
                    Text("音乐区共用节奏检测。先在播放器开始播放，再回到灯控。只分析系统混音，不录音。")
                    if(!allowed) OutlinedButton({
                        if(r.app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) allowed=true
                        else request.launch(Manifest.permission.RECORD_AUDIO)
                    }) { Text("启用音乐跟随") }
                    Text(out.audioStatus,style=MaterialTheme.typography.bodySmall)
                    Scale("灵敏度",stage.sensitivity,1,10){stage=stage.copy(sensitivity=it)}
                    Scale("余辉 ms",stage.decay,100,800,20){stage=stage.copy(decay=it)}
                }
                if(s.effect in listOf(Effect.CHASE,Effect.WAVE,Effect.RAINBOW,Effect.PAIRS)) {
                    Text("选择相同灯效的开启区联动，建议保持相同速度和方向。",style=MaterialTheme.typography.bodySmall)
                    if(s.effect!=Effect.PAIRS) FilterChip(s.reverse,{change(s.copy(reverse=!s.reverse))},{Text("反向")})
                }
                if(scoring) {
                    Text("循环编排 · 共 ${s.score.sumOf { it.beats }} 拍",style=MaterialTheme.typography.titleMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        s.score.forEachIndexed { i,c ->
                            FilterChip(i==edit,{edit=i},{Text("${i+1} · ${c.beats} 拍")})
                        }
                    }
                    Text("第 ${edit+1} 步 · 仅编辑 ${selected+1} 区")
                }
                if(s.effect!=Effect.RAINBOW) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("颜色",style=MaterialTheme.typography.titleMedium)
                        TextButton({custom=true}) { Text("自定义 #${colorText(paint)}") }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        for(n in listOf(0xf00,0xf80,0xff0,0x0f0,0x0ef,0x00f,0x83f,0xf18,0xfff,0).map(::expand444))
                            Swatch(n,paint==n) { setColor(n) }
                    }
                }
                if(custom) AlertDialog(onDismissRequest={custom=false},title={Text("自定义 RGB · ${spec.format}")},
                    text={Column {
                        Box(Modifier.fillMaxWidth().height(60.dp).background(Color(0xff000000.toInt() or paint)))
                        for(k in 0..2) {
                            val shift=(2-k)*8
                            Scale(listOf("红","绿","蓝")[k],(paint shr shift) and 255,0,255) {
                                setColor((paint and (255 shl shift).inv()) or (it shl shift))
                            }
                        }
                    }},confirmButton={TextButton({custom=false}){Text("完成")}})
                if(scoring) {
                    Scale("持续拍数",cue.beats,1,32){replaceCue(cue.copy(beats=it))}
                    FilterChip(cue.fade,{replaceCue(cue.copy(fade=!cue.fade))},{Text("渐变到下一步")})
                    Row {
                        TextButton({change(s.copy(score=s.score.toMutableList().apply {add(edit+1,cue)}));edit++}){Text("插入副本")}
                        TextButton({val old=edit;edit=maxOf(0,edit-1);change(s.copy(score=s.score.filterIndexed{i,_->i!=old}))},
                            enabled=s.score.size>1){Text("删除")}
                        TextButton({restart++}){Text("全场重播")}
                    }
                    Row {
                        fun move(to:Int) {
                            change(s.copy(score=s.score.toMutableList().apply { add(to,removeAt(edit)) }))
                            edit=to
                        }
                        TextButton({move(edit-1)},enabled=edit>0){Text("前移")}
                        TextButton({move(edit+1)},enabled=edit<s.score.lastIndex){Text("后移")}
                    }
                    Text("编排自动保存在本机。各区共用播放时钟。",style=MaterialTheme.typography.bodySmall)
                }
                Scale("本区亮度",s.level,0,15){change(s.copy(level=it))}
                if(s.effect !in listOf(Effect.HOLD,Effect.MUSIC))
                    Scale("每分钟拍数",s.bpm,30,180){change(s.copy(bpm=it))}
                if(!r.busy){TxSettings(r);SpecialCommands(r)}
            }
        }
    }
}
