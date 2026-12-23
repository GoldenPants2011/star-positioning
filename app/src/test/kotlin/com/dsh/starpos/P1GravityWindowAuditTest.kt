// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.FrameAnalyzer
import com.dsh.starpos.astro.PlateSolver
import com.dsh.starpos.astro.Precession
import com.dsh.starpos.astro.SkyContext
import com.dsh.starpos.astro.SkyIndex
import com.dsh.starpos.astro.StarSolveParams
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.apply
import com.dsh.starpos.astro.mul
import com.dsh.starpos.astro.transpose
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.ImuShake
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import org.junit.Test

/** P1：量化曝光窗口半窗漂移、陀螺积分转角与星图天顶 theta 的关系。只读数据，不改生产。 */
class P1GravityWindowAuditTest {
    private val a = listOf("005013","005158","005334","005357","005420","005438","005556","005704","005742","005811","005846","005906","005926","005958")
    private val b = listOf("023359","023829","024100","024237","024357","024543","024949")
    private fun pear(x: List<Double>, y: List<Double>): Double {
        val mx = x.average(); val my = y.average()
        var sxy = 0.0; var sxx = 0.0; var syy = 0.0
        for (i in x.indices) { val dx = x[i] - mx; val dy = y[i] - my; sxy += dx * dy; sxx += dx * dx; syy += dy * dy }
        return if (sxx <= 0 || syy <= 0) Double.NaN else sxy / sqrt(sxx * syy)
    }
    @Test
    fun `audit IMU exposure window versus star zenith theta`() {
        val root = File("..").absoluteFile
        val ext = ExtrinsicConfig.load(File(root, "docs/diagnostics/plumb-144209-candidate.json")) ?: return
        val items = ArrayList<Pair<File, String>>()
        for (n in a) items.add(File(root, "field-inbox/new-20261222/star-cam0-session-20261222-$n.zip") to "$n.A")
        for (n in b) items.add(File(root, "field-inbox/new-20261222-0244/star-cam0-session-20261222-$n.zip") to "$n.B")
        val csv = StringBuilder("frame,batch,exposureMs,windowSamples,halfDriftDeg,gyroMeanDegS,gyroPathDeg,gyroNetDeg,exposureTurnDeg,sigmaGravDeg,thetaDeg\n")
        val thetas = ArrayList<Double>(); val drifts = ArrayList<Double>(); val turns = ArrayList<Double>(); val gyroMeans = ArrayList<Double>(); val exps = ArrayList<Double>(); val sigmas = ArrayList<Double>()
        for ((zip, name) in items) {
            if (!zip.isFile) continue
            BundleReader.open(zip).use { r ->
                val intr = r.manifest.intrinsics ?: return@use
                val imu = r.readImu(); val meta = r.frameMetas().first(); val truth = r.readGnss().lastOrNull { it.trusted } ?: return@use
                val lf = r.loadFrame(0); val cam = intr.toCameraIntrinsics(lf.width, lf.height)
                val orientation = r.manifest.camera?.sensorOrientation ?: 90
                val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                    ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
                val g = FieldAnalyzer.gravityAt(imu, meta, orientation, extrinsic = ext, accelBias = bias, accelMap = r.manifest.accelMap)
                if (!g.valid) return@use
                val index = SkyIndex(Fixtures.catalog)
                val solver = PlateSolver(index, cam, triangleMagLimit = StarSolveParams.triangleMag(cam), maxResidualArcsec = max(60.0, 2.0 * 206264.8 / cam.fx))
                var plate: com.dsh.starpos.astro.PlateSolution? = null
                for (sig in doubleArrayOf(7.0, 5.5, 4.0, 9.0)) {
                    val det = FrameAnalyzer.analyze(lf.luminance, lf.width, lf.height, thresholdSigma = sig, medianPrefilter = false)
                    val p = runCatching { solver.solve(det.detections.filter { StarSolveParams.accept(it, cam) }, maxImageStars = StarSolveParams.maxImageStars(cam), matchToleranceDeg = StarSolveParams.matchToleranceDeg(cam), upCam = g.upCam) }.getOrNull() ?: continue
                    if (plate == null || p.matchedStars > plate!!.matchedStars) plate = p
                    if (p.matchedStars >= 5) break
                }
                val sol = plate ?: return@use
                if (sol.matchedStars < 5) return@use
                val ctx = SkyContext.at(meta.utcMs)
                val upTod = V.fromRaDec(ctx.gast + Math.toRadians(truth.lon), Math.toRadians(truth.lat))
                val rotTod = mul(Precession.icrsToTod(ctx.jdTt), sol.rotation)
                val upStar = V.unit(apply(transpose(rotTod), upTod))
                val theta = Math.toDegrees(V.angle(V.unit(g.upCam), upStar))
                val win = imu.filter { abs(it.tNs - meta.sensorTimestampNs) <= 750_000_000L }.sortedBy { it.tNs }
                val shake = ImuShake.analyze(imu, meta.sensorTimestampNs)
                val drift = shake?.driftDeg ?: Double.NaN
                val gyroMean = if (win.isEmpty()) Double.NaN else Math.toDegrees(win.map { sqrt(it.gx * it.gx + it.gy * it.gy + it.gz * it.gz) }.average())
                var path = 0.0; var nx = 0.0; var ny = 0.0; var nz = 0.0
                for (i in 0 until win.size - 1) {
                    val dt = (win[i + 1].tNs - win[i].tNs) * 1e-9
                    val om = sqrt(win[i].gx * win[i].gx + win[i].gy * win[i].gy + win[i].gz * win[i].gz)
                    path += Math.toDegrees(om * dt)
                    nx += win[i].gx * dt; ny += win[i].gy * dt; nz += win[i].gz * dt
                }
                val net = Math.toDegrees(sqrt(nx * nx + ny * ny + nz * nz))
                // 注意 gyroMean 已是度/秒；半曝光最多转动 = gyroMean * (exposureNs/2)
                val exposureTurnDeg = gyroMean * (meta.exposureNs * 0.5e-9)
                thetas.add(theta); drifts.add(drift); turns.add(path); gyroMeans.add(gyroMean); exps.add(meta.exposureNs / 1e6); sigmas.add(g.sigmaDeg)
                csv.append("%s,%s,%.0f,%d,%.4f,%.4f,%.3f,%.3f,%.4f,%.4f,%.4f\n".format(
                    name, name.takeLast(1), meta.exposureNs / 1e6, win.size, drift, gyroMean, path, net, exposureTurnDeg, g.sigmaDeg, theta))
                println("P1 %s exp=%.0fms n=%d drift=%.3f° gyroMean=%.3f°/s path=%.3f° net=%.3f° expTurn=%.4f° theta=%.3f°".format(
                    name, meta.exposureNs / 1e6, win.size, drift, gyroMean, path, net, exposureTurnDeg, theta))
            }
        }
        println("P1_SUMMARY n=%d thetaMedian=%.3f thetaMean=%.3f driftMedian=%.3f driftMax=%.3f expTurnMedian=%.4f".format(
            thetas.size, thetas.sorted()[thetas.size / 2], thetas.average(), drifts.sorted()[drifts.size / 2], drifts.maxOrNull() ?: Double.NaN,
            thetas.indices.map { gyroMeans[it] * (exps[it] * 1e-3 * 0.5) }.sorted()[thetas.size / 2]))
        println("P1_CORR theta-vs-drift=%.3f theta-vs-gyroMean=%.3f theta-vs-path=%.3f theta-vs-exposure=%.3f theta-vs-sigmaGrav=%.3f".format(
            pear(thetas, drifts), pear(thetas, gyroMeans), pear(thetas, turns), pear(thetas, exps), pear(thetas, sigmas)))
        val out = File(root, "docs/diagnostics/zenith-20261222"); out.mkdirs()
        File(out, "gravity_window_stats.csv").writeText(csv.toString())
    }
}
