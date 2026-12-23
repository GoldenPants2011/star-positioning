// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.CameraIntrinsics
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.apply
import com.dsh.starpos.astro.transpose
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.PlumbCalibrationSolver
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Test

class PlumbCalibrationSolverTest {
    private fun rot(axis: DoubleArray, deg: Double): Array<DoubleArray> {
        val n = kotlin.math.sqrt(axis.sumOf { it * it }); val a = axis.map { it / n }
        val th = Math.toRadians(deg); val c = cos(th); val s = sin(th); val t = 1 - c
        val x = a[0]; val y = a[1]; val z = a[2]
        return arrayOf(
            doubleArrayOf(t * x * x + c, t * x * y - s * z, t * x * z + s * y),
            doubleArrayOf(t * x * y + s * z, t * y * y + c, t * y * z - s * x),
            doubleArrayOf(t * x * z - s * y, t * y * z + s * x, t * z * z + c),
        )
    }

    private fun clip(vpX: Double, vpY: Double, dx: Double, dy: Double, w: Double, h: Double): Pair<Double, Double>? {
        var lo = -1e9; var hi = 1e9
        for ((p, d, maxV) in listOf(Triple(vpX, dx, w), Triple(vpY, dy, h))) {
            if (kotlin.math.abs(d) < 1e-12) {
                if (p < 0 || p > maxV) return null
            } else {
                val a = (0 - p) / d; val b = (maxV - p) / d
                lo = maxOf(lo, minOf(a, b)); hi = minOf(hi, maxOf(a, b))
            }
        }
        if (hi - lo < 100.0) return null
        return lo to hi
    }

    @Test
    fun `manual tap line fit and vanishing point recover known extrinsic`() {
        val w = 1024; val h = 768
        val intr = CameraIntrinsics(w, h, fx=1500.0, fy=1500.0, cx=512.0, cy=384.0)
        val eTrue = rot(doubleArrayOf(0.4, -0.7, 0.2), 1.8)
        val eT = transpose(eTrue)
        val results = ArrayList<PlumbCalibrationSolver.FrameResult>()
        val ups = listOf(
            doubleArrayOf(0.10, 0.08, 0.99), doubleArrayOf(-0.20, 0.10, 0.97),
            doubleArrayOf(0.05, -0.25, 0.96), doubleArrayOf(0.28, 0.22, 0.93),
            doubleArrayOf(-0.12, -0.18, 0.97),
        )
        for ((idx, upTrueRaw) in ups.withIndex()) {
            val upTrue = V.unit(upTrueRaw)
            val rawUp = V.unit(apply(eT, upTrue)) // E_true * rawUp = upTrue
            val pxVP = intr.fx * upTrue[0] / upTrue[2] + intr.cx
            val pyVP = intr.fy * upTrue[1] / upTrue[2] + intr.cy
            val lum = FloatArray(w * h) { 0.05f }
            val taps = ArrayList<PlumbCalibrationSolver.TapPair>()
            for (deg in listOf(15.0, 105.0)) {
                val a = Math.toRadians(deg); val dx = cos(a); val dy = sin(a)
                val seg = clip(pxVP, pyVP, dx, dy, w.toDouble(), h.toDouble()) ?: error("line no clip")
                val t1 = seg.first + 0.18 * (seg.second - seg.first)
                val t2 = seg.first + 0.82 * (seg.second - seg.first)
                for (s in 0 until (kotlin.math.abs(t2 - t1) * 2).toInt()) {
                    val t = t1 + (t2 - t1) * s / (kotlin.math.abs(t2 - t1) * 2).toInt()
                    for (off in -2..2) {
                        val x = (pxVP + dx * t - dy * off).toInt(); val y = (pyVP + dy * t + dx * off).toInt()
                        if (x in 0 until w && y in 0 until h) lum[y * w + x] = 0.75f
                    }
                }
                taps.add(
                    PlumbCalibrationSolver.TapPair(
                        PlumbCalibrationSolver.Tap(pxVP + dx * t1, pyVP + dy * t1),
                        PlumbCalibrationSolver.Tap(pxVP + dx * t2, pyVP + dy * t2),
                    ),
                )
            }
            val fr = PlumbCalibrationSolver.fitFrame(idx, lum, w, h, intr, rawUp, taps[0], taps[1])
            println("PLUMB_SYN f$idx ok=${fr.ok} l1rms=${fr.line1?.rmsPx} l2rms=${fr.line2?.rmsPx} imuDiff=${fr.imuDiffDeg} note=${fr.note}")
            assertTrue("frame $idx should fit: ${fr.note}", fr.ok)
            results.add(fr)
        }
        val sol = PlumbCalibrationSolver.solve(results, "synthetic plumb")
        assertTrue(sol != null)
        val eFit = sol!!.config.m!!
        val rel = Array(3) { i -> DoubleArray(3) { j -> (0..2).sumOf { eFit[i * 3 + it] * eTrue[j][it] } } }
        val diffDeg = Math.toDegrees(kotlin.math.acos(((rel[0][0] + rel[1][1] + rel[2][2] - 1) / 2).coerceIn(-1.0, 1.0)))
        println("PLUMB_SYN solution angle=${sol.config.angleDeg} rms=${sol.rmsDeg} max=${sol.maxDeg} diffTrue=${diffDeg} safe=${sol.safe}")
        assertTrue("extrinsic within 0.3° of truth, got $diffDeg", diffDeg < 0.3)
        assertTrue("residual should be small, got ${sol.rmsDeg}", sol.rmsDeg < 0.3)
    }
}
