package org.mobilerf

import android.os.SystemClock.elapsedRealtime
import androidx.compose.runtime.*
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

private const val MAX_IMAGE=0x1f0000
internal fun versionCodeOf(v:String):Int {
    require(v.matches(Regex("""\d{1,2}\.\d{1,2}\.\d{1,2}"""))){"固件版本无效"}
    return v.split(".").fold(0){a,b->a*100+b.toInt()}
}
internal fun extendedPower(version:String)=runCatching {
    versionCodeOf(version)>=versionCodeOf("0.4.2")
}.getOrDefault(false)

internal class Firmware private constructor(val bytes:ByteArray,val version:String){
    val digest=MessageDigest.getInstance("SHA-256").digest(bytes)
    fun newerThan(v:String)=runCatching { versionCodeOf(version)>versionCodeOf(v) }.getOrDefault(false)
    companion object {
        fun read(input:InputStream):Firmware {
            val output=ByteArrayOutputStream()
            val buf=ByteArray(8192)
            while(true){
                val n=input.read(buf)
                if(n<0)break
                require(output.size()+n<=MAX_IMAGE){"文件超出固件槽容量"}
                output.write(buf,0,n)
            }
            val b=output.toByteArray()
            fun field(start:Int)=String(b,start,32,Charsets.US_ASCII).substringBefore('\u0000')
            require(b.size>=8192 && b.size%4096==0 && b[0]==0xe9.toByte() && b[12]==5.toByte() &&
                b[13]==0.toByte() && field(80)=="mobilerf" && b[b.size-4096]==0xe7.toByte()){
                "请选择带签名的 MobileRF ESP32-C3 应用镜像"
            }
            val v=field(48)
            versionCodeOf(v)
            return Firmware(b,v)
        }
    }
}

// Keep one outstanding transaction. GATT write completion and board ACK may arrive in either order.
internal class Upgrade {
    var open by mutableStateOf(false)
    var image by mutableStateOf<Firmware?>(null)
    var board by mutableStateOf("")
    var running by mutableStateOf("")
    var slot by mutableIntStateOf(0)
    var active by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
    var offset by mutableIntStateOf(0)
    var speed by mutableFloatStateOf(0f)
    var expectedVersion by mutableStateOf("")
    private var expectedBoard=""
    private var since=0L
    private var base=0
    private var waiting=0
    private var until=0
    private var deadline=0L
    val verifying get()=active && waiting==70
    fun disconnected(){
        if(active)message=if(verifying)"请重连核对升级结果" else "传输暂停，重连后选择同一固件续传"
        active=false
        running=""
    }
    fun status(address:String,p:ByteArray){
        if(p.size<20 || p[9]!=1.toByte())return
        board=address
        slot=p[10].toInt()
        running=String(p,11,9,Charsets.US_ASCII).substringBefore('\u0000')
        if(expectedVersion.isNotEmpty() && expectedBoard==address && !active){
            message=if(expectedVersion==running)"升级成功 · $running，设备已通过自检" else "当前版本 $running，未切换到 $expectedVersion，请检查回滚"
            expectedVersion=""
            open=true
        }
    }
    fun start(){
        check(!active && image?.newerThan(running)==true)
        active=true;offset=0;waiting=0;speed=0f;since=0
        message="正在确认续传位置"
    }
    fun timedOut(now:Long)=active && waiting!=0 && now>deadline
    fun next(mtu:Int):ByteArray? {
        if(!active || waiting!=0)return null
        val fw=checkNotNull(image)
        val out=ByteBuffer.allocate(minOf(mtu-3,244)).order(ByteOrder.LITTLE_ENDIAN)
        if(since==0L){
            out.put(79).putInt(fw.bytes.size).put(fw.digest)
        }else if(offset<fw.bytes.size){
            val n=minOf(out.capacity()-5,fw.bytes.size-offset,65536-offset%65536)
            out.put(87).putInt(offset).put(fw.bytes,offset,n)
            until=offset+n
        }else{
            message="正在校验完整性和签名，请勿断电"
            out.put(70)
        }
        waiting=out.get(0).toInt()
        deadline=elapsedRealtime()+12000
        return out.array().copyOf(out.position())
    }
    fun ack(p:ByteArray){
        if(!active)return
        check(p.size==7 && p[1].toInt()==waiting)
        val error=p[2].toInt()
        val pos=ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN).getInt(3)
        if(error!=0){
            active=false
            message=when(error){
                1->"固件大小不匹配";2->"写入失败";3->"偏移不一致，请重新开始";4->"文件摘要不一致"
                5->"签名或镜像验证失败";6->"启动分区切换失败";else->"设备忙，请停止射频操作"
            }
            return
        }
        val fw=checkNotNull(image)
        when(waiting){
            79->{
                check(pos in 0 until fw.bytes.size && pos%65536==0)
                base=pos;since=elapsedRealtime()
                message=if(pos==0)"蓝牙传输中" else "从 ${pos/1024} KiB 续传"
            }
            87->{
                check(pos==until)
                speed=(pos-base)*1000f/1024/(elapsedRealtime()-since).coerceAtLeast(1)
            }
            70->{
                check(pos==fw.bytes.size)
                expectedBoard=board;expectedVersion=fw.version
                active=false;message="验签通过，设备重启后请重新连接"
            }
        }
        waiting=0;offset=pos
    }
}
