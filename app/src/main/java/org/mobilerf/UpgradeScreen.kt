package org.mobilerf

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.view.WindowManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.*
import java.net.URL
import javax.net.ssl.HttpsURLConnection

@Composable internal fun UpgradeScreen(r:Radio){
    val u=r.ota
    val scope=rememberCoroutineScope()
    val prefs=remember{r.app.getSharedPreferences("updates",0)}
    var url by remember{mutableStateOf(prefs.getString("url","").orEmpty())}
    var loading by remember{mutableStateOf(false)}
    var online by remember{mutableStateOf(false)}
    var confirm by remember{mutableStateOf(false)}
    fun load(read:()->Firmware){
        if(loading||u.active)return
        val board=r.chosen
        loading=true;u.image=null;u.message="正在读取固件…"
        scope.launch {
            try{
                val f=withContext(Dispatchers.IO){read()}
                if(!r.ready || r.chosen!=board)return@launch
                u.message=if(f.newerThan(u.running))"可升级，写入后由设备验证签名" else "无需升级或版本较旧"
                u.image=f
            }catch(e:Exception){u.message=e.message?:"固件读取失败"}
            finally{loading=false}
        }
    }
    val file=rememberLauncherForActivityResult(OpenDocument()){uri->
        if(uri!=null)load {checkNotNull(r.app.contentResolver.openInputStream(uri)).use(Firmware::read)}
    }
    Dialog(onDismissRequest={if(!u.active)u.open=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
        val window=(LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(u.active){
            if(u.active)window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose{window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
        }
        Surface(Modifier.fillMaxWidth().padding(14.dp),shape=MaterialTheme.shapes.extraLarge){
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text("固件升级",style=MaterialTheme.typography.headlineSmall)
                Text("ESP32-C3 · CC1101   /   "+(r.title?:"已断开"))
                Text(if(u.running.isBlank())if(r.ready)"旧版需先用 USB 初始化 OTA" else "请重新连接设备"
                    else "当前 ${u.running}   ·   分区 ${if(u.slot==0)"A" else "B"}",color=MaterialTheme.colorScheme.primary)
                if(!u.active && r.ready && u.running.isNotEmpty()){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        Text("连接时自动检查",Modifier.weight(1f))
                        Switch(r.autoCheck,{r.setAutoChecking(it)},enabled=!loading && !r.checking)
                    }
                    if(r.checkResult.isNotEmpty())Text(r.checkResult)
                    OutlinedButton({r.checkFirmware()},Modifier.fillMaxWidth(),enabled=!loading && !r.checking){
                        Text("检查固件更新")
                    }
                    r.release?.let{release->
                        Button({load{release.download()}},Modifier.fillMaxWidth(),enabled=!loading){
                            Text("下载 ${release.version} · ${(release.gzipSize+1023)/1024} KiB")
                        }
                    }
                    HorizontalDivider()
                    Button({load{r.app.assets.open("mobilerf.bin").use(Firmware::read)}},Modifier.fillMaxWidth(),enabled=!loading){Text("检查随 App 提供的固件")}
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        OutlinedButton({file.launch(arrayOf("*/*"))},enabled=!loading){Text("本地 .bin")}
                        OutlinedButton({online=!online},enabled=!loading){Text("自定义直链")}
                    }
                    if(online){
                        OutlinedTextField(url,{url=it.trim()},Modifier.fillMaxWidth(),singleLine=true,label={Text("HTTPS 固件直链")})
                        TextButton({
                            val link=url
                            load{
                                val c=URL(link).openConnection() as? HttpsURLConnection ?: error("仅支持 HTTPS")
                                try{
                                    c.connectTimeout=10000;c.readTimeout=15000;c.instanceFollowRedirects=false
                                    check(c.responseCode==200){"HTTP ${c.responseCode}，请使用直链"}
                                    c.inputStream.use(Firmware::read).also{prefs.edit().putString("url",link).apply()}
                                }finally{c.disconnect()}
                            }
                        },enabled=!loading && url.startsWith("https://")){Text("下载并比较版本")}
                    }
                }
                u.image?.let{f->
                    HorizontalDivider()
                    Text("目标 ${f.version}   ·   ${f.bytes.size/1024} KiB")
                    Text("SHA-256  "+f.digest.hex(),style=MaterialTheme.typography.labelSmall)
                    if(u.active){
                        val fraction=u.offset.toFloat()/f.bytes.size
                        LinearProgressIndicator(progress={fraction},modifier=Modifier.fillMaxWidth())
                        Text("%.1f%%   ·   %.1f KiB/s".format(fraction*100,u.speed))
                    }
                }
                Text(u.message,color=MaterialTheme.colorScheme.primary)
                if(u.active){
                    Text("保持板子供电，手机靠近设备。每 64 KiB 保存一次进度。")
                    if(!u.verifying)OutlinedButton({r.disconnect("已暂停，重连后可续传")}){Text("暂停并断开")}
                }else{
                    if(u.image?.newerThan(u.running)==true && r.ready)
                        Button({confirm=true},Modifier.fillMaxWidth()){Text("升级 / 续传")}
                    TextButton({u.open=false}){Text("关闭")}
                }
            }
        }
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("升级至 ${u.image?.version}？")},
        text={Text("升级期间暂停射频功能，保持供电。验签成功后设备将自动重启。")},
        confirmButton={TextButton({confirm=false;r.upgrade()}){Text("开始升级")}},
        dismissButton={TextButton({confirm=false}){Text("取消")}})
}
