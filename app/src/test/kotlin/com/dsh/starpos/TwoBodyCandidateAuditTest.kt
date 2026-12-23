// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.Attitude
import com.dsh.starpos.astro.FrameAnalyzer
import com.dsh.starpos.astro.Moon
import com.dsh.starpos.astro.Planets
import com.dsh.starpos.astro.SkyContext
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.apply
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import java.io.File
import kotlin.math.acos
import org.junit.Test

/**
 * 两体旧外参来源审计：用旧/候选两种外参分别比较“两体天顶 vs IMU 天顶”，
 * 同时输出测得月土角距 vs 星历角距、月亮曝光/饱和情况，判断 1.8°来自哪里。
 */
class TwoBodyCandidateAuditTest {
    private fun enu(alt: Double, az: Double): DoubleArray {
        val ca = Math.cos(alt)
        return doubleArrayOf(ca * Math.sin(az), ca * Math.cos(az), Math.sin(alt))
    }

    @Test
    fun `audit two-body old vs candidate ext and moon saturation`() {
        val inbox = File(File("..").absoluteFile, "field-inbox")
        val zips = inbox.listFiles { f ->
            f.isFile && f.name.endsWith(".zip") && f.name >= "session-20261121-200000" && f.name < "session-20261121-213000"
        }?.sortedBy { it.name } ?: return
        val old = ExtrinsicConfig.load(File(File("..").absoluteFile, "config/extrinsic.json")) ?: return
        val cand = ExtrinsicConfig(
            -0.00709828928340311, -0.018957166805805004, 0.012798485075147843,
            "dec07-handeye", "handeye",
        )
        data class Row(val name: String, val upTrue: DoubleArray, val upOld: DoubleArray, val upCand: DoubleArray)
        val rows = ArrayList<Row>()
        for (zip in zips) {
            BundleReader.open(zip).use { reader ->
                try {
                    val truth = reader.readGnss().lastOrNull() ?: return@use
                    val imu = reader.readImu()
                    val intr = reader.manifest.intrinsics ?: return@use
                    val site = Moon.Site(Math.toRadians(truth.lat), Math.toRadians(truth.lon))
                    data class F(val meta: com.dsh.starpos.field.FrameMeta, val cam: com.dsh.starpos.astro.CameraIntrinsics, val f: com.dsh.starpos.field.LoadedFrame)
                    val infos = reader.frameMetas().mapNotNull { m ->
                        val f = runCatching { reader.loadFrame(m.index) }.getOrNull() ?: return@mapNotNull null
                        F(m, intr.toCameraIntrinsics(f.width, f.height), f)
                    }
                    var moonF: F? = null; var moonDir: DoubleArray? = null; var moonEp: Moon.Ephemeris? = null; var moonPx: Moon.DiskFit? = null
                    for (fi in infos.filter { it.meta.exposureNs < 100_000_000L }) {
                        val fit = Moon.fitDisk(fi.f.luminance, fi.f.width, fi.f.height, minAreaPx = 32, minRadiusPx = 2.5) ?: continue
                        val ep = Moon.ephemerisAt(fi.meta.wallClockUtcMs)
                        val expPx = Math.tan(ep.angularRadiusRad) * fi.cam.fx
                        if (fit.radiusPx < 0.3 * expPx || fit.radiusPx > 40.0 * expPx) continue
                        moonF = fi; moonDir = V.unit(fi.cam.unproject(fit.cx, fit.cy)); moonEp = ep; moonPx = fit
                        break
                    }
                    if (moonF == null || moonDir == null || moonEp == null) { println(zip.name + ": moon missing"); return@use }
                    var satF: F? = null; var satDir: DoubleArray? = null; var satEp: Moon.Ephemeris? = null
                    for (fi in infos.filter { it.meta.exposureNs >= 500_000_000L }) {
                        val sat = Planets.geocentric(Planets.Body.SATURN, fi.meta.wallClockUtcMs)
                        val sepEphem = Math.toDegrees(V.angle(V.fromRaDec(moonEp.raRad, moonEp.decRad), V.fromRaDec(sat.raRad, sat.decRad)))
                        val satAlt = Math.toDegrees(Moon.altitudeRad(site, sat, fi.meta.wallClockUtcMs, SkyContext.at(fi.meta.utcMs).gast))
                        val g = FieldAnalyzer.gravityAt(imu, fi.meta, reader.manifest.camera?.sensorOrientation ?: 90, extrinsic = old)
                        if (g.sigmaDeg > 5.0) continue
                        val up = V.unit(g.upCam)
                        val det = FrameAnalyzer.analyze(fi.f.luminance, fi.f.width, fi.f.height, thresholdSigma = 6.0, maxComponents = 4000)
                        var best: Pair<DoubleArray, Double>? = null
                        for (d in det.detections) {
                            if (d.peak < 0.5f) continue
                            val dir = V.unit(fi.cam.unproject(d.x.toDouble(), d.y.toDouble()))
                            val sep = Math.toDegrees(V.angle(V.unit(moonDir), dir))
                            val alt = Math.toDegrees(Math.asin((dir[0] * up[0] + dir[1] * up[1] + dir[2] * up[2]).coerceIn(-1.0, 1.0)))
                            val score = Math.abs(sep - sepEphem) + Math.abs(alt - satAlt)
                            if (score > 2.5) continue
                            if (best == null || score < best.second) best = dir to score
                        }
                        if (best != null) { satF = fi; satDir = best.first; satEp = sat; break }
                    }
                    if (satF == null || satDir == null || satEp == null) { println(zip.name + ": sat missing"); return@use }
                    val mCtx = SkyContext.at(moonF.meta.utcMs); val sCtx = SkyContext.at(satF.meta.utcMs)
                    val mAlt = Moon.altitudeRad(site, moonEp, moonF.meta.utcMs, mCtx.gast); val mAz = Moon.azimuthRad(site, moonEp, mCtx.gast)
                    val sAlt = Moon.altitudeRad(site, satEp, satF.meta.utcMs, sCtx.gast); val sAz = Moon.azimuthRad(site, satEp, sCtx.gast)
                    val r = runCatching { Attitude.wahba(listOf(enu(mAlt, mAz), enu(sAlt, sAz)), listOf(moonDir, satDir)) }.getOrNull() ?: return@use
                    val upTrue = V.unit(apply(r, doubleArrayOf(0.0, 0.0, 1.0)))
                    val gOld = FieldAnalyzer.gravityAt(imu, moonF.meta, reader.manifest.camera?.sensorOrientation ?: 90, extrinsic = old)
                    val gCand = FieldAnalyzer.gravityAt(imu, moonF.meta, reader.manifest.camera?.sensorOrientation ?: 90, extrinsic = cand)
                    val upOld = V.unit(gOld.upCam); val upCand = V.unit(gCand.upCam)
                    fun ang(a: DoubleArray, b: DoubleArray) = Math.toDegrees(acos((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]).coerceIn(-1.0, 1.0)))
                    val sepMeasured = Math.toDegrees(V.angle(V.unit(moonDir), V.unit(satDir)))
                    val sepEp = Math.toDegrees(V.angle(V.fromRaDec(moonEp.raRad, moonEp.decRad), V.fromRaDec(satEp.raRad, satEp.decRad)))
                    val lumMax = moonF.f.luminance.maxOrNull() ?: 0f
                    val clipped = moonF.f.luminance.count { it >= 0.999f }
                    println("%s moonExp=%.1fms moonMax=%.3f clipped=%d moonR=%.2f sepMeas=%.2f sepEp=%.2f diff=%.2f | oldExt=%.2f candExt=%.2f".format(
                        zip.name.substringAfter("session-"), moonF.meta.exposureNs / 1e6, lumMax, clipped, moonPx!!.radiusPx,
                        sepMeasured, sepEp, sepMeasured - sepEp, ang(upTrue, upOld), ang(upTrue, upCand),
                    ))
                    rows.add(Row(zip.name, upTrue, upOld, upCand))
                } catch (e: Throwable) {
                    println(zip.name + ": FAIL " + e.message)
                }
            }
        }
        for ((label, get) in listOf("old" to { r: Row -> r.upOld }, "cand" to { r: Row -> r.upCand })) {
            if (rows.size < 3) continue
            val delta = runCatching { Attitude.wahba(rows.map { get(it) }, rows.map { it.upTrue }) }.getOrNull() ?: continue
            var sum = 0.0
            for (r in rows) {
                val pred = V.unit(apply(delta, get(r)))
                val a = Math.toDegrees(acos((pred[0] * r.upTrue[0] + pred[1] * r.upTrue[1] + pred[2] * r.upTrue[2]).coerceIn(-1.0, 1.0)))
                sum += a * a
            }
            val trace = delta[0][0] + delta[1][1] + delta[2][2]
            val deg = Math.toDegrees(acos(((trace - 1) / 2).coerceIn(-1.0, 1.0)))
            println("fitDelta[$label] = %.2f° rms=%.2f° n=%d".format(deg, Math.sqrt(sum / rows.size), rows.size))
        }
    }
}
