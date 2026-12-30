package org.mobilerf

import kotlin.math.*

internal enum class Effect(val title:String) {
    MUSIC("音乐"), HOLD("常亮"), PULSE("节拍"), BREATHE("呼吸"), CHASE("流水"),
    WAVE("波浪"), PAIRS("单双区"), RAINBOW("彩虹"), SCORE("编排")
}

internal data class Cue(val color:Int,val beats:Int,val fade:Boolean=false)
internal data class Track(
    val enabled:Boolean=true,
    val effect:Effect=Effect.BREATHE,
    val paint:Int=0x3388ff,
    val level:Int=15,
    val bpm:Int=100,
    val reverse:Boolean=false,
    val score:List<Cue> = listOf(Cue(0x3388ff,2,true),Cue(0xff2277,2,true))
)

private val rainbow=listOf(0xf00,0xf70,0xff0,0x0f0,0x0ff,0x00f,0xa0f,0xf07).map(::expand444)

internal data class Stage(val tracks:List<Track>,val sensitivity:Int=5,val decay:Int=320) {
    val music get()=tracks.any { it.enabled && it.effect==Effect.MUSIC }
    fun update(i:Int,track:Track)=copy(tracks=tracks.toMutableList().apply { set(i,track) })
    fun select(mask:Int)=copy(tracks=tracks.mapIndexed { i,v->v.copy(enabled=mask and (1 shl i)!=0) })

    // A shared clock keeps coordinated effects in phase when another track is edited.
    fun colors(ms:Long,pulse:Float=0f):List<Int> {
        val linked=tracks.indices.filter { tracks[it].enabled }.groupBy { tracks[it].effect }
        return tracks.mapIndexed { i,track -> with(track) {
            if(!enabled) return@mapIndexed 0
            val t=ms*bpm/60000.0
            val zones=linked.getValue(effect)
            val index=zones.indexOf(i)
            val z=if(reverse) zones.lastIndex-index else index
            val color=when(effect) {
                Effect.HOLD -> paint
                Effect.MUSIC -> blend(0,paint,pulse.toDouble())
                Effect.PULSE -> if(t%1<0.45) paint else 0
                Effect.BREATHE -> blend(0,paint,(1+cos(PI*t/2))/2)
                Effect.CHASE -> if(t.toLong()%zones.size==z.toLong()) paint else 0
                Effect.WAVE -> blend(0,paint,(1+cos(PI*2*(t/4-z.toDouble()/zones.size)))/2)
                Effect.PAIRS -> if(t.toLong()%2==(i%2).toLong()) paint else 0
                Effect.RAINBOW -> {
                    val p=t+z
                    val k=(p%8).toInt()
                    blend(rainbow[k],rainbow[(k+1)%8],p%1)
                }
                Effect.SCORE -> {
                    var p=t%score.sumOf { it.beats }
                    var k=0
                    while(k<score.lastIndex && p>=score[k].beats) p-=score[k++].beats
                    val c=score[k]
                    if(c.fade) blend(c.color,score[(k+1)%score.size].color,p/c.beats)
                    else c.color
                }
            }
            blend(0,color,level/15.0)
        }}
    }
}

private fun blend(a:Int,b:Int,f:Double):Int {
    var out=0
    for(s in 0..16 step 8) {
        val x=(a shr s) and 255
        val y=(b shr s) and 255
        out=out or ((x+(y-x)*f).roundToInt().coerceIn(0,255) shl s)
    }
    return out
}

// Compare low-band and broadband energy with a moving baseline.
internal class BeatMeter {
    private var floor=0.0
    private var hit=-10000L
    var audible=-10000L
        private set
    fun sample(wave:ByteArray,now:Long,sensitivity:Int,decay:Int):Float {
        val mean=wave.sumOf { it.toInt() and 255 }.toDouble()/wave.size
        var bass=0.0
        var energy=0.0
        for(v in wave) {
            val x=(v.toInt() and 255)-mean
            bass+=0.032*(x-bass)
            energy+=bass*bass+0.04*x*x
        }
        val e=sqrt(energy/wave.size)
        if(e>0.18) audible=now
        if(now-hit>=200 && e>max(0.18,floor*(1.9-sensitivity*0.085))) hit=now
        floor+=0.08*(e-floor)
        return (1f-(now-hit)/decay.toFloat()).coerceIn(0f,1f)
    }
}
