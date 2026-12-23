// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos

import com.dsh.starpos.astro.Detection
import com.dsh.starpos.astro.EphemerisProvider
import com.dsh.starpos.astro.FrameAnalyzer
import com.dsh.starpos.astro.Moon
import com.dsh.starpos.astro.Planets
import com.dsh.starpos.astro.Precession
import com.dsh.starpos.astro.SkyContext
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.apply
import com.dsh.starpos.astro.ephemeris.JplEphemeris
import com.dsh.starpos.field.BundleReader
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dec2 三体同框（月亮 + 火星 + 木星）行星点源正式审计（0.9.131）。
 *
 * 与旧离线报告的区别：所有太阳系位置直接来自生产 Kotlin 代码的 DE440s +
 * `EphemerisProvider.*ApparentTopocentric`（TDB、光行时、WGS84 椭球站心、周年光行差、TOD）；
 * 检测与月面圆心直接来自生产 `FrameAnalyzer` / `Moon.fitDisk`，结果写入 CSV 便于复核。
 */
class PlanetPointSourceAuditTest {
    private val root = File("..").absoluteFile

    private fun sepDeg(a: Moon.Ephemeris, b: Moon.Ephemeris): Double =
        Math.toDegrees(V.angle(V.fromRaDec(a.raRad, a.decRad), V.fromRaDec(b.raRad, b.decRad)))

    private fun todLegacy(e: Moon.Ephemeris, ms: Long): Moon.Ephemeris {
        val p = Precession.icrsToTod(SkyContext.at(ms).jdTt)
        val w = apply(p, V.fromRaDec(e.raRad, e.decRad))
        return Moon.Ephemeris(
            Math.atan2(w[1], w[0]).let { if (it < 0) it + 2 * Math.PI else it },
            Math.asin(w[2].coerceIn(-1.0, 1.0)), e.distanceKm, 0.0,
        )
    }

    @Test
    fun `dec2 three body topocentric audit with production DE440s code`() {
        val zip = File(root, "field-inbox/moon-cam0-session-20261202-044929.zip")
        val kernel = File(root, "ephemeris/de440s/de440s.bsp")
        val rows = ArrayList<String>()
        fun row(scenario: String, pair: String, measured: Double, predicted: Double) {
            val res = measured - predicted
            rows.add("%s,%s,%.6f,%.6f,%+.6f,%.2f".format(scenario, pair, measured, predicted, res, res * 3600.0))
            println("PLANET_AUDIT %s %s measured=%.6f predicted=%.6f residual=%+.6f deg (%+.1f arcsec)".format(
                scenario, pair, measured, predicted, res, res * 3600.0))
        }

        BundleReader.open(zip).use { reader ->
            val intr = reader.manifest.intrinsics ?: error("no intrinsics")
            val cam = intr.toCameraIntrinsics(2048, 1536)
            val metas = reader.frameMetas().associateBy { it.index }
            val tMoon = metas.getValue(0).wallClockUtcMs
            val tLong = metas.getValue(3).wallClockUtcMs
            val gnss = reader.manifest.gnssTruth ?: reader.readGnss().lastOrNull() ?: error("no gnss")
            val lat = gnss.lat
            val lon = gnss.lon
            fun dir(x: Double, y: Double) = V.unit(cam.unproject(x, y))
            fun msep(a: DoubleArray, b: DoubleArray) = Math.toDegrees(V.angle(a, b))

            // 生产检测：短帧 f0 月面/木星，长帧 f3 火星/木星。
            val f0 = reader.loadFrame(0)
            val f3 = reader.loadFrame(3)
            val det0 = FrameAnalyzer.analyze(f0.luminance, f0.width, f0.height, thresholdSigma = 6.0).detections
            val det3 = FrameAnalyzer.analyze(f3.luminance, f3.width, f3.height, thresholdSigma = 6.0).detections
            fun nearest(ds: List<Detection>, x: Double, y: Double): Detection =
                ds.minByOrNull { Math.hypot(it.x - x, it.y - y) }?.also {
                    assertTrue("unexpected nearest detection (%.2f,%.2f)".format(it.x, it.y),
                        Math.hypot(it.x - x, it.y - y) < 1.0)
                } ?: error("no detection")
            val moonCent = nearest(det0, 738.47, 824.92)
            val jup0Det = nearest(det0, 1114.23, 413.03)
            val mars3Det = nearest(det3, 977.57, 473.04)
            val jup3Det = nearest(det3, 1114.27, 413.01)
            assertTrue("short-frame Moon should still be saturated", moonCent.saturated && moonCent.peak > 0.99)
            assertTrue("short-frame Jupiter should be unsaturated", !jup0Det.saturated && jup0Det.peak < 0.5)
            assertTrue("long-frame Mars/Jupiter should be saturated", mars3Det.saturated && jup3Det.saturated)

            val fit0 = Moon.fitDisk(f0.luminance, f0.width, f0.height, minAreaPx = 32, minRadiusPx = 2.5)
                ?: error("Moon disk fit failed")
            val moon0 = dir(moonCent.x, moonCent.y)
            val jup0 = dir(jup0Det.x, jup0Det.y)
            val mars3 = dir(mars3Det.x, mars3Det.y)
            val jup3 = dir(jup3Det.x, jup3Det.y)
            val moonFit0 = dir(fit0.cx, fit0.cy)

            rows.add("scenario,pair,measuredDeg,predictedDeg,residualDeg,residualArcsec")
            rows.add("# SESSION,moon-cam0-session-20261202-044929.zip,app=0.9.91-M2,auditApp=0.9.131-M2")
            rows.add("# GNSS,%.8f,%.8f,alt=%.2f".format(lat, lon, gnss.altM))
            rows.add("# TIMES,frame0=%d,frame3=%d,dtMs=%d".format(tMoon, tLong, tLong - tMoon))
            rows.add("# DET,frame0_moon,%.3f,%.3f,peak=%.4f,sat=%s".format(moonCent.x, moonCent.y, moonCent.peak, moonCent.saturated))
            rows.add("# DET,frame0_jupiter,%.3f,%.3f,peak=%.4f,sat=%s".format(jup0Det.x, jup0Det.y, jup0Det.peak, jup0Det.saturated))
            rows.add("# DET,frame3_mars,%.3f,%.3f,peak=%.4f,sat=%s".format(mars3Det.x, mars3Det.y, mars3Det.peak, mars3Det.saturated))
            rows.add("# DET,frame3_jupiter,%.3f,%.3f,peak=%.4f,sat=%s".format(jup3Det.x, jup3Det.y, jup3Det.peak, jup3Det.saturated))
            rows.add("# FIT,frame0_moon,%.3f,%.3f,rPx=%.3f,inlier=%.3f,lit=%.3f".format(
                fit0.cx, fit0.cy, fit0.radiusPx, fit0.inlierFraction, fit0.litFraction))

            val measuredMoonMarsCent = msep(moon0, mars3)
            val measuredMoonJupCent = msep(moon0, jup0)
            val measuredMoonMarsFit = msep(moonFit0, mars3)
            val measuredMoonJupFit = msep(moonFit0, jup0)
            val measuredMarsJup = msep(mars3, jup3)

            val mk = JplEphemeris.install(kernel)
            assertTrue("DE440s install failed", mk)
            // 先取 DE 站心视位置/地心 TOD（必须在 uninstall 前完成）。
            val mTopo = EphemerisProvider.moonApparentTopocentric(tMoon, lat, lon)
            val mGeo = EphemerisProvider.moonGeocentricTod(tMoon)
            val maTopo = EphemerisProvider.planetApparentTopocentric(Planets.Body.MARS, tLong, lat, lon)
            val jTopo0 = EphemerisProvider.planetApparentTopocentric(Planets.Body.JUPITER, tMoon, lat, lon)
            val jTopo3 = EphemerisProvider.planetApparentTopocentric(Planets.Body.JUPITER, tLong, lat, lon)
            val maGeo = EphemerisProvider.planetGeocentricTod(Planets.Body.MARS, tLong)
            val jGeo = EphemerisProvider.planetGeocentricTod(Planets.Body.JUPITER, tLong)
            JplEphemeris.uninstall()

            val predMoonMarsTopo = sepDeg(mTopo, maTopo)
            val predMoonJupTopo = sepDeg(mTopo, jTopo0)
            val predMarsJupTopo = sepDeg(maTopo, jTopo3)
            val predMoonMarsGeo = sepDeg(mGeo, maGeo)
            val predMoonJupGeo = sepDeg(mGeo, jGeo)

            val moonExpectedRadiusPx = Math.tan(Math.asin((1737.4 / mGeo.distanceKm).coerceIn(-1.0, 1.0))) * cam.fx
            println("PLANET_AUDIT moon fit radiusPx=%.3f expected=%.3f centroid=(%.2f,%.2f) fit=(%.2f,%.2f)".format(
                fit0.radiusPx, moonExpectedRadiusPx, moonCent.x, moonCent.y, fit0.cx, fit0.cy))
            assertTrue("Moon fit radius implausible", fit0.radiusPx in 0.8 * moonExpectedRadiusPx..1.2 * moonExpectedRadiusPx)

            // DE440s 站心视位置 + 短帧月心圆拟合：月-火/月-木约 2′ 量级。
            row("DE_TOPO_FIT_MOON", "moon-mars", measuredMoonMarsFit, predMoonMarsTopo)
            row("DE_TOPO_FIT_MOON", "moon-jupiter", measuredMoonJupFit, predMoonJupTopo)
            // 仍用饱和质心：约 0.14° 偏差，说明不能把饱和质心当作月心真值。
            row("DE_TOPO_SAT_CENTROID", "moon-mars", measuredMoonMarsCent, predMoonMarsTopo)
            row("DE_TOPO_SAT_CENTROID", "moon-jupiter", measuredMoonJupCent, predMoonJupTopo)
            // 火星-木星两独立点源（长帧两者均饱和，残差含质心偏差）。
            row("DE_TOPO_LONG_CENTROID", "mars-jupiter", measuredMarsJup, predMarsJupTopo)
            // 仅地心 TOD、不做站心视差/光行时/光行差：月-行星差约 0.54°（月亮视差）。
            row("DE_GEOCENTRIC_TOD", "moon-mars", measuredMoonMarsFit, predMoonMarsGeo)
            row("DE_GEOCENTRIC_TOD", "moon-jupiter", measuredMoonJupFit, predMoonJupGeo)

            // 旧模型（Jpl 已卸载）：复现混合框架与仅加岁差的对照。
            val mLegacy = Moon.ephemerisAt(tMoon)
            val maLegacy = Planets.geocentric(Planets.Body.MARS, tLong)
            val jLegacy0 = Planets.geocentric(Planets.Body.JUPITER, tMoon)
            val jLegacy3 = Planets.geocentric(Planets.Body.JUPITER, tLong)
            row("LEGACY_MIXED_FRAMES", "moon-mars", measuredMoonMarsFit, sepDeg(mLegacy, maLegacy))
            row("LEGACY_MIXED_FRAMES", "moon-jupiter", measuredMoonJupFit, sepDeg(mLegacy, jLegacy0))
            row("LEGACY_MIXED_FRAMES", "mars-jupiter", measuredMarsJup, sepDeg(maLegacy, jLegacy3))
            val maTod = todLegacy(maLegacy, tLong)
            val jTod0 = todLegacy(jLegacy0, tMoon)
            val jTod3 = todLegacy(jLegacy3, tLong)
            row("LEGACY_PRECESSED", "moon-mars", measuredMoonMarsFit, sepDeg(mLegacy, maTod))
            row("LEGACY_PRECESSED", "moon-jupiter", measuredMoonJupFit, sepDeg(mLegacy, jTod0))
            row("LEGACY_PRECESSED", "mars-jupiter", measuredMarsJup, sepDeg(maTod, jTod3))

            // 断言：站心 DE + 圆拟合显著优于饱和质心/地心/旧混合框架。
            val fitResiduals = listOf(measuredMoonMarsFit - predMoonMarsTopo, measuredMoonJupFit - predMoonJupTopo)
            assertTrue("fit-Moon residuals too large: $fitResiduals", fitResiduals.all { Math.abs(it) < 0.05 })
            val centroidResiduals = listOf(measuredMoonMarsCent - predMoonMarsTopo, measuredMoonJupCent - predMoonJupTopo)
            assertTrue("saturated-centroid residual should exceed fit residual", centroidResiduals.all { Math.abs(it) > 0.10 })
            assertTrue("Mars-Jupiter residual too large", Math.abs(measuredMarsJup - predMarsJupTopo) < 0.012)
            assertTrue("topocentric parallax should matter for Moon-Mars", Math.abs(predMoonMarsTopo - predMoonMarsGeo) > 0.4)
            assertTrue("legacy mixed frame should differ from DE topocentric",
                Math.abs(sepDeg(mLegacy, maLegacy) - predMoonMarsTopo) > 0.1)
        }
        val out = File(root, "docs/diagnostics/planet-point-source-dec2.csv")
        out.parentFile.mkdirs()
        out.writeText(rows.joinToString("\n") + "\n")
        println("PLANET_AUDIT exported ${out.absolutePath} rows=${rows.size}")
    }
}
