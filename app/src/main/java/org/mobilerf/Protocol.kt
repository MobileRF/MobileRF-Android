package org.mobilerf

import android.content.Context
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

// Order is the on-wire BLE V power index. Append new levels only.
internal val txPowers=listOf(-30,-20,-15,-10,0,5,7,10)
internal fun powerLabel(dbm:Int)=if(dbm>0) "+$dbm" else dbm.toString()
internal val codecs=listOf("PWM","PPM","Manchester","NRZ")
internal val formats=listOf("RGB444","RGB565","RGB888","GRB","GRB888","GRB444","INDEX")
internal fun builtin(ctx:Context)=Show(ctx.assets.open("dongguan.json").bufferedReader().use{it.readText()})
internal fun colorText(v:Int)=v.toString(16).padStart(6,'0').uppercase()
internal fun expand444(c:Int)=((c shr 8)*0x110000) or (((c shr 4) and 15)*0x1100) or ((c and 15)*17)

private fun JSONObject.number(key:String,default:Int?=null):Int{
    if(!has(key)&&default!=null)return default
    return get(key).toString().toIntOrNull()?:error("$key 需要整数")
}
private fun String.binary():String {
    require(length in 1..128 && all{it.digitToIntOrNull(16)!=null}){"十六进制字段无效"}
    return map{it.digitToInt(16).toString(2).padStart(4,'0')}.joinToString("")
}
private fun String.packed()=chunked(8).map{it.padEnd(8,'0').toInt(2).toByte()}.toByteArray()
private fun String.order(lsb:Boolean)=if(lsb)chunked(8).joinToString(""){it.reversed()} else this
private fun Int.bits(n:Int)=toString(2).takeLast(n).padStart(n,'0')
internal fun checkValue(alg:String,bytes:ByteArray):Int {
    if(alg=="XOR8")return bytes.fold(0){v,b->v xor (b.toInt() and 255)}
    if(alg=="SUM8"||alg=="SUM")return bytes.sumOf{it.toInt() and 255} and 255
    require(alg=="CRC8"||alg=="CRC16"){"未知校验 $alg"}
    val big=alg=="CRC16"
    val top=if(big)32768 else 128
    var v=if(big)65535 else 0
    for(b in bytes){
        v=v xor ((b.toInt() and 255) shl if(big)8 else 0)
        repeat(8){v=((v shl 1) xor (if(v and top==0)0 else if(big)0x1021 else 7)) and (top*2-1)}
    }
    return v
}

internal class Show(text:String){
    val doc=JSONObject(text)
    val name=doc.getString("name").trim()
    val template=doc.optString("template",name)
    private val radio=doc.getJSONObject("radio")
    val hz=radio.number("frequency").toLong()
    val modulation=radio.getString("modulation")
    val profile=when(modulation){
        "ASK","OOK"->if(radio.number("rate",9600)==38400)1 else 0
        "2-FSK"->2
        "GFSK"->3
        else->error("不支持 $modulation")
    }
    val interval=radio.number("frameIntervalUs")
    val repeats=radio.number("repeat",0)
    private val enc=doc.getJSONObject("encoding")
    val kind=enc.getString("type")
    val code=codecs.indexOf(kind)
    private val order=enc.optString("bitOrder","MSB")
    private val lsb=order=="LSB"
    val period=enc.number("periodNs",0)
    val pairs=listOf("zero","one","stop").map{key->
        val row=enc.optJSONArray(key)
        if(row==null && key=="stop" && !enc.has(key))listOf(0,0)
        else{
            require(row!=null&&row.length()==2){"$key 需要两个时长"}
            List(2){row.get(it).toString().toInt()}
        }
    }
    val stop=pairs[2][0]!=0
    private val lighting=doc.getJSONObject("lighting")
    val groups=lighting.number("groups")
    val brightness=lighting.number("brightness",15)
    val format=lighting.getString("colorFormat")
    private val palette=if(format=="INDEX")lighting.getJSONArray("palette").let{a->
        require(a.length() in 2..256)
        List(a.length()){a.getString(it).removePrefix("#").also{v->require(v.length==6)}.toInt(16).also{v->require(v in 0..0xffffff)}}
    }else emptyList()
    private val channels=when(format){
        "RGB444","GRB444"->listOf(4,4,4)
        "RGB565"->listOf(5,6,5)
        else->listOf(8,8,8)
    }
    val width=if(format=="INDEX")32-Integer.numberOfLeadingZeros(palette.lastIndex) else channels.sum()
    private val fields=doc.getJSONArray("frame").let{a->
        require(a.length() in 1..64)
        List(a.length()){a.getJSONObject(it)}
    }
    val seq=fields.any{it.optString("type")=="sequence"}
    val algorithms=fields.filter{it.optString("type")=="checksum"}.joinToString(" + "){it.getString("algorithm")}.ifBlank{"NONE"}
    val bitCount:Int
    val commands=doc.optJSONObject("commands")?.let{c->c.keys().asSequence().associateWith{c.getString(it).uppercase()}}?:emptyMap()
    init {
        require(doc.number("version")==1 && name.length in 1..80 && template.isNotBlank()){"协议版本或名称无效"}
        require(hz in 387000000..464000000 && hz%1000==0L){"频率需在 387–464 MHz，步进 1 kHz"}
        require(radio.number("rate",9600)==if(profile==1)38400 else 9600){"速率不受支持"}
        require(groups in 1..16 && brightness in 0..15 && format in formats){"分区 1–16，亮度 0–15，请检查颜色格式"}
        require(palette.isEmpty()||palette.first()==0){"调色板首色必须为黑色"}
        require(code>=0 && order in listOf("MSB","LSB")){"未知编码或位序"}
        require(repeats in 0..255 && interval in 3000..500000 && period in 0..30000000)
        pairs.forEachIndexed{i,p->
            require((i==2 && p==listOf(0,0))||p.all{it in 10..15000}){"每段应为 10–15000 微秒"}
            if(i<2 && period!=0)require(period/1000>=p[0]+10)
        }
        if(code<2)require(pairs[0]!=pairs[1] && (period==0||pairs[0][0]!=pairs[1][0])){"两个符号必须可区分"}
        if(code>=2)require(period==0 && pairs[0]==pairs[1] && pairs[0][0]==pairs[0][1]){"双相与 NRZ 需等长半位"}
        require(fields.count{it.getString("type")=="groupColors"}==1){"需要一个 groupColors 字段"}
        bitCount=assemble(List(groups){0},0,null).length
        require(bitCount in 1..512){"帧长需在 1–512 位"}
        val total=if(period==0)bitCount*max(pairs[0].sum(),pairs[1].sum()) else ((bitCount*period.toLong()+500)/1000).toInt()
        require(total+pairs[2].sum()<=interval && total+pairs[2][0]<=200000){"帧间隔至少 ${total+pairs[2].sum()} μs，波形最长 200 ms"}
        require(commands.size<=16 && commands.all{(k,v)->k.isNotBlank() && validSize(v)}){"特殊指令应与数据帧等长"}
    }
    private fun color(c:Int):Int{
        if(palette.isNotEmpty())return palette.indices.minBy{p->
            listOf(16,8,0).sumOf{shift->val d=((c shr shift) and 255)-((palette[p] shr shift) and 255);d*d}
        }
        var out=0
        for(i in 0..2){
            val pos=if(format.startsWith("GRB")&&i<2)1-i else i
            val x=(c shr (16-pos*8)) and 255
            val n=channels[i]
            out=(out shl n) or ((x*((1 shl n)-1)+127)/255)
        }
        return out
    }
    private fun unpack(x:Int):Int{
        if(palette.isNotEmpty())return palette[x]
        var n=width
        var v=0
        for(i in 0..2){
            val pos=if(format.startsWith("GRB")&&i<2)1-i else i
            n-=channels[i]
            val mask=(1 shl channels[i])-1
            v=v or ((((x shr n) and mask)*255/mask) shl (16-pos*8))
        }
        return v
    }
    private fun assemble(colors:List<Int>,counter:Int,source:String?,decoded:MutableList<Int>?=null):String=buildString {
        for(f in fields){
            when(val type=f.getString("type")){
                "constant","address","preamble","sync"->append(f.getString("hex").binary())
                "sequence"->{
                    val n=f.number("bits",8)
                    require(n in 1..24)
                    append(source?.substring(length,length+n)?:counter.bits(n))
                }
                "groupColors"->{
                    require(f.number("count",groups)==groups && f.number("bitsPerGroup",width)==width){"颜色位宽或分区数不一致"}
                    repeat(groups){i->
                        if(source==null)append(color(colors[i]).bits(width))
                        else{
                            val value=source.substring(length,length+width)
                            decoded?.add(unpack(value.toInt(2)))
                            append(value)
                        }
                    }
                }
                "checksum"->{
                    val alg=f.getString("algorithm")
                    if(alg=="NONE")continue
                    val data=toString().packed()
                    val a=f.number("startByte",0)
                    val count=f.number("length",data.size-a)
                    require(a in data.indices && count in 1..data.size-a){"校验范围超出前置数据"}
                    val value=checkValue(alg,data.copyOfRange(a,a+count))
                    append(value.bits(if(alg=="CRC16")16 else 8))
                }
                else->error("未知字段 $type")
            }
        }
    }
    fun encode(colors:List<Int>,counter:Int=0):String{
        require(colors.size==groups)
        return assemble(colors,counter,null).packed().hex()
    }
    private fun validSize(hex:String)=hex.length==((bitCount+7)/8)*2 && hex.all{it.digitToIntOrNull(16)!=null} &&
        hex.binary().drop(bitCount).all{it=='0'}
    fun decode(hex:String):List<Int>?=runCatching{
        require(validSize(hex))
        val src=hex.binary().take(bitCount)
        val decoded=mutableListOf<Int>()
        require(assemble(emptyList(),0,src,decoded)==src)
        decoded.toList()
    }.getOrNull()
    fun fromAir(bits:String)=bits.order(lsb).packed().hex()
    fun air(hex:String):ByteArray{
        require(validSize(hex))
        return hex.binary().take(bitCount).order(lsb).packed()
    }
    fun start(hz:Long,gain:Int,hex:String,command:Boolean=false):ByteArray{
        require(hz in 387000000L..464000000L && hz%1000==0L && gain in txPowers)
        require(if(command)hex in commands.values else decode(hex)!=null)
        val bytes=air(hex)
        return ByteBuffer.allocate(31+bytes.size).order(ByteOrder.LITTLE_ENDIAN).apply{
            put(86);putInt((hz/1000).toInt());put(txPowers.indexOf(gain).toByte())
            put(profile.toByte());put(code.toByte());putShort(bitCount.toShort())
            for(p in pairs)for(v in p)putShort(v.toShort())
            putInt(period);putInt(interval);put(if(command)1.toByte() else repeats.toByte());put(bytes)
        }.array()
    }
}
