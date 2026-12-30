package org.mobilerf

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun verifyUpgrade(context:Context){
    val f=context.assets.open("mobilerf.bin").use(Firmware::read)
    check(!f.newerThan(f.version))
    val json="""{"model":"mobilerf-esp32c3","version":"${f.version}","size":${f.bytes.size},"gzipSize":340072,"sha256":"${f.digest.hex()}"}"""
    fun parse(text:String)=FirmwareRelease.parse(text.byteInputStream())
    val release=parse(json)
    check(release.newerThan("0.4.2") && !release.newerThan(f.version) && !release.newerThan("0.10.0"))
    check(!release.newerThan("") && release.verify(f)===f)
    check(runCatching{parse(json.replace("esp32c3","esp32s3"))}.isFailure)
    check(runCatching{parse(json.replace(f.version,"../test"))}.isFailure)
    check(runCatching{parse(json.replace(f.digest.hex(),"0".repeat(64))).verify(f)}.isFailure)
    check(runCatching{parse(json+" ".repeat(8192))}.isFailure)
    check(runCatching{Firmware.read(f.bytes.copyOf(4096).inputStream())}.isFailure)
    val u=Upgrade()
    u.running="0.0.1"
    u.image=f
    fun ack(kind:Int,pos:Int,error:Int=0)=u.ack(ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
        .put(75).put(kind.toByte()).put(error.toByte()).putInt(pos).array())
    u.start()
    check(u.next(247)!!.size==37 && u.next(247)==null)
    ack(79,65536)
    while(u.offset<f.bytes.size){
        val p=u.next(247)!!
        val next=u.offset+p.size-5
        check(next<=((u.offset/65536)+1)*65536)
        check(p.copyOfRange(5,p.size).contentEquals(f.bytes.copyOfRange(u.offset,next)))
        ack(87,next)
    }
    check(u.next(247)!!.single().toInt()==70)
    ack(70,0,5)
    check(!u.active && u.expectedVersion.isEmpty() && u.message.contains("签名"))
}
