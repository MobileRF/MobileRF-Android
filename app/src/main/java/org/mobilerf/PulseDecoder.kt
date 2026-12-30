package org.mobilerf

import kotlin.math.abs

// Reassemble edge durations across BLE notifications. Physical bit order is
// undone only after a frame boundary. Invalid or incomplete frames stay raw.
internal class PulseDecoder(val spec:Show,val emit:(Mark)->Unit){
    private var start=0L
    private var high=0
    private val bits=StringBuilder()
    private var half=-1
    private var end=false
    private val tick=spec.pairs[0][0]*(if(spec.code==3)2 else 1)
    fun reset(){high=0;bits.clear();half=-1;end=false}
    private fun finish(){
        if(bits.length==spec.bitCount){
            val h=spec.fromAir(bits.toString())
            if(spec.decode(h)!=null)emit(Mark(start,h))
        }
        reset()
    }
    private fun bit(v:Int,t:Long){
        if(bits.isEmpty())start=t
        bits.append(if(v==1)'1' else '0')
        if(bits.length==spec.bitCount){
            if(spec.stop)end=true else finish()
        }
    }
    fun edge(width:Int,t:Long){
        if(spec.code<2){
            if(width>0){ if(high!=0)reset();high=width;return }
            if(high==0)return
            val a=high;high=0
            val z=-width
            if(end){
                val p=spec.pairs[2]
                if(abs(a-p[0])<=p[0]/4 && z>=p[1]/2)finish() else reset()
                return
            }
            val finalGap=bits.length+1==spec.bitCount && !spec.stop
            var score=Double.MAX_VALUE
            var match=-1
            for(i in 0..1){
                val p=spec.pairs[i]
                val total=if(spec.period==0)p.sum() else (spec.period+500)/1000
                val diff=abs(a-p[0])
                val extra=if(finalGap)maxOf(0,total-a-z) else abs(a+z-total)
                val distance=(diff*2+extra).toDouble()
                if(diff<=maxOf(6,p[0]*45/100) && extra<=total*16/100 && distance<score){
                    score=distance;match=i
                }
            }
            if(match<0)reset() else bit(match,t-a)
            return
        }
        val level=if(width>0)1 else 0
        val d=abs(width)
        val remaining=(spec.bitCount-bits.length)*(if(spec.code==2)2 else 1)-(if(half>=0)1 else 0)
        val n=minOf((d+tick/2)/tick,remaining)
        val residual=d-n*tick
        if(n>0 && (abs(residual)<=tick/3 || n==remaining && residual>=0)){
            repeat(n){i->
                if(spec.code==3)bit(level,t+i*tick)
                else if(half<0)half=level
                else{
                    if(half==level){reset();return}
                    val v=half;half=-1;bit(v,t+(i-1)*tick)
                }
            }
        }else if(!end){reset();return}
        if(end){
            if(level==1)high=residual
            else if(high!=0){
                if(abs(high-spec.pairs[2][0])<=spec.pairs[2][0]/4 && d>=spec.pairs[2][1]/2)finish() else reset()
            }
        }
    }
}
