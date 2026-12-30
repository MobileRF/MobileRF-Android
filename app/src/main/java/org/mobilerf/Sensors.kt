package org.mobilerf

import org.json.JSONObject

internal class Sensors(profile:String) {
    companion object { init { System.loadLibrary("mrf_jni") } }
    private external fun feed(state:IntArray,packet:ByteArray?,fsk:Boolean):ByteArray?
    private val state=IntArray(2401)
    private val fsk=profile.contains("FSK",ignoreCase=true)
    var readings=listOf<String>()
        private set

    fun accept(packet:ByteArray?=null) {
        if(packet==null && state[0]==0)return
        val lines=feed(state,packet,fsk)?:return
        for(line in lines.decodeToString().lineSequence()){
            if(line.isBlank())continue
            val o=runCatching{JSONObject(line)}.getOrNull()?:continue
            val model=o.optString("model")
            if(model.isBlank())continue
            val fields=o.keys().asSequence().filter{it!="model"}.sorted().joinToString("  ·  "){key->
                val v=o.get(key)
                when(key){
                    "temperature_C"->"温度 $v °C"
                    "humidity"->"湿度 $v%"
                    "channel"->"频道 $v"
                    "battery_ok"->if(o.optInt(key)==1)"电池正常" else "低电量"
                    else->"$key $v"
                }
            }
            val text="$model\n$fields"
            readings=(listOf(text)+readings.filterNot{it==text}).take(20)
        }
    }
}
