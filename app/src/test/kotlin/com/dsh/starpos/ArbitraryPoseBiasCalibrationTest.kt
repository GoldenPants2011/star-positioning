// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos

import com.dsh.starpos.field.ArbitraryPoseBiasCalibration
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArbitraryPoseBiasCalibrationTest {
    private val trueBias = doubleArrayOf(0.248421342306816, -0.1919981363523125, 0.01138275957788585)
    private val g = 9.7923

    private fun u(x: Double, y: Double, z: Double): DoubleArray {
        val n = sqrt(x * x + y * y + z * z)
        return doubleArrayOf(x / n, y / n, z / n)
    }

    private val tiltedDirections = listOf(
        u(0.13, -0.07, 0.99), u(-0.11, 0.10, -0.99),
        u(0.98, 0.12, 0.15), u(-0.96, -0.18, -0.12),
        u(0.07, 0.99, 0.10), u(-0.10, -0.98, 0.17),
        u(0.71, 0.65, 0.27), u(-0.62, 0.56, -0.55),
        u(0.33, -0.71, 0.62), u(-0.56, -0.42, 0.71),
        u(0.44, 0.15, -0.88), u(-0.75, 0.62, -0.22),
    )

    @Test
    fun `recovers bias and g from arbitrary tilted orientations without level table`() {
        val samples = tiltedDirections.map { u -> doubleArrayOf(
            trueBias[0] + g * u[0], trueBias[1] + g * u[1], trueBias[2] + g * u[2],
        ) }
        val r = ArbitraryPoseBiasCalibration.solve(samples)
        assertNotNull(r)
        r!!
        println("ARBITRARY_SYNTH bias=${r.bias.toList()} g=${r.g} rms=${r.rmsMps2} maxRes=${r.maxResidualMps2} warnings=${r.warnings}")
        for (i in 0..2) assertTrue("bias[$i] mismatch ${r.bias[i]} vs ${trueBias[i]}", abs(r.bias[i] - trueBias[i]) < 1e-5)
        assertTrue("g mismatch ${r.g} vs $g", abs(r.g - g) < 1e-5)
        assertTrue("rms too high ${r.rmsMps2}", r.rmsMps2 < 1e-4)
        assertTrue("should converge", r.converged)
        assertTrue("perfect arbitrary coverage should not warn coverage", r.warnings.none { it.contains("覆盖不足") })
        assertTrue("no pose std warnings expected", r.warnings.none { it.contains("抖动") })
        assertTrue("equivalent tilt should be close to true", abs(r.tiltErrorDeg - Math.toDegrees(kotlin.math.atan(sqrt(trueBias.sumOf { it * it }) / g))) < 0.01)
    }

    @Test
    fun `recovers recorded old bias plus small noise`() {
        val noise = 0.002
        val samples = tiltedDirections.mapIndexed { idx, u ->
            doubleArrayOf(
                trueBias[0] + g * u[0] + noise * kotlin.math.sin(idx * 1.3),
                trueBias[1] + g * u[1] + noise * kotlin.math.cos(idx * 0.7),
                trueBias[2] + g * u[2] + noise * kotlin.math.sin(idx * 2.1 + 0.4),
            )
        }
        val r = ArbitraryPoseBiasCalibration.solve(samples)
        assertNotNull(r)
        r!!
        val mg = 9.80665 / 1000.0
        println("ARBITRARY_NOISY biasMg=${r.bias.map { it / mg }} g=${r.g} rms=${r.rmsMps2} tilt=${r.tiltErrorDeg}° warnings=${r.warnings}")
        for (i in 0..2) assertTrue("noisy bias[$i] off by ${(r.bias[i] - trueBias[i]) / mg} mg", abs(r.bias[i] - trueBias[i]) / mg < 1.0)
        assertTrue("noisy g too far", abs(r.g - g) < 0.05)
        assertTrue("noisy rms unexpectedly high", r.rmsMps2 < 0.01)
    }

    @Test
    fun `fewer than six poses rejected`() {
        val samples = tiltedDirections.take(5).map { u -> doubleArrayOf(trueBias[0] + g * u[0], trueBias[1] + g * u[1], trueBias[2] + g * u[2]) }
        assertNull(ArbitraryPoseBiasCalibration.solve(samples))
    }

    @Test
    fun `near coplanar orientations trigger coverage warning`() {
        val samples = (0 until 10).map { k ->
            val a = Math.PI * 2.0 * k / 10.0
            // 全部姿态的 z 只做很小变化：近似共面，z 方向零偏不可观测/病态。
            val z = if (k % 2 == 0) 0.02 else -0.02
            val n = sqrt(kotlin.math.cos(a) * kotlin.math.cos(a) + kotlin.math.sin(a) * kotlin.math.sin(a) + z * z)
            val u = doubleArrayOf(kotlin.math.cos(a) / n, kotlin.math.sin(a) / n, z / n)
            doubleArrayOf(trueBias[0] + g * u[0], trueBias[1] + g * u[1], trueBias[2] + g * u[2])
        }
        val r = ArbitraryPoseBiasCalibration.solve(samples)
        println("ARBITRARY_COPLANAR result=${r?.bias?.toList()} warnings=${r?.warnings}")
        assertTrue("coplanar coverage should be flagged", r == null || r.warnings.any { it.contains("覆盖不足") })
    }

    @Test
    fun `large pose std is reported`() {
        val samples = tiltedDirections.take(8).map { u -> doubleArrayOf(trueBias[0] + g * u[0], trueBias[1] + g * u[1], trueBias[2] + g * u[2]) }
        val r = ArbitraryPoseBiasCalibration.solve(samples, List(8) { 0.15 })
        assertNotNull(r)
        assertTrue(r!!.warnings.any { it.contains("抖动") })
    }
}
