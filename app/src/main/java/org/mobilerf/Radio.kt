@file:Suppress("DEPRECATION","MissingPermission")
package org.mobilerf

import android.Manifest
import android.app.Application
import android.bluetooth.*
import android.bluetooth.le.*
import android.os.*
import android.os.SystemClock.elapsedRealtime
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal val profiles=listOf("OOK 9.6","OOK 38.4","2-FSK","GFSK")
internal fun dialHz(value:String)=value.toBigDecimal().movePointRight(3).intValueExact()*1000L
internal fun dialText(hz:Long)=(hz/1e6).toString()
internal val permissions=if(Build.VERSION.SDK_INT>=31) arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
private val svc=UUID.fromString("0f13a000-5eee-483c-bf29-73436b9ac29d")
private val chr=UUID.fromString("0f13a001-5eee-483c-bf29-73436b9ac29d")
private val cccd=UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
internal fun receiveBand(hz:Long)=hz%1000L==0L &&
        (hz in 300000000L..348000000L || hz in 387000000L..464000000L || hz in 779000000L..928000000L)

internal fun rxCommand(hz:Long,profile:Int,gate:Int):ByteArray {
    require(receiveBand(hz) && profile in 0..3){
        "接收范围 300–348、387–464、779–928 MHz，步进 1 kHz"
    }
    return ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
        .put(82).putInt((hz/1000).toInt()).put(profile.toByte()).put(gate.toByte()).array()
}

internal class Radio(val app:Application):AndroidViewModel(app) {
    val ota=Upgrade()
    private val updatePrefs=app.getSharedPreferences("updates",0)
    var autoCheck by mutableStateOf(updatePrefs.getBoolean("autoCheck",true))
        private set
    var checking by mutableStateOf(false)
        private set
    var checkResult by mutableStateOf("")
        private set
    var release by mutableStateOf<FirmwareRelease?>(null)
        private set
    private var checkJob:Job?=null
    fun setAutoChecking(enabled:Boolean){
        autoCheck=enabled
        updatePrefs.edit().putBoolean("autoCheck",enabled).apply()
        if(enabled)checkFirmware()
    }
    private fun resetCheck(){
        checkJob?.cancel()
        checking=false;release=null;checkResult=""
    }
    fun checkFirmware(){
        val version=ota.running
        if(!ready || checking || ota.active || runCatching{versionCodeOf(version)}.isFailure)return
        val current=session
        checking=true;checkResult="正在检查固件…";release=null
        checkJob=viewModelScope.launch {
            try{
                val remote=withContext(Dispatchers.IO){FirmwareRelease.latest()}
                if(session!=current || ota.running!=version)return@launch
                if(remote.newerThan(version)){
                    release=remote
                    checkResult="发现新固件 ${remote.version}"
                }else checkResult="已是最新版本（线上 ${remote.version}）"
            }catch(e:CancellationException){throw e}
            catch(e:Exception){checkResult="检查失败，请检查网络后重试"}
            finally{if(isActive && current==session)checking=false}
        }
    }
    fun upgrade(){
        if(!ready||busy||pending||ota.active||ota.board!=chosen||mtu<40||ota.image?.newerThan(ota.running)!=true){
            ota.message="请检查连接、固件版本和蓝牙 MTU 后重试";return
        }
        ota.start()
        busy=true;status="正在升级固件"
        pump()
    }
    private fun pump(){
        if(!pending && ota.active)ota.next(mtu)?.let{write(it)}
    }
    val book=Book(app)
    val show get()=book.active
    private var sending=show
    private var mtu=23
    private var counter=0
    val out=StageOutput()
    var selectedZones by mutableIntStateOf(0)
    var sourceUri:android.net.Uri?=null
    var draft by mutableStateOf<String?>(null)
    fun use(id:String,mask:Int=0){
        if(busy)return
        guide=null;guideReady=false;waitLights=false
        book.use(id)
        lightFrequency=dialText(show.hz);profile=show.profile
        file=null;sourceUri=null;view=CaptureView();saved=""
        selectedZones=mask
    }
    var guided by mutableStateOf(true)
    var searching by mutableStateOf(false)
    var searchError by mutableStateOf("")
    val scanSupported get()=runCatching{versionCodeOf(ota.running)>=601}.getOrDefault(false)
    var lightState="unsure"
    var guideReady by mutableStateOf(false)
    var waitLights by mutableStateOf(false)
    var guide by mutableStateOf<Guide?>(null)
    var lightFrequency by mutableStateOf(dialText(show.hz))
    var gain by mutableIntStateOf(txPowers.first())
    val expandedPower get()=extendedPower(ota.running)
    var profile by mutableIntStateOf(show.profile)
    var gate by mutableIntStateOf(-92)
    var ready by mutableStateOf(false)
    var connecting by mutableStateOf(false)
    var status by mutableStateOf("未连接")
    var mode by mutableIntStateOf(0)
    var busy by mutableStateOf(false)
    var dbm by mutableIntStateOf(-127)
    var overflow by mutableLongStateOf(0)
    var view by mutableStateOf(CaptureView())
    var saved by mutableStateOf("")
    var file by mutableStateOf<Recording?>(null,referentialEqualityPolicy())
    var replayHex by mutableStateOf("")
    var reading by mutableStateOf(false)
    var archiveRevision by mutableIntStateOf(0)
    private val adapter get()=app.getSystemService(BluetoothManager::class.java)?.adapter
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private var gatt:BluetoothGatt?=null
    private var channel:BluetoothGattCharacteristic?=null
    private var capture:Capture?=null
    private var pending=false
    var ending by mutableStateOf(false)
        private set
    private var sent=0L
    private var seen=0L
    private var sentHex=""
    private var startAt=0L
    private var replay:List<Mark>?=null
    private var index=0
    private var loop=false
    private var protocol=0
    private var requested=0L
    private val backlog=AtomicInteger()
    private var session=0
    private fun fail(s:String){status=s}
    fun disconnect(reason:String="已断开"){
        resetCheck()
        ota.disconnected()
        ota.image=null
        gain=txPowers.first()
        session++
        mtu=23
        stopScan();chosen=null
        val old=gatt;gatt=null;channel=null
        runCatching{old?.disconnect();old?.close()}
        connecting=false;ready=false;pending=false
        finish(reason)
    }
    private fun finish(s:String){
        searching=false
        val session=guide
        val dropped=overflow>0
        capture?.let{c->worker.execute{
            val error=runCatching{c.close()}.exceptionOrNull()
            val snapshot=c.decoder.view()
            main.post{
                if(capture==null)view=snapshot
                archiveRevision++
                if(error!=null)fail("文件写入失败")
                if(session!=null && session.uri==c.uri){
                    session.lost=dropped
                    session.failed=error!=null || c.writeFailed
                    if(!session.failed)session.result=snapshot
                }
            }
        }}
        capture=null
        busy=false;ending=false;mode=0;out.playing=false;replay=null
        status=s
    }
    private val prefs=app.getSharedPreferences("boards",0)
    val aliases=mutableStateMapOf<String,String>().apply{
        prefs.all.forEach{(k,v)->if(k.startsWith("alias."))put(k.removePrefix("alias."),v.toString())}
    }
    var last by mutableStateOf(prefs.getString("last",null))
    var chosen by mutableStateOf<String?>(null)
    var showing by mutableStateOf(false)
    var scanning by mutableStateOf(false)
    val boards=mutableStateMapOf<String,Board>()
    val title get()=chosen?.let{aliases[it]?:boards[it]?.name}
    private var scan:ScanCallback?=null
    fun rename(address:String,value:String){
        val label=value.trim()
        if(label.isEmpty())aliases.remove(address) else aliases[address]=label
        prefs.edit().putString("alias.$address",label.ifEmpty{null}).apply()
    }
    fun hideDevices(){ showing=false;stopScan() }
    fun stopScan(){
        val old=scan?:return
        scan=null;scanning=false
        runCatching{adapter?.bluetoothLeScanner?.stopScan(old)}
        if(!connecting&&!ready)status=if(boards.values.none{it.signal!=null})"未发现设备" else "请选择设备"
    }
    fun scanNow(){
        showing=true
        if(ready||connecting||busy||scanning)return
        val scanner=runCatching{adapter?.bluetoothLeScanner}.getOrNull() ?: return fail("请先打开蓝牙")
        boards.clear()
        last?.let{addr->
            val bonded=runCatching{adapter?.getRemoteDevice(addr)?.bondState==BluetoothDevice.BOND_BONDED}.getOrDefault(false)
            boards[addr]=Board(addr,null,bonded)
        }
        scanning=true;status="正在搜索 MobileRF…"
        val cb=object:ScanCallback(){
            override fun onScanFailed(code:Int){main.post{if(scan===this){stopScan();status="搜索失败 $code"}}}
            override fun onScanResult(type:Int,result:ScanResult){
                main.post{
                    if(scan!==this)return@post
                    val a=result.device.address
                    val bonded=runCatching{result.device.bondState==BluetoothDevice.BOND_BONDED}.getOrDefault(false)
                    boards[a]=Board(a,result.rssi,bonded,elapsedRealtime())
                }
            }
        }
        scan=cb
        runCatching {
            scanner.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(svc)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),cb)
        }.onFailure{stopScan();status="请允许附近设备权限"}
        main.postDelayed({if(scan===cb)stopScan()},18000)
    }
    fun select(d:Board){
        if(ready||connecting||busy||d.signal==null)return
        stopScan()
        val device=adapter?.getRemoteDevice(d.address)?:return
        chosen=d.address
        connecting=true
        val id=++session
        fun open(){
            status="正在连接 ${d.name}…"
            boards[d.address]=d.copy(bonded=true)
            runCatching{gatt=device.connectGatt(app,false,callback,BluetoothDevice.TRANSPORT_LE)}
                .onFailure{disconnect("蓝牙连接失败")}
            main.postDelayed({if(id==session && connecting)disconnect("验证超时，请检查绑定")},15000)
        }
        runCatching{
            if(device.bondState==BluetoothDevice.BOND_BONDED)open()
            else {
                status="确认手机配对后短按 BOOT"
                if(device.bondState!=BluetoothDevice.BOND_BONDING)check(device.createBond())
                val start=elapsedRealtime()
                val poll=object:Runnable{
                    override fun run(){
                        if(id!=session||!connecting)return
                        val state=runCatching{device.bondState}.getOrDefault(BluetoothDevice.BOND_NONE)
                        when{
                            state==BluetoothDevice.BOND_BONDED->open()
                            elapsedRealtime()-start>40000 || (state==BluetoothDevice.BOND_NONE && elapsedRealtime()-start>1600)->
                                disconnect("绑定失败，检查板端确认或已有绑定")
                            else->main.postDelayed(this,250)
                        }
                    }
                }
                main.postDelayed(poll,250)
            }
        }.onFailure{disconnect("无法启动配对")}
    }
    private fun event(g:BluetoothGatt,f:()->Unit){ main.post{
        if(g===gatt) runCatching{f()}.onFailure{disconnect("蓝牙异常 · ${it.message}")} } }
    private val callback=object:BluetoothGattCallback(){
        override fun onConnectionStateChange(g:BluetoothGatt,s:Int,state:Int)=event(g){
            if(s!=0||state==BluetoothProfile.STATE_DISCONNECTED)disconnect("设备已断开 · $s")
            else if(state==BluetoothProfile.STATE_CONNECTED){
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                if(!g.requestMtu(247))g.discoverServices()
                else main.postDelayed({if(g===gatt && channel==null)g.discoverServices()},2200)
            }
        }
        override fun onMtuChanged(g:BluetoothGatt,m:Int,s:Int)=event(g){if(s==0)mtu=m;if(channel==null)g.discoverServices()}
        override fun onServicesDiscovered(g:BluetoothGatt,s:Int)=event(g){
            val c=checkNotNull(g.getService(svc)?.getCharacteristic(chr))
            channel=c
            check(g.setCharacteristicNotification(c,true))
            val desc=checkNotNull(c.getDescriptor(cccd))
            desc.value=BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            check(g.writeDescriptor(desc))
        }
        override fun onDescriptorWrite(g:BluetoothGatt,d:BluetoothGattDescriptor,s:Int)=event(g){
            check(s==0);seen=elapsedRealtime();if(!ready)status="正在验证绑定…"
            write(byteArrayOf(63))
        }
        override fun onReadRemoteRssi(g:BluetoothGatt,rssi:Int,s:Int)=event(g){
            if(s==0)boards[g.device.address]?.let{boards[it.address]=it.copy(signal=rssi,seen=elapsedRealtime())}
        }
        override fun onCharacteristicWrite(g:BluetoothGatt,c:BluetoothGattCharacteristic,s:Int)=event(g){
            pending=false
            if(s!=0)disconnect("命令写入失败 · $s") else if(ending && !stopSent)sendStop() else pump()
        }
        override fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic){
            val p=c.value.clone();event(g){receive(p)}
        }
        override fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic,p:ByteArray)=event(g){receive(p)}
    }
    private fun write(data:ByteArray){
        val c=channel ?:return
        if(pending)return
        c.writeType=BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        c.value=data
        pending=true;sent=elapsedRealtime()
        if(!runCatching{gatt?.writeCharacteristic(c)==true}.getOrDefault(false))disconnect("蓝牙写入失败")
    }
    private var stopSent=false
    private fun sendStop(){stopSent=true;write(byteArrayOf(88))}
    fun stop(){
        if(ota.active)return
        if(!busy||ending)return
        ending=true;status="正在停止…";requested=elapsedRealtime()
        if(!pending)sendStop()
    }
    fun observe(event:String,value:String=""){
        val c=capture?:return
        val session=guide?:return
        if(mode!=1 || ending)return
        val now=elapsedRealtime()
        when(event){
            "color"->session.color=value
            "nearby"->session.nearby=value
            "light_off"->{session.marks++;session.color=""}
        }
        worker.execute{
            runCatching{c.observe(now,event,value)}.onFailure{
                c.writeFailed=true
                main.post{if(capture===c)disconnect("保存失败")}
            }
        }
    }
    fun search(){
        if(!ready || pending || busy)return
        if(!scanSupported){ota.open=true;return}
        guideReady=true
        guide=null;searching=true;searchError=""
        begin(byteArrayOf(65,1))
    }
    private fun locked(p:ByteArray){
        if(!searching || ending)return
        runCatching{
            val lock=parseLock(p)
            val c=Capture(app,lock.khz,profiles[lock.profile],lock.gate,show,lightState,lock)
            capture=c;saved=c.name;view=CaptureView();overflow=0
            guide=Guide(c.uri,c.name)
            searching=false;mode=1;status="正在录制"
        }.onFailure{
            searchError="无法开始录制，请检查存储空间"
            stop()
        }
    }
    fun receiveStart(){
        if(!ready||pending||busy)return
        runCatching{
            val hz=dialHz(lightFrequency)
            val data=rxCommand(hz,profile,gate)
            if(hz !in 387000000L..464000000L)
                require(runCatching{versionCodeOf(ota.running)}.getOrDefault(0)>=500){"请先升级至随 App 提供的固件 0.5.0 或更新版本"}
            val c=Capture(app,(hz/1000).toInt(),profiles[profile],gate,show)
            guide=null;overflow=0
            capture=c;saved=c.name;view=CaptureView()
            begin(data)
        }.onFailure{fail("请检查频率和下载目录 · ${it.message}")}
    }
    fun playStage(output:StageOutput){
        val h=output.packet?:return
        transmit(h,null,false)
    }
    fun transmit(h:String,list:List<Mark>?,repeat:Boolean,spec:Show=show,command:Boolean=false,frequency:String=lightFrequency){
        if(!ready||busy||pending)return
        if(protocol!=3)return fail("请先更新板端固件至 0.3.0")
        runCatching{
            require(gain<=-15 || expandedPower){"请先将设备固件升级到 0.4.2 或更高版本"}
            val data=spec.start(dialHz(frequency),gain,h,command)
            require(data.size<=mtu-3){"蓝牙 MTU 太小，请重连"}
            sending=spec;counter=0
            replay=list;loop=repeat;index=0;sentHex=h;replayHex=h;out.playing=list==null
            begin(data)
        }.onFailure{fail(it.message?:"检查频率及报文格式")}
    }
    private fun begin(data:ByteArray){
        requested=elapsedRealtime();busy=true;ending=false;stopSent=false
        mode=-1;status="等待设备响应";write(data)
    }
    internal fun receive(p:ByteArray){
        seen=elapsedRealtime()
        if(p.isEmpty())return
        if(p[0]==74.toByte() && p.size==3 && guide!=null && p[1].toInt() in 0..18 step 6){
            val c=capture?:return
            val at=seen
            worker.execute{
                runCatching{c.attenuation(at,p[1].toInt(),p[2].toInt())}.onFailure{
                    c.writeFailed=true
                    main.post{if(capture===c)disconnect("保存失败")}
                }
            }
            return
        }
        if(p[0]==76.toByte()){locked(p);return}
        if(p[0]==75.toByte() && ota.active){
            ota.ack(p)
            if(!ota.active)finish(ota.message) else pump()
            return
        }
        if(p.size>=9&&p[0]==83.toByte()){
            if(connecting && !ready){
                val address=chosen?:return
                if(gatt?.device?.bondState!=BluetoothDevice.BOND_BONDED){disconnect("未建立系统绑定");return}
                connecting=false;ready=true;status="已绑定 · 待机"
                last=address
                prefs.edit().putString("last",address).apply()
                showing=false
            }
            val oldVersion=ota.running
            ota.status(chosen?:return,p)
            if(ota.running!=oldVersion){
                resetCheck()
                if(autoCheck)checkFirmware()
            }
            if(ota.active)return
            protocol=p[4].toInt()
            val state=p[1].toInt()
            dbm=p[2].toInt()
            val count=ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN).getInt(5).toLong() and 0xffffffffL
            if(count>overflow)capture?.let{c->worker.execute{
                runCatching{c.noteLoss(count)}.onFailure{c.writeFailed=true;main.post{if(capture===c)disconnect("存储错误")}}
            }}
            val now=seen
            capture?.let{c->worker.execute{
                c.idle(now)?.let{v->main.post{if(capture===c)view=v}}
            }}
            overflow=count
            if(!busy)return
            if(state==0){
                val e=p[3].toInt()
                if(mode==-1 && !ending && e==0 && seen-requested<1200)return
                if(searching && !ending)searchError=if(e==8)"没有收到足够强且能读出数据的信号" else "搜索已中止"
                finish(when(e){8->"未读到数据";9->"请重新搜索";0->"已连接 · 待机";3->"心跳中断，已停止";6->"请松开 BOOT 后重试";else->"设备错误 $e · 已停止"})
            }else if(!ending){
                if(searching && state==1){searchError="未收到频点信息，请重新搜索";stop();return}
                if(state==2&&mode!=2)startAt=seen
                mode=state
                status=when(mode){3->"正在扫频";4->"正在尝试解调";1->"接收中";2->"发射中";else->"状态异常"}
            }
        }else if(p[0]==80.toByte()||p[0]==68.toByte()){
            val c=capture?:return
            if(backlog.get()>800){stop();status="存储跟不上，正在停止";return}
            val received=seen
            backlog.incrementAndGet()
            worker.execute{
                try {c.push(expand(p),received)?.let{v->main.post{if(capture===c)view=v}}}
                catch(e:Exception){c.writeFailed=true;main.post{if(capture===c)disconnect("保存失败 · ${e.message}")}}
                finally{backlog.decrementAndGet()}
            }
        }
    }
    private var lastSignal=0L
    private fun update(){
        val now=elapsedRealtime()
        if(!ready)return
        if(ota.active){
            if(ota.timedOut(now))disconnect("升级超时，请重连续传")
            return
        }
        if(showing && !busy && !pending && now-lastSignal>2000){
            lastSignal=now
            runCatching{gatt?.readRemoteRssi()}
        }
        if(now-seen>4500 || pending && now-sent>3500 || (ending || mode==-1) && now-requested>3500){
            disconnect("设备响应超时");return
        }
        if(mode==1 && capture!=null && !ending && guide?.expired(now)==true)stop()
        if(ending||pending||mode!=2)return
        val marks=replay
        val hex=if(marks==null){
            if(now-out.updated>900 || out.packet==null){stop();return}
            out.packet?:return
        }else {
            val t=(now-startAt)*1000
            val duration=marks.last().us+sending.interval
            if(t>=duration&&!loop){stop();return}
            val pos=t%duration
            if(marks[index].us>pos)index=0
            while(index<marks.lastIndex && marks[index+1].us<=pos)index++
            marks[index].hex.also{replayHex=it}
        }
        if(hex!=sentHex||now-sent>400){
            sentHex=hex
            val frame=if(marks==null && sending.seq) {
                val values=sending.decode(hex)?:return stop()
                sending.encode(values,++counter)
            } else hex
            write(byteArrayOf(85)+sending.air(frame))
        }
    }
    private val clock=object:Runnable{override fun run(){update();main.postDelayed(this,20)}}
    init{main.post(clock)}
    override fun onCleared(){disconnect();main.removeCallbacks(clock);worker.shutdown()}
}
