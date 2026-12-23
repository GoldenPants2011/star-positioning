// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos.astro.ephemeris

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos

/** 最小 NAIF DAF/SPK Type2 Chebyshev 读取器（独立实现；仅支持 DE440s 用到的 Type2）。 */
class SpkReader(private val bytes: ByteArray) {
    data class Seg(
        val center: Int, val target: Int, val startSecond: Double, val endSecond: Double,
        val startWord: Int, val endWord: Int,
        val init: Double, val intlen: Double, val rsize: Int, val n: Int,
    )
    private val b: ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val segments: List<Seg>
    private val map: Map<Pair<Int, Int>, Seg>

    init {
        val fward = b.getInt(76)
        val list = ArrayList<Seg>()
        var rec = fward
        var guard = 0
        while (rec != 0 && guard++ < 100) {
            val base = (rec - 1) * 1024
            val next = b.getDouble(base).toInt()
            val nsum = b.getDouble(base + 16).toInt()
            for (i in 0 until nsum) {
                val p = base + 24 + i * 40
                val s0 = b.getDouble(p); val s1 = b.getDouble(p + 8)
                val target = b.getInt(p + 16); val center = b.getInt(p + 20)
                val type = b.getInt(p + 28)
                if (type != 2) continue
                val startWord = b.getInt(p + 32); val endWord = b.getInt(p + 36)
                val h = (endWord - 4) * 8
                val init = b.getDouble(h); val intlen = b.getDouble(h + 8)
                val rsize = b.getDouble(h + 16).toInt(); val n = b.getDouble(h + 24).toInt()
                list.add(Seg(center, target, s0, s1, startWord, endWord, init, intlen, rsize, n))
            }
            rec = next
        }
        segments = list
        map = list.associateBy { it.center to it.target }
    }

    fun has(center: Int, target: Int) = map.containsKey(center to target)

    fun compute(center: Int, target: Int, tdbSec: Double): DoubleArray {
        val seg = map[center to target] ?: error("DE440s 缺少段 ($center→$target)")
        if (tdbSec < seg.startSecond - 1e-3 || tdbSec > seg.endSecond + 1e-3) error("DE440s 时间超出覆盖范围")
        var idx = ((tdbSec - seg.init) / seg.intlen).toInt().coerceIn(0, seg.n - 1)
        val recBytes = (seg.startWord - 1) * 8 + idx * seg.rsize * 8
        val mid = b.getDouble(recBytes); val rad = b.getDouble(recBytes + 8)
        val ncoef = (seg.rsize - 2) / 3
        val t = ((tdbSec - mid) / rad).coerceIn(-1.0, 1.0)
        val out = DoubleArray(3)
        // Clenshaw/T recurrence
        var t0 = 1.0; var t1 = t
        for (k in 0 until ncoef) {
            val tk = if (k == 0) 1.0 else if (k == 1) t else 2 * t * t1 - t0
            if (k >= 2) { t0 = t1; t1 = tk }
            // 记录内系数按分量平面存放：全部 X 系数、全部 Y 系数、全部 Z 系数
            val base = recBytes + 16
            out[0] += b.getDouble(base + k * 8) * tk
            out[1] += b.getDouble(base + ncoef * 8 + k * 8) * tk
            out[2] += b.getDouble(base + 2 * ncoef * 8 + k * 8) * tk
        }
        return out
    }
}
