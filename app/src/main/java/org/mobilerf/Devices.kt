package org.mobilerf

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal data class Board(val address:String,val signal:Int?,val bonded:Boolean,val seen:Long=0){
    val name get()="MobileRF-"+address.replace(":","").takeLast(4)
}
internal fun rank(boards:List<Board>,last:String?,chosen:String?)=boards.sortedWith(
    compareByDescending<Board>{it.address==chosen}.thenByDescending{it.address==last}
        .thenByDescending{it.signal?:-150}.thenBy{it.address})

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun Devices(r:Radio){
    var edit by remember{mutableStateOf<Board?>(null)}
    var ask by remember{mutableStateOf<Board?>(null)}
    ModalBottomSheet(onDismissRequest={r.hideDevices()},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.padding(horizontal=20.dp).padding(bottom=24.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("我的设备",Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall)
                if(r.ready||r.connecting)TextButton({r.disconnect()}){Text(if(r.ready)"断开" else "取消连接")}
                else TextButton({if(r.scanning)r.stopScan() else r.scanNow()}){Text(if(r.scanning)"停止搜索" else "重新搜索")}
            }
            Text(r.status,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.primary)
            if(r.ready)OutlinedButton({r.hideDevices();r.ota.open=true},Modifier.fillMaxWidth()){
                Text("固件升级 · "+r.ota.running.ifEmpty{"需 USB 初始化"})
            }
            if(r.scanning||r.connecting)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(r.boards.isEmpty())Text("请给板子供电并放在手机附近。仅列出 MobileRF 设备。")
            LazyColumn(Modifier.weight(1f,false),verticalArrangement=Arrangement.spacedBy(8.dp)){
                items(rank(r.boards.values.toList(),r.last,r.chosen),key={it.address}){d->
                    val alias=r.aliases[d.address].orEmpty()
                    val selected=d.address==r.chosen
                    val label=when{
                        selected && r.ready->"已连接"
                        selected && r.connecting->"连接中"
                        d.signal==null->"未发现"
                        d.bonded->"已配对"
                        else->"未配对"
                    }
                    OutlinedCard(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                            Text(alias.ifEmpty{d.name},style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                            if(alias.isNotEmpty())Text(d.name,style=MaterialTheme.typography.labelMedium)
                            Text(d.address,style=MaterialTheme.typography.bodySmall)
                            Text(listOfNotNull(label,if(d.address==r.last)"上次连接" else null,d.signal?.let{"$it dBm"}).joinToString(" · "),
                                color=MaterialTheme.colorScheme.primary)
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                                TextButton({edit=d}){Text("备注")}
                                if(!r.ready&&!r.connecting)Button({if(d.bonded)r.select(d) else ask=d},enabled=d.signal!=null){
                                    Text(if(d.bonded)"连接" else "绑定并连接")
                                }
                            }
                        }
                    }
                }
            }
            Text("首次配对请核对数字，在手机确认后短按 BOOT。固件 0.4.3 起可绑定 5 台手机，第 6 台会替换最早绑定的一台。切换前先断开当前手机。被替换的手机需先在系统中忽略设备再配对。无连接时长按 BOOT 8 秒会清除全部绑定。",style=MaterialTheme.typography.bodySmall)
        }
    }
    edit?.let{d->
        var name by remember(d.address){mutableStateOf(r.aliases[d.address].orEmpty())}
        AlertDialog(onDismissRequest={edit=null},title={Text("设备备注")},text={
            OutlinedTextField(name,{name=it.take(32)},label={Text(d.name)},singleLine=true,supportingText={Text("仅保存在本机，留空恢复默认名称")})
        },confirmButton={TextButton({r.rename(d.address,name);edit=null}){Text("保存")}},dismissButton={TextButton({edit=null}){Text("取消")}})
    }
    ask?.let{d->
        AlertDialog(onDismissRequest={ask=null},title={Text("绑定 ${d.name}？")},
            text={Text("${d.address}\n请核对板子。系统弹窗确认后，30 秒内短按板上的 BOOT 完成首次绑定。")},
            confirmButton={TextButton({ask=null;r.select(d)}){Text("开始配对")}},
            dismissButton={TextButton({ask=null}){Text("取消")}})
    }
}
