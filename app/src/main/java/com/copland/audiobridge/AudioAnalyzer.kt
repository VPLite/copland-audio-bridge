package com.copland.audiobridge

import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lightweight PCM -> {level, bass, mid, high, wave} analyzer tuned for 05-copland-clock.owl.
 */
class AudioAnalyzer(
    private val sampleRate: Int = 44100,
    private val fftSize: Int = 1024,
    private val wavePoints: Int = 64
) {
    private val window = DoubleArray(fftSize) { i ->
        0.5 * (1.0 - cos(2.0 * Math.PI * i / (fftSize - 1)))
    }
    private val re = DoubleArray(fftSize)
    private val im = DoubleArray(fftSize)
    private val wave = DoubleArray(wavePoints)
    private val sb = StringBuilder(512)

    private var smoothLevel = 0.0
    private var smoothBass = 0.0
    private var smoothMid = 0.0
    private var smoothHigh = 0.0

    @Volatile
    var lastLevel: Float = 0f
        private set

    @Volatile
    var lastBass: Float = 0f
        private set

    @Volatile
    var lastMid: Float = 0f
        private set

    @Volatile
    var lastHigh: Float = 0f
        private set

    private val bassStart = hzToBin(40.0)
    private val bassEnd = hzToBin(250.0)
    private val midEnd = hzToBin(2500.0)
    private val highEnd = hzToBin(12000.0)

    fun process(pcm: ShortArray, count: Int) {
        val usable = min(count, fftSize)
        var sumSq = 0.0

        for (i in 0 until fftSize) {
            val s = if (i < usable) pcm[i] / 32768.0 else 0.0
            sumSq += s * s
            re[i] = s * window[i]
            im[i] = 0.0
        }

        // Peak-preserving downsample for a responsive oscilloscope line.
        val bucket = maxOf(1, usable / wavePoints)
        for (p in 0 until wavePoints) {
            val start = p * bucket
            val end = min(usable, start + bucket)
            var peak = 0.0
            for (i in start until end) {
                val v = pcm[i] / 32768.0
                if (abs(v) > abs(peak)) peak = v
            }
            wave[p] = (peak * 1.4).coerceIn(-1.0, 1.0)
        }

        fftInPlace(re, im)

        val norm = 4.0 / fftSize // accounts for FFT N/2 scaling and Hann coherent gain (~0.5)
        val rawLevel = (sqrt(sumSq / maxOf(1, usable)) * 2.2).coerceIn(0.0, 1.2)
        val rawBass = (bandEnergy(bassStart, bassEnd) * norm * 2.4).coerceIn(0.0, 1.2)
        val rawMid = (bandEnergy(bassEnd + 1, midEnd) * norm * 4.2).coerceIn(0.0, 1.2)
        val rawHigh = (bandEnergy(midEnd + 1, highEnd) * norm * 8.0).coerceIn(0.0, 1.2)

        smoothLevel = smooth(smoothLevel, rawLevel)
        smoothBass = smooth(smoothBass, rawBass)
        smoothMid = smooth(smoothMid, rawMid)
        smoothHigh = smooth(smoothHigh, rawHigh)

        lastLevel = smoothLevel.toFloat()
        lastBass = smoothBass.toFloat()
        lastMid = smoothMid.toFloat()
        lastHigh = smoothHigh.toFloat()
    }

    /** Silence: the next music starts from zero. */
    fun reset() {
        smoothLevel = 0.0
        smoothBass = 0.0
        smoothMid = 0.0
        smoothHigh = 0.0
        lastLevel = 0f
        lastBass = 0f
        lastMid = 0f
        lastHigh = 0f
        wave.fill(0.0)
    }

    /** The message for the widget. About 70 numbers are formatted, so call it only when somebody listens. */
    fun toJson(): String {
        sb.setLength(0)
        sb.append("{\"level\":")
        sb.append(fmt(smoothLevel))
        sb.append(",\"bass\":")
        sb.append(fmt(smoothBass))
        sb.append(",\"mid\":")
        sb.append(fmt(smoothMid))
        sb.append(",\"high\":")
        sb.append(fmt(smoothHigh))
        sb.append(",\"wave\":[")
        for (i in 0 until wavePoints) {
            if (i > 0) sb.append(',')
            sb.append(fmt(wave[i]))
        }
        sb.append("]}")
        return sb.toString()
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.3f", v)

    private fun smooth(prev: Double, target: Double): Double {
        val alpha = if (target > prev) 0.55 else 0.18 // fast attack, smooth release
        return prev + (target - prev) * alpha
    }

    private fun hzToBin(hz: Double): Int {
        return ((hz * fftSize) / sampleRate).toInt().coerceIn(1, fftSize / 2 - 1)
    }

    private fun bandEnergy(fromBin: Int, toBin: Int): Double {
        if (toBin < fromBin) return 0.0
        var sum = 0.0
        var n = 0
        for (k in fromBin..toBin) {
            val mag = hypot(re[k], im[k])
            sum += mag * mag
            n++
        }
        return if (n > 0) sqrt(sum / n) else 0.0
    }

    private fun fftInPlace(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val ang = -2.0 * Math.PI / len
            val wlenRe = cos(ang)
            val wlenIm = sin(ang)
            val half = len shr 1
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until half) {
                    val idx1 = i + k
                    val idx2 = idx1 + half
                    val uRe = re[idx1]
                    val uIm = im[idx1]
                    val vRe = re[idx2] * wRe - im[idx2] * wIm
                    val vIm = re[idx2] * wIm + im[idx2] * wRe
                    re[idx1] = uRe + vRe
                    im[idx1] = uIm + vIm
                    re[idx2] = uRe - vRe
                    im[idx2] = uIm - vIm
                    val nextWRe = wRe * wlenRe - wIm * wlenIm
                    wIm = wRe * wlenIm + wIm * wlenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }
}
