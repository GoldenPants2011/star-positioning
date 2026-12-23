// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.android.StarVerticalTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StarVerticalGateTest {
    @Test
    fun `fit magnitude is degrees not converted twice`() {
        val deg = doubleArrayOf(2.974, -0.034, -4.835)
        val mag = StarVerticalTool.dtMagnitudeDeg(deg)
        assertEquals(5.677, mag, 0.002)
        assertTrue("5.68° must pass 15° gate", mag <= 15.0)
        assertTrue("regression: double conversion would give ~325°", Math.toDegrees(mag) > 300.0)
    }

    private fun eval(median: Double, mean: Double = median) = StarVerticalTool.Eval(
        packages = 2, frames = 12,
        medianWithKm = median, medianWithoutKm = 100.0,
        meanWithKm = mean, meanWithoutKm = 100.0,
    )

    @Test
    fun `position gate rejects aggregate regression`() {
        val r = StarVerticalTool.positionReasons(eval(60.0), eval(75.0))
        assertTrue(r.any { it.contains("定位中位变差") })
        assertTrue(r.any { it.contains("定位均值变差") })
    }

    @Test
    fun `position gate rejects per-package regression even if total improves`() {
        // 模拟联合拟合：Nov 多数包改善把总中位拉低，但 Dec 小误差包从 4.8 变 75 km。
        val current = eval(90.0, 100.0)
        val candidate = eval(60.0, 80.0)
        val perPackage = listOf(
            Triple("session-20261120-034851.zip", 168.0, 107.0),
            Triple("star-cam0-session-20261207-032316.zip", 4.8, 75.0),
        )
        val r = StarVerticalTool.positionReasons(current, candidate, perPackage)
        assertTrue(r.any { it.contains("20261207") && it.contains("变差") })
    }

    @Test
    fun `position gate passes when all packages improve`() {
        val current = eval(90.0, 100.0)
        val candidate = eval(60.0, 70.0)
        val perPackage = listOf(
            Triple("session-20261120-034851.zip", 168.0, 107.0),
            Triple("star-cam0-session-20261207-032316.zip", 4.8, 4.0),
        )
        assertTrue(StarVerticalTool.positionReasons(current, candidate, perPackage).isEmpty())
    }
}
