// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.android.StarVerticalTool
import com.dsh.starpos.astro.SyntheticScene
import com.dsh.starpos.core.DemoRunner
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.FrameMeta
import com.dsh.starpos.field.GnssRow
import com.dsh.starpos.field.StarVertical
import com.dsh.starpos.field.SyntheticSession
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 合成校准沙盘：没有天空/手机时，用已知真值的合成包验证校准链路。
 *
 * 覆盖：
 *  - SyntheticSession 注入已知外参 + 星垂后，实际 FieldAnalyzer 解算；
 *  - 网络 GNSS 不能当真值；
 *  - 帧时间优先使用 utcExposureMidMs；
 *  - 星垂自动写入安全闸的纯逻辑。
 */
class SyntheticCalibrationSandboxTest {

    private fun tempDir(): File = File.createTempFile("starpos-sandbox-", "").apply {
        delete(); mkdirs()
    }

    private fun deg(v: Double) = Math.toRadians(v)

    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        return if (s.isEmpty()) Double.NaN else s[s.size / 2]
    }

    @Test
    fun `known extrinsic and star vertical are recovered on synthetic package`() {
        // 其它测试会修改 FieldAnalyzer 的全局零偏/map；沙盘必须从干净状态开始。
        val oldBias = FieldAnalyzer.accelBias
        val oldMap = FieldAnalyzer.accelMap
        FieldAnalyzer.accelBias = null
        FieldAnalyzer.accelMap = null
        try {
        val scene = DemoRunner.defaultScenes()[0]
        val ext = ExtrinsicConfig(
            rx = deg(1.2), ry = deg(-0.8), rz = deg(0.5),
            note = "sandbox-known-extrinsic", source = "sandbox",
        )
        val sv = StarVertical(
            doubleArrayOf(deg(0.4), deg(-0.3), deg(0.2)),
            note = "sandbox-known-star-vertical", source = "sandbox",
        )
        val dir = File(tempDir(), "session").apply { mkdirs() }
        val zip = SyntheticSession.build(
            dir, Fixtures.catalog, scene,
            frameCount = 3, gravityNoiseDeg = 0.03,
            truthExtrinsic = ext, truthStarVertical = sv,
        )
        assertTrue(zip.isFile)
        BundleReader.open(zip).use { reader ->
            val withCalib = FieldAnalyzer.analyze(reader, Fixtures.catalog, ext, sv)
            val without = FieldAnalyzer.analyze(reader, Fixtures.catalog, null, null)
            val withErrors = withCalib.frames.mapNotNull { it.truthErrorKm }
            val withoutErrors = without.frames.mapNotNull { it.truthErrorKm }
            println("sandbox withCalib frames=${withCalib.frames.size} errors=$withErrors")
            println("sandbox without frames=${without.frames.size} errors=$withoutErrors")
            withCalib.findings.filter { it.startsWith("多帧融合") }.forEach { println(it) }
            assertTrue("with calibration should have fixes", withErrors.isNotEmpty())
            assertTrue("corrected median should be T1-ish, got=${median(withErrors)}", median(withErrors) <= 50.0)
            assertTrue("correction should improve over uncorrected", median(withErrors) < median(withoutErrors))
            assertTrue(
                "fusion path must run when >=2 frames solved",
                withCalib.findings.any { it.startsWith("多帧融合：") },
            )
        }
        } finally {
            FieldAnalyzer.accelBias = oldBias
            FieldAnalyzer.accelMap = oldMap
        }
    }

    @Test
    fun `network and last-known GNSS cannot be truth`() {
        val net = GnssRow(1000L, 30.0, 120.0, 0.0, 25.0, "network")
        val gps = GnssRow(1000L, 31.0, 121.0, 10.0, 8.0, "gps")
        val seed = GnssRow(1000L, 0.0, 0.0, 0.0, 1.0, "gps:last-known")
        val synthetic = GnssRow(1000L, 31.2, 121.4, 5.0, 6.0, "synthetic")
        assertEquals(false, net.trusted)
        assertEquals(false, seed.trusted)
        assertEquals(true, gps.trusted)
        assertEquals(true, synthetic.trusted)
        assertEquals(gps, FieldAnalyzer.pickTruth(net, listOf(net, gps, seed)))
        assertNull(FieldAnalyzer.pickTruth(net, listOf(net, seed)))
        assertEquals(synthetic, FieldAnalyzer.pickTruth(synthetic, listOf(net)))
    }

    @Test
    fun `frame time prefers corrected exposure midpoint and falls back to wall clock`() {
        fun meta(mid: Long, wall: Long, offset: Long, source: String) = FrameMeta(
            index = 0,
            sensorTimestampNs = 5_000_000_000L,
            elapsedRealtimeNs = 5_000_000_000L,
            wallClockUtcMs = wall,
            exposureNs = 500_000_000L,
            iso = 800,
            focalLengthMm = 4.3,
            focusDistanceDiopters = 0.0,
            zoomRatio = 1.0,
            width = 1024,
            height = 768,
            bitDepth = 16,
            source = "raw16",
            oisEnabled = false,
            awbMode = 0,
            frameDurationNs = 33_000_000L,
            utcExposureStartMs = if (mid > 0) mid - 250 else 0,
            utcExposureMidMs = mid,
            utcOffsetMs = offset,
            timeSource = source,
        )
        assertEquals(9_000L, meta(9_000L, 8_600L, 400L, "ntp").utcMs)
        assertEquals(8_600L, meta(0L, 8_600L, 400L, "system").utcMs)
    }

    @Test
    fun `star vertical automatic safety gate`() {
        assertTrue(StarVerticalTool.safetyReasons(8, 2, 0.5, 0.8).isEmpty())
        assertTrue(StarVerticalTool.safetyReasons(5, 1, 0.5, 0.8).any { it.contains("帧数不足") })
        assertTrue(StarVerticalTool.safetyReasons(8, 1, 0.5, 0.8).any { it.contains("会话不足") })
        assertTrue(StarVerticalTool.safetyReasons(8, 2, 1.2, 0.8).any { it.contains("RMS") })
        assertTrue(StarVerticalTool.safetyReasons(8, 2, 0.9, 0.8).any { it.contains("未优于") })
        assertTrue(StarVerticalTool.safetyReasons(8, 2, 0.8, 0.8).isEmpty())
    }

    @Test
    fun `extrinsic gate compares mapping not raw rx`() {
        val current = ExtrinsicConfig(0.0, 0.0, 0.0)
        val small = ExtrinsicConfig(deg(1.0), deg(1.0), deg(1.0))
        val large = ExtrinsicConfig(deg(1.0), deg(1.0), deg(4.0))
        assertTrue(current.maxMappingDiffDeg(small) < 3.0)
        assertTrue(current.maxMappingDiffDeg(large) > 3.0)
        assertNotNull(current.fingerprint())
    }
}
