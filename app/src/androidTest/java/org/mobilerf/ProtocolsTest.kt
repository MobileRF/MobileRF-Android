package org.mobilerf

import org.json.JSONObject
import org.json.JSONArray

internal fun verifyProtocols(base:Show,marks:List<Mark>){
    check(checkValue("CRC8","123456789".toByteArray())==0xf4)
    check(checkValue("CRC16","123456789".toByteArray())==0x29b1)
    check(base.bitCount==80 && base.groups==4 && base.period==421175)
    check(txPowers==listOf(-30,-20,-15,-10,0,5,7,10))
    check(!extendedPower("") && !extendedPower("0.4.1") && extendedPower("0.4.2") && extendedPower("0.10.0"))
    val first=marks.first().hex
    val original=base.start(base.hz,-30,first)
    txPowers.forEachIndexed { index,dbm ->
        val request=base.start(base.hz,dbm,first)
        check(request.contentEquals(original.copyOf().apply { this[5]=index.toByte() }))
    }
    for(bad in listOf(-31,-5,8,11))check(runCatching{base.start(base.hz,bad,first)}.isFailure)
    for(m in marks){
        val colors=checkNotNull(base.decode(m.hex))
        check(base.encode(colors)==m.hex)
        val request=base.start(base.hz,-30,m.hex)
        check(request.size==41 && request[0]==86.toByte() && request.word(8)==80 && request.drop(31).toByteArray().hex()==m.hex)
    }
    val legacy=decodeStage("""{"effect":"HOLD","mask":15,"paint":3840,"level":15,"bpm":120,"sense":5,"decay":320,"reverse":false,"score":[[0,3840,0,0,3,1]]}""",base)
    check(legacy.tracks.all { it.paint==0xff0000 } && legacy.tracks[1].score.first().color==0xff0000)
    val mix=legacy.update(1,Track(effect=Effect.PULSE,paint=0xff00,bpm=60))
        .update(2,Track(effect=Effect.MUSIC,paint=0xff))
        .update(3,Track(effect=Effect.SCORE,bpm=120,score=listOf(Cue(0,1),Cue(0xffffff,1))))
    check(mix.music && mix.colors(0)==listOf(0xff0000,0xff00,0,0))
    check(mix.colors(500,1f)==listOf(0xff0000,0,0xff,0xffffff))
    check(decodeStage(mix.encode(),base)==mix)
    check(!mix.select(3).music && mix.select(3).colors(500,1f)==listOf(0xff0000,0,0,0))
    val chase=Track(effect=Effect.CHASE,bpm=60,paint=0xff00)
    val pair=mix.update(1,chase).update(3,chase)
    check(pair.colors(0)==listOf(0xff0000,0xff00,0,0))
    check(pair.colors(1000)==listOf(0xff0000,0,0,0xff00))
    var tested=0
    for((ix,format) in formats.withIndex())for((code,kind) in codecs.withIndex())for(order in listOf("MSB","LSB")){
        val obj=JSONObject(base.doc.toString())
        val groups=listOf(1,3,6,8,16,2,5)[ix]
        obj.getJSONObject("lighting").put("groups",groups).put("colorFormat",format)
            .put("palette",JSONArray(listOf("000000","ff0000","00ff00","0000ff")))
        obj.getJSONObject("radio").put("frameIntervalUs",195000).put("modulation",listOf("OOK","ASK","2-FSK","GFSK")[code])
        val enc=obj.getJSONObject("encoding").put("type",kind).put("bitOrder",order)
        if(code!=0)enc.put("periodNs",0)
        if(code==1)enc.put("zero",JSONArray("[100,120]")).put("one",JSONArray("[100,300]"))
        if(code>=2)enc.put("zero",JSONArray("[120,120]")).put("one",JSONArray("[120,120]"))
        obj.getJSONArray("frame").getJSONObject(2).put("algorithm",listOf("CRC16","SUM8","CRC8","XOR8")[code])
        val spec=Show(obj.toString())
        val data=List(groups){listOf(0xff0000,0x00ff00,0x0000ff,0)[it%4]}
        val h=spec.encode(data)
        check(spec.decode(h)==data)
        check(spec.decode("00"+h.drop(2))==null)
        val bits=spec.air(h).joinToString(""){(it.toInt() and 255).toString(2).padStart(8,'0')}.take(spec.bitCount)
        check(spec.fromAir(bits)==h)
        val edges=mutableListOf<Int>()
        fun edge(n:Int){
            if(edges.isNotEmpty() && (edges.last()>0)==(n>0))edges[edges.lastIndex]+=n else edges.add(n)
        }
        for(v in bits){
            val (a,z)=spec.pairs[v-'0']
            edge(if(code<2 || v=='1')a else -a)
            edge(if(code==2 && v=='0'||code==3 && v=='1')z else -z)
        }
        edge(286);edge(-890)
        var decoded=""
        val reader=PulseDecoder(spec){decoded=it.hex}
        var time=0L
        for(n in edges){reader.edge(n,time);time+=kotlin.math.abs(n)}
        check(decoded==h){"$kind $format $order got $decoded want $h"}
        check(Stage(List(groups){Track(effect=Effect.CHASE)}).colors(100).size==groups)
        tested++
    }
    check(tested==56)
    check(runCatching{Show(base.doc.toString().replace("\"groups\":4","\"groups\":50"))}.isFailure)
}
