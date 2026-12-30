package org.mobilerf

import org.json.JSONArray
import org.json.JSONObject

internal fun Stage.encode()=JSONObject().apply {
    put("sense",sensitivity)
    put("decay",decay)
    put("tracks",JSONArray().apply {
        for(t in tracks) put(JSONObject().apply {
            put("enabled",t.enabled)
            put("effect",t.effect.name)
            put("paint",t.paint)
            put("level",t.level)
            put("bpm",t.bpm)
            put("reverse",t.reverse)
            put("score",JSONArray().apply {
                for(c in t.score) put(JSONArray(listOf(c.color,c.beats,if(c.fade)1 else 0)))
            })
        })
    })
}.toString()

internal fun decodeStage(text:String,spec:Show):Stage {
    val defaults=Stage(List(spec.groups){Track(enabled=it==0,level=spec.brightness)})
    if(text.isBlank()) return defaults
    return runCatching {
        val root=JSONObject(text)
        val tracks=root.optJSONArray("tracks")
        fun color(n:Int)=if(tracks==null && root.optInt("depth")!=24) expand444(n) else n
        val mask=(root.optInt("mask") and ((1 shl spec.groups)-1)).coerceAtLeast(1)
        Stage(List(spec.groups){ i ->
            if(tracks!=null && i>=tracks.length()) return@List defaults.tracks[i]
            val o=tracks?.getJSONObject(i)?:root
            val a=o.getJSONArray("score")
            require(a.length()>0)
            Track(o.optBoolean("enabled",mask and (1 shl i)!=0),Effect.valueOf(o.getString("effect")),
                color(o.getInt("paint")),o.getInt("level"),o.getInt("bpm"),o.getBoolean("reverse"),
                List(a.length()){ k ->
                    val row=a.getJSONArray(k)
                    val size=row.length()-2
                    val offset=if(tracks==null)i else 0
                    Cue(if(offset<size)color(row.getInt(offset)) else 0,row.getInt(size).coerceAtLeast(1),row.getInt(size+1)==1)
                })
        },root.getInt("sense"),root.getInt("decay"))
    }.getOrDefault(defaults)
}
