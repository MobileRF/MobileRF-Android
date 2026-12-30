package org.mobilerf

import android.media.audiofx.Visualizer
import android.os.SystemClock.elapsedRealtime
import androidx.compose.runtime.*
import kotlinx.coroutines.*

internal class StageOutput {
    @Volatile var packet:String?=null
    @Volatile var updated=0L
    var playing by mutableStateOf(false)
    var pulse by mutableFloatStateOf(0f)
    var audioStatus by mutableStateOf("")
    var sensitivity=5
    var decay=320

    suspend fun listen() {
        var vis:Visualizer?=null
        try {
            val v=Visualizer(0)
            vis=v
            check(v.setCaptureSize(Visualizer.getCaptureSizeRange().last())==0)
            check(v.setScalingMode(Visualizer.SCALING_MODE_AS_PLAYED)==0)
            check(v.setEnabled(true)==0)
            val data=ByteArray(v.captureSize)
            val meter=BeatMeter()
            while(currentCoroutineContext().isActive) {
                check(v.getWaveForm(data)==0)
                val now=elapsedRealtime()
                pulse=meter.sample(data,now,sensitivity,decay)
                audioStatus=if(now-meter.audible<1200) "正在跟随媒体节奏" else "等待媒体声音 · 请先播放音乐并调高媒体音量"
                delay(22)
            }
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { audioStatus="无法读取系统混音，请尝试节拍模式" }
        finally { vis?.release(); pulse=0f }
    }
}
