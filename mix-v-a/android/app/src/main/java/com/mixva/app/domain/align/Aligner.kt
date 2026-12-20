package com.mixva.app.domain.align

import kotlin.math.sqrt

object Aligner {
    /**
     * 返回 lag：满足 ref[i] ≈ mic[i - lag]；正=内录晚开始。
     * 只在 [minLag, maxLag] 内找峰，并要求重叠长度不小于 [minOverlap]，
     * 避免短重叠区的偶然高相关被当成峰值。
     */
    fun bestLagSamples(
        ref: DoubleArray,
        mic: DoubleArray,
        minLag: Int,
        maxLag: Int,
        minOverlap: Int
    ): Int {
        if (ref.isEmpty() || mic.isEmpty() || minLag > maxLag) return 0
        val n = nextPow2(ref.size + mic.size)
        val ar = DoubleArray(n); val ai = DoubleArray(n)
        val br = DoubleArray(n); val bi = DoubleArray(n)
        val ma = mean(ref); val mb = mean(mic)
        for (i in ref.indices) ar[i] = ref[i] - ma
        for (i in mic.indices) br[i] = mic[i] - mb
        val prefA = prefixEnergy(ar, ref.size)
        val prefB = prefixEnergy(br, mic.size)
        Fft.fft(ar, ai)
        Fft.fft(br, bi)
        val cr = DoubleArray(n); val ci = DoubleArray(n)
        for (i in 0 until n) {
            cr[i] = ar[i] * br[i] + ai[i] * bi[i]
            ci[i] = ai[i] * br[i] - ar[i] * bi[i]
        }
        Fft.ifft(cr, ci)
        var best = 0; var bestVal = -Double.MAX_VALUE
        for (k in 0 until n) {
            val lag = if (k > n / 2) k - n else k
            if (lag < minLag || lag > maxLag) continue
            val start = maxOf(0, lag)
            val end = minOf(ref.size, mic.size + lag)
            if (end - start < minOverlap || end - start < 32) continue
            val eA = prefA[end] - prefA[start]
            val eB = prefB[end - lag] - prefB[start - lag]
            if (eA <= 0.0 || eB <= 0.0) continue
            val norm = cr[k] / sqrt(eA * eB)
            if (norm > bestVal) { bestVal = norm; best = lag }
        }
        return best
    }

    private fun prefixEnergy(x: DoubleArray, len: Int): DoubleArray {
        val p = DoubleArray(len + 1)
        for (i in 0 until len) p[i + 1] = p[i] + x[i] * x[i]
        return p
    }

    fun bestLagInRange(ref: DoubleArray, mic: DoubleArray, lo: Int, hi: Int): Int {
        val minLag = maxOf(lo, -mic.size + 1)
        val maxLag = minOf(hi, ref.size - 1)
        var best = minLag; var bestVal = -Double.MAX_VALUE
        for (lag in minLag..maxLag) {
            val v = ncc(ref, mic, lag)
            if (v > bestVal) { bestVal = v; best = lag }
        }
        return best
    }

    fun ncc(ref: DoubleArray, mic: DoubleArray, lag: Int): Double {
        val start = maxOf(0, lag)
        val end = minOf(ref.size, mic.size + lag)
        if (end - start < 32) return 0.0
        var sAB = 0.0; var sAA = 0.0; var sBB = 0.0
        for (i in start until end) {
            val x = ref[i]; val y = mic[i - lag]
            sAB += x * y; sAA += x * x; sBB += y * y
        }
        if (sAA == 0.0 || sBB == 0.0) return 0.0
        return (sAB / sqrt(sAA * sBB)).coerceIn(0.0, 1.0)
    }

    fun downsample(x: DoubleArray, factor: Int): DoubleArray {
        val out = DoubleArray(x.size / factor)
        for (i in out.indices) {
            var s = 0.0
            for (k in 0 until factor) s += x[i * factor + k]
            out[i] = s / factor
        }
        return out
    }

    private fun mean(x: DoubleArray): Double = if (x.isEmpty()) 0.0 else x.sum() / x.size

    private fun nextPow2(x: Int): Int {
        var p = 1
        while (p < x) p = p shl 1
        return p
    }
}
