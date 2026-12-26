// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos

import com.dsh.starpos.astro.V
import com.dsh.starpos.core.BoundedLruCache
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.StarVertical
import com.dsh.starpos.field.ZenithErrorModel
import com.dsh.starpos.ui.ZenithLayout
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZenithErrorModelTest {
    private fun frame(
        idx: Int, errE: Double?, errN: Double? = 0.0,
        relE: Double = 0.0, relN: Double = 0.0,
    ) = ZenithErrorModel.FramePoint(
        frameIndex = idx, utcMs = 1_000L + idx,
        estRaDeg = 180.0 + idx * 0.01, estDecDeg = 30.0,
        trueRaDeg = if (errE != null) 180.0 else null,
        trueDecDeg = if (errE != null) 30.0 else null,
        errorEastArcsec = errE,
        errorNorthArcsec = if (errE != null) errN else null,
        errorArcsec = if (errE != null && errN != null) sqrt(errE * errE + errN * errN) else null,
        relativeEastArcsec = relE, relativeNorthArcsec = relN,
        relativeArcsec = sqrt(relE * relE + relN * relN),
        rmsArcsec = 70.0, matched = 7, gravitySigmaDeg = 0.02, truthErrorKm = 5.0,
    )

    private fun pkg(frames: List<ZenithErrorModel.FramePoint>, gnss: Boolean = true) = ZenithErrorModel.PackageDiagram(
        id = "star-test.zip", fileName = "star-test.zip", gnssAvailable = gnss,
        truthLatDeg = if (gnss) 30.819 else null, truthLonDeg = if (gnss) 120.713 else null,
        truthAccuracyM = if (gnss) 3.8 else null, frames = frames, skippedFrames = 0,
        notes = emptyList(),
    )

    @Test
    fun `zenith tod and tangent offsets obey spherical geometry`() {
        val lat = 30.81912346
        val lon = 120.71302890
        val gast = 1.234567
        val z = ZenithErrorModel.zenithTod(lat, lon, gast)
        assertEquals(1.0, V.norm(z), 1e-12)
        val (ra, dec) = ZenithErrorModel.raDecDeg(z)
        assertEquals(Math.toDegrees(gast) + lon, ra, 1e-9)
        assertEquals(lat, dec, 1e-9)
        // 同一点→误差为0；向“北”平移小量角度：应得到几乎纯 +north 偏移
        val eps = 10.0 // arcsec
        val zNorth = ZenithErrorModel.zenithTod(lat + eps / 3600.0, lon, gast)
        val off = ZenithErrorModel.tangentArcsec(z, zNorth)
        assertEquals(0.0, off[0], 0.02)
        assertEquals(eps, off[1], 0.02)
        assertTrue(abs(ZenithErrorModel.angleArcsec(z, zNorth) - eps) < 0.02)
        // 任意目标：切平面分量幅值≈精确夹角（小角度）
        val target = doubleArrayOf(z[0] + 0.001, z[1] - 0.0005, z[2] + 0.0008)
        val e = ZenithErrorModel.tangentArcsec(z, target)
        val ang = ZenithErrorModel.angleArcsec(z, target)
        assertTrue(abs(sqrt(e[0] * e[0] + e[1] * e[1]) - ang) < 0.05)
        // 绕赤轴旋转 dGast 等价于把拍摄时刻的 GAST 换成 gast+dGast（用于多帧归算到首帧参考）
        val dGast = 0.271828
        val zLater = ZenithErrorModel.zenithTod(lat, lon, gast + dGast)
        val zRot = ZenithErrorModel.rotateRaTod(z, dGast)
        val diff = ZenithErrorModel.angleArcsec(zLater, zRot)
        assertTrue("rotateRaTod mismatch $diff arcsec", diff < 1e-6)
    }

    @Test
    fun `per-frame pages clamp to valid frame`() {
        val frames = (1..12).map { frame(it, 10.0 * it) }
        val p = pkg(frames)
        assertEquals(12, p.pageCount())
        assertEquals(1, p.frameAt(0)?.frameIndex)
        assertEquals(7, p.frameAt(6)?.frameIndex)
        assertEquals(12, p.frameAt(11)?.frameIndex)
        assertEquals(12, p.frameAt(99)?.frameIndex)
        assertEquals(1, p.frameAt(-1)?.frameIndex)
        val empty = pkg(emptyList())
        assertEquals(1, empty.pageCount())
        assertNull(empty.frameAt(0))
    }

    @Test
    fun `absolute error stats and csv when gnss available`() {
        val p = pkg(listOf(frame(0, 3.0, 4.0), frame(1, 6.0, 8.0)))
        assertEquals(10.0, p.maxMagnitudeArcsec(), 1e-9)
        assertEquals(7.5, p.meanMagnitudeArcsec(), 1e-9)
        assertEquals(sqrt((25.0 + 100.0) / 2.0), p.rmsOfErrorsArcsec(), 1e-9)
        val csv = ZenithErrorModel.csv(p)
        val lines = csv.trim().lines()
        assertEquals(3, lines.size)
        assertTrue(lines[0].startsWith("package,frame,utc_ms,mode,est_ra_deg"))
        assertTrue(lines[1].contains("star-test.zip,0,1000,gnss_truth"))
        assertTrue(lines[1].contains("3.0000,4.0000,5.0000"))
        assertTrue(lines[2].contains("6.0000,8.0000,10.0000"))
    }

    @Test
    fun `no gnss omits absolute error and marks relative dispersion only`() {
        val p = pkg(listOf(frame(0, null, relE = 1.0, relN = 2.0), frame(1, null, relE = -1.0, relN = 0.0)), gnss = false)
        assertNull(p.frames[0].errorArcsec)
        assertNull(p.frames[0].errorEastArcsec)
        assertNull(p.frames[0].trueRaDeg)
        assertEquals(sqrt(5.0), p.frames[0].relativeArcsec, 1e-9)
        assertEquals(sqrt(5.0), p.maxMagnitudeArcsec(), 1e-9)
        val csv = ZenithErrorModel.csv(p)
        val row = csv.trim().lines()[1].split(",")
        assertEquals("relative_dispersion_only", row[3])
        // error_east/north/arcsec 三列必须为空（不是伪造 0）
        assertEquals("", row[8]); assertEquals("", row[9]); assertEquals("", row[10])
        assertEquals("1.0000", row[11]); assertEquals("2.0000", row[12])
        assertFalse(csv.contains("gnss_truth"))
    }

    @Test
    fun `nice arcsec range is symmetric nice step and at least one arcsec`() {
        assertEquals(1.0, ZenithErrorModel.niceArcsecRange(0.0), 1e-12)
        assertEquals(2.0, ZenithErrorModel.niceArcsecRange(1.1), 1e-12)
        assertEquals(5.0, ZenithErrorModel.niceArcsecRange(2.1), 1e-12)
        assertEquals(50.0, ZenithErrorModel.niceArcsecRange(40.0), 1e-12)
        assertEquals(200.0, ZenithErrorModel.niceArcsecRange(150.0), 1e-12)
    }

    @Test
    fun `fullscreen layouts match portrait and landscape phone orientations`() {
        assertEquals(1080, ZenithLayout.FULL_PORTRAIT.pixelWidth)
        assertEquals(2400, ZenithLayout.FULL_PORTRAIT.pixelHeight)
        assertEquals(2400, ZenithLayout.FULL_LANDSCAPE.pixelWidth)
        assertEquals(1080, ZenithLayout.FULL_LANDSCAPE.pixelHeight)
        assertTrue(ZenithLayout.FULL_PORTRAIT.pixelWidth * ZenithLayout.FULL_PORTRAIT.pixelHeight >
            ZenithLayout.STANDARD.pixelWidth * ZenithLayout.STANDARD.pixelHeight)
        assertEquals("fullLandscape", ZenithLayout.FULL_LANDSCAPE.key)
        assertEquals("standard", ZenithLayout.STANDARD.key)
    }

    @Test
    fun `bounded lru evicts least recently used and refreshes on get`() {
        val c = BoundedLruCache<String, Int>(2)
        c.put("a", 1); c.put("b", 2)
        assertEquals(1, c.get("a")) // a becomes most recent
        c.put("c", 3)
        assertNull(c.get("b"))
        assertEquals(1, c.get("a")); assertEquals(3, c.get("c"))
        assertEquals(2, c.size())
        c.put("a", 9) // replace not grow
        assertEquals(2, c.size()); assertEquals(9, c.get("a"))
        c.clear(); assertEquals(0, c.size())
    }

    @Test
    fun `real star package yields usable estimated zenith and gnss truth`() {
        val root = File("..").absoluteFile
        val zip = File(root, "field-inbox/new-20261222/star-cam0-session-20261222-005013.zip")
        if (!zip.isFile) { println("missing $zip, skip integration"); return }
        val ext = ExtrinsicConfig.load(File(root, "docs/diagnostics/plumb-144209-candidate.json")) ?: return
        val sv = StarVertical.load(File(root, "docs/diagnostics/plumb-144209-sv-candidate.json")) ?: StarVertical.DEFAULT
        val p = ZenithErrorModel.analyze(zip, Fixtures.catalog, ext, sv)
        println("ZENITH_REAL pkg=${p.fileName} gnss=${p.gnssAvailable} frames=${p.frames.size} skipped=${p.skippedFrames} notes=${p.notes}")
        assertTrue("should have at least one zenith frame: ${p.notes}", p.frames.isNotEmpty())
        assertTrue(p.gnssAvailable)
        val f = p.frames.first()
        assertNotNull(f.errorArcsec)
        assertTrue("unexpected zenith error ${f.errorArcsec}", f.errorArcsec!! in 0.0..3600.0)
        assertTrue(f.estRaDeg in 0.0..360.0)
        assertTrue(f.estDecDeg in -90.0..90.0)
        assertEquals(f.estRaDeg, f.trueRaDeg ?: -999.0, 1.0) // 同一帧，天顶误差应远小于1°
        assertEquals(f.estDecDeg, f.trueDecDeg ?: -999.0, 1.0)
        assertTrue(p.pageCount() >= 1)
        assertNotNull(p.frameAt(0))
        assertNotNull(f.rotationTod)
        assertNotNull(f.upModelCam)
        assertNotNull(f.upTruthCam)
        assertNotNull(f.camera)
        assertNotNull("expected star-pair vector zenith (needs GNSS truth)", f.upPairCam)
        assertTrue("expected star-pair consensus support ${f.pairSupport}/${f.pairTotal}", f.pairSupport > 0 && f.pairTotal >= f.pairSupport)
        val pd = f.pairZenithDiffArcsec
        assertNotNull(pd)
        assertTrue("star-pair vs Wahba truth zenith diff unexpectedly large: $pd arcsec", pd!! >= 0.0 && pd < 120.0)
        assertTrue(p.filePath.endsWith(zip.name))
        assertTrue("expected matched star records for overlay/right panel", f.matchedStars.isNotEmpty())
        assertTrue(f.matchedStars.all { it.x.isFinite() && it.y.isFinite() && it.catalogRaRad.isFinite() })
    }

    @Test
    fun `no gnss legacy package uses relative dispersion without pretending absolute errors`() {
        val root = File("..").absoluteFile
        val zip = File(root, "field-inbox/session-20261122-190714.zip")
        if (!zip.isFile) { println("missing $zip, skip"); return }
        val ext = ExtrinsicConfig.load(File(root, "docs/diagnostics/plumb-144209-candidate.json")) ?: return
        val sv = StarVertical.load(File(root, "docs/diagnostics/plumb-144209-sv-candidate.json")) ?: StarVertical.DEFAULT
        val p = ZenithErrorModel.analyze(zip, Fixtures.catalog, ext, sv)
        println("ZENITH_NO_GNSS frames=${p.frames.size} gnss=${p.gnssAvailable} maxRel=${p.maxMagnitudeArcsec()} notes=${p.notes}")
        p.frames.forEach { println("ZENITH_NO_GNSS_FRAME idx=${it.frameIndex} t=${it.utcMs} ra=${it.estRaDeg} dec=${it.estDecDeg} relE=${it.relativeEastArcsec} relN=${it.relativeNorthArcsec} rms=${it.rmsArcsec} matched=${it.matched}") }
        assertFalse("this legacy package must not expose network location as trusted GNSS truth", p.gnssAvailable)
        assertTrue("expected usable estimated zenith frames: ${p.notes}", p.frames.isNotEmpty())
        assertTrue(p.frames.all { it.errorArcsec == null && it.errorEastArcsec == null && it.trueRaDeg == null })
        assertTrue("GNSS unavailable must not fabricate star-pair vector zenith", p.frames.all { it.upPairCam == null && it.pairSupport == 0 })
        assertTrue("relative dispersion must be finite", p.maxMagnitudeArcsec().isFinite() && p.maxMagnitudeArcsec() >= 0.0)
        if (p.maxMagnitudeArcsec() > 1800.0) {
            assertTrue("large relative dispersion should be flagged as anomaly: ${p.notes}", p.notes.any { it.contains("相对离散 >30") })
        }
        val csv = ZenithErrorModel.csv(p)
        assertTrue(csv.lines()[1].contains("relative_dispersion_only"))
        assertTrue(csv.lines()[0].contains("pair_support,pair_total,pair_zenith_diff_arcsec,pair_zenith_available"))
        assertTrue(csv.lines()[1].endsWith(",0,0,,0"))
    }
}
