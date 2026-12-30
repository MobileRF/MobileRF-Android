package org.mobilerf

import android.content.*
import android.net.Uri
import android.os.SystemClock.elapsedRealtime
import android.provider.MediaStore
import android.util.Base64
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

internal fun ByteArray.word(i:Int)=(this[i].toInt() and 255) or ((this[i+1].toInt() and 255) shl 8)
internal fun ByteArray.hex()=joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}.uppercase()
internal fun String.bytes()=chunked(2).map{it.toInt(16).toByte()}.toByteArray()
internal data class Mark(val us:Long,val hex:String)
internal data class CaptureView(val edges:Long=0,val frames:Int=0,val gaps:Int=0,val hex:String="",
    val candidate:String="",val wave:List<Int> = emptyList(),val dbm:Int=-127,val readings:List<String> = emptyList())

internal class Pulses(val spec:Show,profile:String="",rawOnly:Boolean=false,val frame:(Mark)->Unit) {
    private val sensors=if(rawOnly)null else Sensors(profile)
    fun flush(){sensors?.accept()}
    private var last=-1
    private var time=0L
    private val reader=if(rawOnly)null else PulseDecoder(spec){m->hex=m.hex;frames++;frame(m)}
    private val train=ArrayList<Int>()
    private val trace=ArrayDeque<Int>()
    private var edges=0L
    private var frames=0
    private var gaps=0
    private var hex=""
    private var hint=""
    private var dbm=-127


    fun view()=CaptureView(edges,frames,gaps,hex,hint,trace.toList(),dbm,sensors?.readings.orEmpty())
    fun discontinuity() {flush();last=-1;reader?.reset();train.clear();gaps++}
    fun block(p:ByteArray,at:Long) {
        require(p.size in 6..65536 && p.size%2==0 && p[0]==80.toByte())
        val seq=p.word(1)
        if(last!=-1 && seq!=((last+1) and 65535)) discontinuity()
        if(last<0)time=maxOf(time,at-(4 until p.size step 2).sumOf {p.word(it) and 32767})
        sensors?.accept(p)
        last=seq
        dbm=p[3].toInt()
        for(i in 4 until p.size step 2){
            val v=p.word(i)
            val d=v and 32767
            if(d==0)continue
            val signed=if(v>=32768)d else -d
            edges++
            if(trace.size>=120)trace.removeFirst()
            trace.addLast(signed)
            if(d>2500 || train.size==512){analyze();train.clear()}
            if(d in 20..2500)train.add(signed)
            reader?.edge(signed,time)
            time+=d
        }
    }

    // Heuristics only. Never promote candidates to verified frames.
    private fun analyze(){
        if(train.size<20)return
        val widths=train.map {kotlin.math.abs(it)}.sorted()
        val unit=widths[widths.size/5].coerceAtLeast(1)
        val split=unit*1.5
        fun binary(v:List<Int>)=v.joinToString(""){if(kotlin.math.abs(it)>split)"1" else "0"}
        val hi=binary(train.filter{it>0})
        val lo=binary(train.filter{it<0})
        val chips=train.joinToString("") { (if(it>0)"1" else "0").repeat(if(kotlin.math.abs(it)>split)2 else 1) }
        val man=(0..1).map{offset->chips.drop(offset).chunked(2).map{when(it){"01"->'1';"10"->'0';else->'?'}}.joinToString("")}
            .minBy{seq->seq.count{it=='?'}}
        hint="估计短脉冲 $unit μs\nPWM  ${hi.take(32)}\nPPM  ${lo.take(32)}"+
            if(man.count{it=='?'}*5<man.length)"\n曼彻斯特  ${man.take(32)}" else ""
    }
}
internal class Capture(ctx:Context,khz:Int,profile:String,gate:Int,val spec:Show=builtin(ctx),lightState:String?=null,lock:SignalLock?=null):java.io.Closeable {
    val name="MobileRF-"+SimpleDateFormat("yyyyMMdd-HHmmss-SSS",Locale.US).format(Date())+".jsonl"
    private val resolver=ctx.contentResolver
    val uri=checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply {
        put("_display_name",name);put("mime_type","application/x-ndjson")
        put("relative_path","Download/MobileRF")
    }))
    private val writer=checkNotNull(resolver.openOutputStream(uri,"w")).bufferedWriter()
    private val start=elapsedRealtime()
    private var last=0L
    val decoder=Pulses(spec,profile,lightState!=null){m->
        writer.appendLine("""{"model":"MobileRF-frame","hex":"${m.hex}","stop_bit":${if(spec.stop)1 else 0},"start_us":${m.us},"last_us":${m.us},"frames":1}""")
        writer.flush()
    }
    init {
        val header=JSONObject().put("model","MobileRF-v2").put("khz",khz)
            .put("profile",profile).put("gate_dbm",gate).put("lost_edges",0)
        if(lightState==null)header.put("protocol",spec.doc)
        else header.put("capture","unknown_lightstick").put("light_state",lightState)
        if(lock!=null)header.put("scan_dbm",lock.dbm).put("attenuation_db",lock.attenuation)
            .put("gate_scope","acquisition")
        writer.appendLine(header.toString())
        writer.flush()
    }
    var writeFailed=false
    private var dropped=0L
    fun attenuation(now:Long,db:Int,previousRssi:Int){
        writer.appendLine("""{"model":"MobileRF-gain","t_ms":${now-start},"attenuation_db":$db,"before_dbm":$previousRssi}""")
    }
    fun observe(now:Long,event:String,value:String=""){
        val o=JSONObject().put("model","MobileRF-observation").put("event",event).put("t_ms",now-start)
        if(value.isNotEmpty())o.put("value",value)
        writer.appendLine(o.toString())
        writer.flush()
    }
    fun noteLoss(count:Long){
        if(count<=dropped)return
        dropped=count
        writer.appendLine("""{"lost_edges":$count}""")
    }
    fun push(p:ByteArray,received:Long=elapsedRealtime()):CaptureView? {
        receivedAt=received
        val at=received-start
        writer.appendLine("""{"t_ms":$at,"p":"${Base64.encodeToString(p,Base64.NO_WRAP)}"}""")
        decoder.block(p,at*1000)
        if(at-last<150)return null
        last=at;writer.flush()
        return decoder.view()
    }
    private var receivedAt=0L
    fun idle(now:Long):CaptureView? {
        if(receivedAt==0L || now-receivedAt<250)return null
        receivedAt=0
        decoder.flush()
        return decoder.view()
    }
    override fun close(){writer.close();decoder.flush()}
}

internal data class Window(val at:Long,val view:CaptureView)
internal data class Recording(val frames:List<Mark>,val raw:CaptureView,val config:String,val windows:List<Window>,val loss:Long?,val spec:Show,val frequency:Long,val lightOff:List<Long>,val observations:List<String>,val rawOnly:Boolean)
internal fun load(ctx:Context,uri:Uri?,override:Show?=null):Recording {
    val windows=ArrayList<Window>()
    val lightOff=ArrayList<Long>()
    val observations=ArrayList<String>()
    var rawOnly=false
    var loss:Long?=null
    var step=300L
    var last=-step
    val marks=ArrayList<Mark>()
    val legacy=builtin(ctx)
    var spec=override?:legacy
    var frequency=spec.hz
    var raw=Pulses(spec){}
    var config=if(uri==null)"红绿渐变 · PWM81" else "PWM81"
    var base=0L
    var prev=0L
    val stream=if(uri==null)ctx.assets.open("redgreen.jsonl") else checkNotNull(ctx.contentResolver.openInputStream(uri))
    stream.bufferedReader().useLines {lines->
        lines.filter{it.isNotBlank()}.forEach {line->
            val row=JSONObject(line)
            val o=if(row.has("raw"))JSONObject(row.getString("raw")) else row
            if(o.optString("model") in listOf("MobileRF-v1","MobileRF-v2")){
                require(marks.isEmpty() && windows.isEmpty())
                spec=override?:if(o.has("protocol"))Show(o.getJSONObject("protocol").toString()) else legacy
                frequency=Math.multiplyExact(o.getLong("khz"),1000L)
                require(receiveBand(frequency)){"录制频率超出接收范围"}
                rawOnly=override==null && o.optString("capture")=="unknown_lightstick"
                config="${if(rawOnly)"未知协议" else spec.name} · ${o.getInt("khz")} kHz · ${o.getString("profile")}"
                raw=Pulses(spec,o.getString("profile"),rawOnly){if(override!=null && marks.size<500000)marks.add(it)}
            }
            if(o.optString("model")=="MobileRF-observation" && o.optString("event")=="light_off" && lightOff.size<1000){
                val ms=o.optLong("t_ms",-1)
                if(ms in 0L..604800000L)lightOff.add(ms)
            }
            if(o.optString("model")=="MobileRF-observation" && observations.size<1000){
                val ms=o.optLong("t_ms",-1)
                val value=o.optString("value")
                val label=when(o.optString("event")){
                    "color"->if(value in colorChoices)value else null
                    "nearby"->if(value in neighborChoices)"周围$value" else null
                    else->null
                }
                if(ms in 0L..604800000L && label!=null)observations.add("${ms/1000.0} 秒 · $label")
            }
            if(o.has("lost_edges"))loss=o.getLong("lost_edges")
            if(o.has("p") && o.has("t_ms")){
                val at=o.getLong("t_ms")
                raw.block(Base64.decode(o.getString("p"),Base64.DEFAULT),at*1000)
                if(at-last>=step){
                    last=at
                    windows.add(Window(at,raw.view()))
                    if(windows.size>=1200){
                        val thin=windows.filterIndexed{i,_->i%2==0}
                        windows.clear();windows.addAll(thin);step*=2
                    }
                }
            }
            if(rawOnly || override!=null || o.optString("model") !in listOf("Lightstick-PWM81","MobileRF-frame"))return@forEach
            val h=o.getString("hex").uppercase()
            val a=o.getLong("start_us")
            val b=o.optLong("last_us",a)
            val n=o.optInt("frames",1)
            require(spec.decode(h)!=null && o.optInt("stop_bit")==(if(spec.stop)1 else 0) && a in 0..604800000000L && b in a..604800000000L &&
                n in 1..10000 && marks.size+n<=500000){"报文或时间校验失败"}
            if(a<prev)base+=prev+spec.interval-a
            repeat(n){marks.add(Mark(base+a+(b-a)*it/maxOf(1,n-1),h))}
            prev=b
        }
    }
    raw.flush()
    return Recording(marks,raw.view(),config,windows,loss,spec,frequency,lightOff,observations,rawOnly)
}

// Compact on the air, fixed-width little endian in archives.
internal fun expand(p:ByteArray):ByteArray {
    if(p.first()==80.toByte())return p
    require(p.size>4 && p[0]==68.toByte())
    val out=p.copyOf(p.size*2)
    out[0]=80
    var i=4
    var n=4
    while(i<p.size){
        val x=p[i++].toInt() and 255
        if(x==0){
            require(i+1<p.size)
            out[n++]=p[i++];out[n++]=p[i++]
        }else{
            out[n++]=(x and 127).toByte()
            out[n++]=(x and 128).toByte()
        }
    }
    return out.copyOf(n)
}
