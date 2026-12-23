// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.StarPairGeometry
import com.dsh.starpos.astro.apply
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertTrue
import org.junit.Test

class StarPairGeometryTest {
    private fun rot(axis: DoubleArray, deg: Double): Array<DoubleArray> {
        val n = sqrt(axis.sumOf { it * it }); val a = axis.map { it / n }
        val th = Math.toRadians(deg); val c = cos(th); val s = sin(th); val t = 1 - c
        val x = a[0]; val y = a[1]; val z = a[2]
        return arrayOf(
            doubleArrayOf(t * x * x + c, t * x * y - s * z, t * x * z + s * y),
            doubleArrayOf(t * x * y + s * z, t * y * y + c, t * y * z - s * x),
            doubleArrayOf(t * x * z - s * y, t * y * z + s * x, t * z * z + c),
        )
    }

    private fun det(m: Array<DoubleArray>): Double =
        m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1]) -
            m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0]) +
            m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0])

    @Test
    fun `pair consensus recovers rotation and rejects outlier`() {
        val trueR = rot(doubleArrayOf(0.3, -0.5, 0.8), 37.0)
        val cams = listOf(
            doubleArrayOf(0.1, 0.2, 0.97), doubleArrayOf(0.8, -0.3, 0.5),
            doubleArrayOf(-0.5, 0.7, 0.5), doubleArrayOf(0.2, -0.9, 0.3),
            doubleArrayOf(-0.7, -0.2, 0.68), doubleArrayOf(0.6, 0.6, -0.5),
        ).map { v -> val n = sqrt(v.sumOf { it * it }); v.map { it / n }.toDoubleArray() }
        val skys = cams.map { apply(trueR, it) }
        val residuals = StarPairGeometry.starPairResiduals(cams, skys)
        assertTrue("synthetic pair residuals should be ~0", residuals.maxOf { abs(it.residualArcsec) } < 1.0)
        val sol = StarPairGeometry.consensus(cams, skys, toleranceArcsec = 60.0)
        assertTrue("consensus should exist", sol != null)
        assertTrue("all synthetic stars supported", sol!!.support == cams.size)
        val rel = StarPairGeometry.rotationFromStarPair(cams[1], cams[2], skys[1], skys[2])!!
        assertTrue("candidate must be a proper rotation", abs(det(rel) - 1.0) < 1e-9)
        val audit = StarPairGeometry.audit(trueR, cams, skys, toleranceArcsec = 60.0)!!
        assertTrue("audit residual small", audit.rmsArcsec < 1.0)
        assertTrue("audit consensus agrees", audit.consensusDiffDeg < 0.02)
        // 一颗坏星：对应星表向量反向（180°错误），星对候选仍应以 5/6 支持找出正确姿态
        val badSky = skys.toMutableList()
        badSky[4] = skys[4].map { -it }.toDoubleArray()
        val robust = StarPairGeometry.consensus(cams, badSky, toleranceArcsec = 60.0)!!
        assertTrue("bad star should be rejected", robust.support == cams.size - 1)
        val auditBad = StarPairGeometry.audit(trueR, cams, badSky, toleranceArcsec = 60.0)!!
        assertTrue("bad pair residual should be visible", auditBad.maxAbsArcsec > 100000.0)
    }
}
