// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.DeviceFrame
import com.dsh.starpos.astro.GravityEstimator
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.apply
import com.dsh.starpos.field.FrameMeta
import com.dsh.starpos.field.GravityWindow
import com.dsh.starpos.field.ImuRow
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Test

class GravityWindowTest {
    @Test
    fun `midpoint window gyro compensation tracks rotating gravity`() {
        val start = 1_000_000_000L
        val exposure = 500_000_000L
        val omega = 0.04 // rad/s around device x
        val rows = ArrayList<ImuRow>()
        var t = -750_000_000L
        while (t <= 1_000_000_000L) {
            val sec = t * 1e-9
            val th = omega * sec
            rows.add(ImuRow(start + t, 0.0, sin(th), cos(th), omega, 0.0, 0.0))
            t += 10_000_000L
        }
        val meta = FrameMeta(
            index = 0, sensorTimestampNs = start, elapsedRealtimeNs = start, wallClockUtcMs = 0,
            exposureNs = exposure, iso = 1600, focalLengthMm = 0.0, focusDistanceDiopters = 0.0,
            zoomRatio = 1.0, width = 2048, height = 1536, bitDepth = 16, source = "raw16",
            oisEnabled = false, awbMode = 0, frameDurationNs = exposure,
        )
        val est = GravityWindow.estimate(rows, meta, 90, null, null)!!
        val midSec = exposure * 0.5e-9
        val expectedDev = doubleArrayOf(0.0, sin(omega * midSec), cos(omega * midSec))
        val mdev = DeviceFrame.deviceToCameraRear(90)
        val expectedCam = V.unit(apply(mdev, expectedDev))
        val errCompDeg = Math.toDegrees(V.angle(est.upCam, expectedCam))
        // 旧实现：窗口中心在曝光开始，不做陀螺补偿
        val near = rows.filter { kotlin.math.abs(it.tNs - start) <= 750_000_000L }
        val old = GravityEstimator.estimate(
            near.map { doubleArrayOf(it.ax, it.ay, it.az) },
            near.map { kotlin.math.sqrt(it.gx * it.gx + it.gy * it.gy + it.gz * it.gz) },
            mdev,
        )
        val errOldDeg = Math.toDegrees(V.angle(old.upCam, expectedCam))
        println("GRAVITY_WIN compErr=%.4f° oldErr=%.4f°".format(errCompDeg, errOldDeg))
        assertTrue("补偿后应接近曝光中点天顶，实际 $errCompDeg", errCompDeg < 0.05)
        assertTrue("应优于旧窗口，旧 $errOldDeg", errCompDeg < errOldDeg * 0.5)
    }
}
