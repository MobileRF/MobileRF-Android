package org.mobilerf

import android.app.Instrumentation
import android.os.Bundle
import org.json.JSONObject
import java.io.File
import android.net.Uri

class Check:Instrumentation(){
    private var online=false
    override fun onCreate(arguments:Bundle?){ online=arguments?.getString("online")=="true"; start() }
    private fun verifyConnectedCheck(published:String) {
        lateinit var radio:Radio
        var previous=true
        fun report(version:String){
            val packet=ByteArray(20)
            packet[0]=83;packet[4]=3;packet[9]=1
            version.toByteArray().copyInto(packet,11)
            radio.ready=true
            radio.chosen="test"
            radio.receive(packet)
        }
        fun waitForCheck(version:String){
            repeat(200){
                var done=false
                runOnMainSync { report(version); done=!radio.checking }
                if(done)return
                Thread.sleep(100)
            }
            error("固件检查超时")
        }
        runOnMainSync {
            radio=Radio(targetContext.applicationContext as android.app.Application)
            previous=radio.autoCheck
            radio.setAutoChecking(true)
            report("0.4.1")
        }
        try{
            waitForCheck("0.4.1")
            check(radio.release?.version==published && !radio.ota.active && radio.ota.image==null)
            runOnMainSync {
                radio.disconnect()
                radio.setAutoChecking(false)
                report(published)
            }
            check(!radio.checking && radio.release==null)
            runOnMainSync { radio.checkFirmware() }
            waitForCheck(published)
            check(radio.release==null && radio.checkResult.contains("已是最新"))
        }finally{
            runOnMainSync { radio.disconnect(); radio.setAutoChecking(previous) }
        }
    }
    override fun onStart(){
        val b=Bundle()
        try {
            val a=Board("02:00:00:01:AB:CD",-73,true)
            val b2=Board("02:00:00:02:AB:CD",-42,false)
            val c=Board("02:00:00:02:AB:CE",-55,true)
            val devices=listOf(a,b2,c)
            check(a.name=="MobileRF-ABCD" && a.name==b2.name && a.address!=b2.address)
            check(rank(devices,null,null)==listOf(b2,c,a))
            check(rank(devices,a.address,null)==listOf(a,b2,c))
            check(rank(devices,a.address,c.address)==listOf(c,a,b2))
            val f=File(targetContext.cacheDir,"redgreen.jsonl")
            targetContext.assets.open("redgreen.jsonl").use { f.writeBytes(it.readBytes()) }
            val recording=load(targetContext,Uri.fromFile(f))
            val locked=byteArrayOf(76,0x00,0x9f.toByte(),6,0,1,-38,-20,18)
            check(parseLock(locked)==SignalLock(433920,1,-38,-20,18))
            check(runCatching{parseLock(locked.clone().apply{this[5]=0})}.isFailure)
            check(runCatching{parseLock(locked.clone().apply{this[8]=5})}.isFailure)
            check(runCatching{parseLock(locked.copyOf(7))}.isFailure)
            check(runCatching{parseLock(locked.clone().apply{this[5]=6})}.isFailure)
            val guide=Guide(Uri.fromFile(f),f.name)
            check(!guide.expired(50_000) && !guide.expired(69_999))
            check(guide.expired(70_000) && guide.seconds==0)
            val marks=recording.frames
            check(expand(byteArrayOf(68,3,0,-75,10,-1,0,-116,-128)).contentEquals(byteArrayOf(80,3,0,-75,10,0,127,-128,-116,-128)))
            check(marks.size==286)
            check(rxCommand(433920000,0,-92).hex()=="52009F060000A4")
            for(k in listOf(300000,348000,387000,464000,779000,928000))rxCommand(k*1000L,2,-95)
            for(k in listOf(299999,348001,386999,464001,778999,928001))
                check(runCatching{rxCommand(k*1000L,2,-95)}.isFailure)
            // ThermoPro TX-7B, PCM, 108 us per bit. Last low is omitted as on GDO2.
            val packet=android.util.Base64.decode("UAAAsGyAbABsgGwAbIBsAGyAbABsgGwAbIBsAGyAbABsgGwAbIBsAGyAbABsgGwAbIBsAGyAbABsgGwAbIBsAGyAbADYgGwAbIDYAGyA2ABsgGwAbIBsAGyAbABsgNgAbIBsANiAbABEgWwAbIBsAGyA2ABEgWwAbIB8BWyAbABsgNgAbIDYANiA9AJsgGwAsIFsAGyAbABsgGwAbIDYAGyAbABsgGwAbIBsANiAbABsgGwAbIBsAGyAbABsgBwCsIFsAGyA2ABsgGwA2IBsAGyA2ABsgGwA2IBsAGyA2ABsgGwA2IBsAGyA2ABsgGwA2IBsAGyA2ABsgA==",0)
            val sensor=Capture(targetContext,915000,"2-FSK",-95)
            try {
                sensor.use {
                    it.observe(android.os.SystemClock.elapsedRealtime(),"light_off")
                    it.push(packet)
                    check(it.idle(android.os.SystemClock.elapsedRealtime()+300)!!.readings.first().contains("ThermoPro-TX7B"))
                }
                val text=targetContext.contentResolver.openInputStream(sensor.uri)!!.bufferedReader().use{it.readText()}
                val observation=JSONObject(text.lines()[1])
                check(observation.getString("event")=="light_off" && observation.getLong("t_ms")>=0)
                val stored=load(targetContext,sensor.uri)
                check(stored.lightOff==listOf(observation.getLong("t_ms")))
                check(stored.raw.readings==sensor.decoder.view().readings && stored.frequency==915000000L)
                check(load(targetContext,sensor.uri,recording.spec).raw.readings==stored.raw.readings)
            }finally{targetContext.contentResolver.delete(sensor.uri,null,null)}
            verifyProtocols(recording.spec,marks)
            verifyUpgrade(targetContext)
            if(online){
                val release=FirmwareRelease.latest()
                val image=release.download()
                verifyConnectedCheck(release.version)
                b.putString("online","PASS ${image.version} ${image.bytes.size} ${image.digest.hex()}")
            }
            check(recording.spec.encode(List(4){0xff0000})==marks.last().hex)
            // A steady red light sends the very same valid frame repeatedly.
            val same=marks.last().hex
            val words=List(3){
                (0..80).flatMap{j->
                    val one=j==80 || same[j/4].digitToInt(16) and (8 shr (j%4))!=0
                    val hi=if(one)280 else 140
                    listOf(32768+hi,if(j==80)890 else 421-hi)
                }
            }.flatten()
            val constant=byteArrayOf(80,0,0,-65)+words.flatMap{listOf(it.toByte(),(it shr 8).toByte())}.toByteArray()
            val decoder=Pulses(recording.spec){}
            decoder.block(constant,110000)
            val steady=decoder.view()
            check(steady.hex==same && steady.frames==3)
            val unknown=Capture(targetContext,433920,"OOK 9.6",-92,recording.spec,"on")
            try{
                unknown.use{
                    it.push(constant)
                    it.observe(android.os.SystemClock.elapsedRealtime(),"color","红")
                    it.observe(android.os.SystemClock.elapsedRealtime(),"nearby","不同")
                }
                val text=targetContext.contentResolver.openInputStream(unknown.uri)!!.bufferedReader().use{it.readText()}
                check(!JSONObject(text.lines().first()).has("protocol") && !text.contains("MobileRF-frame"))
                val sample=load(targetContext,unknown.uri)
                check(sample.rawOnly && sample.raw.frames==0 && sample.raw.edges==486L && sample.observations.size==2)
                check(load(targetContext,unknown.uri,recording.spec).frames.size==3)
            }finally{targetContext.contentResolver.delete(unknown.uri,null,null)}
            // Simulate 20 s at 25 frames/s. Start seven bits into a frame.
            // Every 80-bit payload differs. There are no inter-frame gaps.
            val stream=Capture(targetContext,433920,"OOK 38.4",-38,recording.spec,"on",parseLock(locked))
            try {
                stream.use { c->
                    val t=android.os.SystemClock.elapsedRealtime()
                    repeat(2000){seq->
                        if(seq==1000)c.attenuation(t+10000,6,-67)
                        val block=java.nio.ByteBuffer.allocate(84).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        block.put(80).putShort(seq.toShort()).put(-48)
                        repeat(20){j->
                            val k=7+20*seq+j
                            val hi=if(((k/80) shr (k%16)) and 1==1)310 else 190
                            block.putShort((32768+hi).toShort()).putShort((500-hi).toShort())
                        }
                        c.push(block.array(),t+10L*seq)
                    }
                }
                targetContext.contentResolver.openInputStream(stream.uri)!!.bufferedReader().use { reader->
                    check(JSONObject(reader.readLine()).getInt("attenuation_db")==18)
                    check(reader.lineSequence().any{it.contains("MobileRF-gain") && JSONObject(it).getInt("attenuation_db")==6})
                }
                val view=load(targetContext,stream.uri).raw
                check(view.edges==80000L && view.frames==0 && view.gaps==0)
            }finally{targetContext.contentResolver.delete(stream.uri,null,null)}
            val capture=Capture(targetContext,433920,"OOK 9.6",-92)
            try{
                capture.use {
                    val raw=ArrayList<Int>()
                    for((i,m) in marks.withIndex()){
                        for(j in 0..80) {
                            val one=j==80 || m.hex[j/4].digitToInt(16) and (8 shr (j%4))!=0
                            val hi=if(one)280 else 140
                            val span=if(j==80)((marks.getOrNull(i+1)?.us?:9972940)-m.us-33694).toInt() else 421
                            raw.add(32768+hi)
                            raw.add(span-hi)
                        }
                    }
                    raw.chunked(87).forEachIndexed{i,w->
                        val bytes=byteArrayOf(80,i.toByte(),(i shr 8).toByte(),-65)+
                            w.flatMap{listOf(it.toByte(),(it shr 8).toByte())}.toByteArray()
                        it.push(bytes)
                    }
                }
                val replay=load(targetContext,capture.uri)
                check(replay.frames.map{it.hex}==marks.map{it.hex}){"${replay.frames.size} frames"}
                check(replay.raw.edges==286L*162 && replay.raw.frames==286 && replay.raw.gaps==0)
                b.putString("stream","PASS device ranking, matching suffixes, 286 captured JSONL frames, 46332 simulated BLE edges, 286 decoded and reloaded, control commands")
            }finally {targetContext.contentResolver.delete(capture.uri,null,null)}
            finish(-1,b)
        }catch(e:Throwable){b.putString("stream",e.stackTraceToString());finish(0,b)}
    }
}
