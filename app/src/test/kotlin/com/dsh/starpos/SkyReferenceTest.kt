// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.Aberration
import com.dsh.starpos.astro.AstroTime
import com.dsh.starpos.astro.EphemerisProvider
import com.dsh.starpos.astro.Moon
import com.dsh.starpos.astro.Nutation
import com.dsh.starpos.astro.Precession
import com.dsh.starpos.astro.SkyContext
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.ephemeris.JplEphemeris
import com.dsh.starpos.astro.mul3
import com.dsh.starpos.astro.radToArcsec
import com.dsh.starpos.astro.rotX
import com.dsh.starpos.astro.rotZ
import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 独立基准回归（2026-12-25，与 gyro-harness 同源移植）：
 * 防止岁差/章动/光行差“方向正确但符号整体取反”。
 *
 * 参考值来自 ERFA 2.0.1.5（SOFA）与 Skyfield 1.55 + 同一份 DE440s：
 * TT = UTC + 69.184 s、UT1 = UTC、WGS84 lat=30.8°/lon=120.7°/h=0、无折射、几何 alt/az。
 * 当前 20 项章动截断相对 IAU 2000A 仍有约 1–1.3″ 模型差，所以端到端容差取 4″；
 * 但 19″ 的章动矩阵取反和 41″ 的光行差取反都会明确失败。
 */
class SkyReferenceTest {
    private val ms = Instant.parse("2026-12-25T00:00:00Z").toEpochMilli()
    private val kernel = File(File("..").absoluteFile, "ephemeris/de440s/de440s.bsp")

    @Test
    fun `nutation matrix matches ERFA rotation convention`() {
        val jdTt = SkyContext.at(ms).jdTt
        val epsA = Nutation.meanObliquity(jdTt)
        val dPsi = Nutation.deltaPsi(jdTt)
        val dEps = Nutation.deltaEps(jdTt)
        // 与 ERFA iauNumat 一致：N = Rx(-(εA+Δε))·Rz(-Δψ)·Rx(εA)
        val expected = mul3(rotX(-(epsA + dEps)), rotZ(-dPsi), rotX(epsA))
        val actual = Precession.nutationMatrix(jdTt)
        for (i in 0..2) for (j in 0..2) {
            assertEquals("nutation[$i][$j]", expected[i][j], actual[i][j], 1e-13)
        }
        // 对 J2000 春分点方向 (1,0,0)：正 Δψ 应使赤经增加（约 +10.08″），不能为负。
        val ra = Math.atan2(actual[1][0], actual[0][0])
        assertTrue("nutation RA shift sign wrong: ${radToArcsec(ra)}″", radToArcsec(ra) > 5.0)
    }

    @Test
    fun `aberration direction follows ERFA Earth barycentric velocity`() {
        val jdTt = SkyContext.at(ms).jdTt
        val (dir, beta) = Aberration.earthVelocity(jdTt)
        // ERFA epv00 地球质心速度方向（ICRS，2026-12-25 00:00 UTC，单位向量）。
        val erfaEarth = doubleArrayOf(-0.99865839, -0.04752286, -0.02056711)
        val angleDeg = Math.toDegrees(V.angle(dir, erfaEarth))
        assertTrue("Earth velocity direction is reversed/too wrong: $angleDeg°", angleDeg < 1.0)
        // 一阶模型用年平均 β；与实际 1.00920e-4 差约 1.6%，仍应在合理量级。
        assertTrue("beta unexpected: $beta", beta in 9.7e-5..1.03e-4)
    }

    @Test
    fun `GMST and GAST match ERFA reference`() {
        val ctx = SkyContext.at(ms)
        // ERFA gmst06 / gst06a，UT1=UTC，TT=UTC+69.184 s（角度制）。
        assertEquals(93.52260096833764, Math.toDegrees(AstroTime.gmst06(ctx.jdUt1, ctx.jdTt)), 0.01 / 3600.0)
        // GAST 含 20 项章动截断，当前与 ERFA 差约 0.52″；容差 2″ 仍可发现分点方程/恒星时方向错误。
        assertEquals(93.52525646144773, Math.toDegrees(ctx.gast), 2.0 / 3600.0)
    }

    private data class Ref(
        val iso: String,
        val sunRaDeg: Double, val sunDecDeg: Double, val sunDistKm: Double, val sunAltDeg: Double, val sunAzDeg: Double,
        val moonRaDeg: Double, val moonDecDeg: Double, val moonDistKm: Double, val moonAltDeg: Double, val moonAzDeg: Double,
    )

    private val refs = listOf(
        // 2026-12-25：太阳高度约 11.5°，月亮在地平线下（几何高度仍可核对）。
        Ref(
            "2026-12-25T00:00:00Z",
            273.476832741740, -23.400583902424, 147134648.548840, 11.518116138147, 126.395161446119,
            107.466006278148, 24.748851505871, 357082.327206, -0.605640693555, 299.584763940432,
        ),
        // 2026-06-21：覆盖半年后的章动/光行差相位，月亮高度约 43.7°。
        Ref(
            "2026-06-21T12:00:00Z",
            90.153680905986, 23.436340674204, 152023009.128170, -11.147813113692, 306.115300911215,
            174.331282077976, -0.437782503466, 381667.569274, 43.658815519731, 234.469204383955,
        ),
    )

    @Test
    fun `DE440s apparent Sun and Moon match independent Skyfield reference`() {
        assertTrue("kernel missing: $kernel", kernel.isFile)
        assertTrue(JplEphemeris.install(kernel))
        try {
            val lat = 30.8
            val lon = 120.7
            val site = Moon.Site(Math.toRadians(lat), Math.toRadians(lon))
            for (ref in refs) {
                val t = Instant.parse(ref.iso).toEpochMilli()
                val ctx = SkyContext.at(t)
                val sun = EphemerisProvider.sunApparentTopocentric(t, lat, lon)
                val moon = EphemerisProvider.moonApparentTopocentric(t, lat, lon)
                fun sepArcsec(raRad: Double, decRad: Double, refRaDeg: Double, refDecDeg: Double): Double =
                    radToArcsec(V.angle(
                        V.fromRaDec(raRad, decRad),
                        V.fromRaDec(Math.toRadians(refRaDeg), Math.toRadians(refDecDeg)),
                    ))
                val sunSep = sepArcsec(sun.raRad, sun.decRad, ref.sunRaDeg, ref.sunDecDeg)
                val moonSep = sepArcsec(moon.raRad, moon.decRad, ref.moonRaDeg, ref.moonDecDeg)
                assertTrue("${ref.iso} Sun apparent sep=$sunSep″", sunSep < 4.0)
                assertTrue("${ref.iso} Moon apparent sep=$moonSep″", moonSep < 4.0)
                assertEquals("${ref.iso} Sun distance", ref.sunDistKm, sun.distanceKm, 1.0)
                assertEquals("${ref.iso} Moon distance", ref.moonDistKm, moon.distanceKm, 1.0)

                val sunAlt = Math.toDegrees(Moon.geometricAltitudeRad(site, sun, ctx.gast))
                val sunAz = Math.toDegrees(Moon.azimuthRad(site, sun, ctx.gast))
                val moonAlt = Math.toDegrees(Moon.geometricAltitudeRad(site, moon, ctx.gast))
                val moonAz = Math.toDegrees(Moon.azimuthRad(site, moon, ctx.gast))
                assertEquals("${ref.iso} Sun geometric alt", ref.sunAltDeg, sunAlt, 4.0 / 3600.0)
                assertEquals("${ref.iso} Sun geometric az", ref.sunAzDeg, sunAz, 4.0 / 3600.0)
                assertEquals("${ref.iso} Moon geometric alt", ref.moonAltDeg, moonAlt, 4.0 / 3600.0)
                assertEquals("${ref.iso} Moon geometric az", ref.moonAzDeg, moonAz, 4.0 / 3600.0)
                println("SKYREF ${ref.iso} sunSep=%.2f″ moonSep=%.2f″ sunDAlt=%.2f″ moonDAlt=%.2f″".format(
                    sunSep, moonSep, (sunAlt - ref.sunAltDeg) * 3600.0, (moonAlt - ref.moonAltDeg) * 3600.0,
                ))
            }
        } finally {
            JplEphemeris.uninstall()
        }
    }
}
