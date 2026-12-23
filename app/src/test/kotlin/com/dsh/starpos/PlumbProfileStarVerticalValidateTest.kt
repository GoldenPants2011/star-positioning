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
import com.dsh.starpos.field.StarVertical
import java.io.File
import kotlin.math.max
import kotlin.math.sqrt
import org.junit.Test

/** 用垂线候选1.164°作为固定外参，在新外参下重拟今晚星光星垂并比较位置误差。 */
class PlumbProfileStarVerticalValidateTest {
    data class P(val session: String, val upGravity: DoubleArray, val upStar: DoubleArray, val orientation: Int)
    data class Fit(val deg: DoubleArray, val rmsDeg: Double, val zeroRmsDeg: Double, val n: Int)
    private val batchA = listOf("005013","005158","005334","005357","005420","005438","005556","005704","005742","005811","005846","005906","005926","005958")
    private val batchB = listOf("023359","023829","024100","024237","024357","024543","024949")

    private fun collect(zip: File, ext: ExtrinsicConfig, session: String): List<P> {
        val out = ArrayList<P>()
        BundleReader.open(zip).use { r ->
            val intr = r.manifest.intrinsics ?: return@use
            val imu = r.readImu(); val truth = r.readGnss().lastOrNull { it.trusted } ?: return@use
            val orientation = r.manifest.camera?.sensorOrientation ?: 90
            val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
            val index = SkyIndex(Fixtures.catalog)
            for (meta in r.frameMetas()) {
                val f = runCatching { r.loadFrame(meta.index) }.getOrNull() ?: continue
                val cam = intr.toCameraIntrinsics(f.width, f.height)
                val gravity = FieldAnalyzer.gravityAt(imu, meta, orientation, extrinsic = ext, accelBias = bias, accelMap = r.manifest.accelMap)
                if (!gravity.valid) continue
                val solver = PlateSolver(index, cam, triangleMagLimit = StarSolveParams.triangleMag(cam), maxResidualArcsec = max(60.0, 2.0 * 206264.8 / cam.fx))
                var plate: com.dsh.starpos.astro.PlateSolution? = null
                for (sig in doubleArrayOf(7.0, 5.5, 4.0, 9.0)) {
                    val det = FrameAnalyzer.analyze(f.luminance, f.width, f.height, thresholdSigma = sig, medianPrefilter = false)
                    val p = runCatching { solver.solve(det.detections.filter { StarSolveParams.accept(it, cam) }, maxImageStars = StarSolveParams.maxImageStars(cam), matchToleranceDeg = StarSolveParams.matchToleranceDeg(cam), upCam = gravity.upCam) }.getOrNull() ?: continue
                    if (plate == null || p.matchedStars > plate!!.matchedStars) plate = p
                    if (p.matchedStars >= 5) break
                }
                val sol = plate ?: continue
                if (sol.matchedStars < 5) continue
                val ctx = SkyContext.at(meta.utcMs)
                val upTod = V.fromRaDec(ctx.gast + Math.toRadians(truth.lon), Math.toRadians(truth.lat))
                val rotTod = mul(Precession.icrsToTod(ctx.jdTt), sol.rotation)
                val upStar = V.unit(apply(transpose(rotTod), upTod))
                out.add(P(session, V.unit(gravity.upCam), upStar, orientation))
            }
        }
        return out
    }

    private fun fit(points: List<P>, ext: ExtrinsicConfig): Fit? {
        if (points.size < 5) return null
        fun cost(deg: DoubleArray): Double {
            val sv = StarVertical(doubleArrayOf(Math.toRadians(deg[0]), Math.toRadians(deg[1]), Math.toRadians(deg[2])))
            var sum = 0.0
            for (p in points) { val a = V.angle(sv.correctUp(p.upGravity, ext, p.orientation), p.upStar); sum += a * a }
            return sum / points.size
        }
        val starts = listOf(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, 0.2, 0.0), doubleArrayOf(0.6, -0.2, 0.5))
        var best = starts.minByOrNull { cost(it) } ?: return null
        var step = 2.0
        repeat(90) {
            var improved = false
            for (axis in 0..2) for (sign in doubleArrayOf(-1.0, 1.0)) {
                val cand = best.copyOf(); cand[axis] += sign * step
                if (Math.toDegrees(sqrt(cand[0] * cand[0] + cand[1] * cand[1] + cand[2] * cand[2])) > 15.0) continue
                if (cost(cand) + 1e-12 < cost(best)) { best = cand; improved = true }
            }
            if (!improved) step *= 0.5
            if (step < 0.003) return@repeat
        }
        return Fit(best, Math.toDegrees(sqrt(cost(best))), Math.toDegrees(sqrt(cost(doubleArrayOf(0.0, 0.0, 0.0)))), points.size)
    }

    private fun eval(zip: File, ext: ExtrinsicConfig, deg: DoubleArray): Double {
        val sv = StarVertical(doubleArrayOf(Math.toRadians(deg[0]), Math.toRadians(deg[1]), Math.toRadians(deg[2])))
        return BundleReader.open(zip).use { r ->
            val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
            val e = FieldAnalyzer.analyze(r, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                .frames.filter { it.index >= 0 && it.reason == null }.mapNotNull { it.truthErrorKm }.filter { it.isFinite() }
            if (e.isEmpty()) Double.NaN else e.sorted()[e.size / 2]
        }
    }

    @Test
    fun `refit star vertical under plumb candidate extrinsic`() {
        val root = File("..").absoluteFile
        val cand = ExtrinsicConfig.load(File(root, "docs/diagnostics/plumb-144209-candidate.json")) ?: return
        val items = ArrayList<Pair<File, String>>()
        for (n in batchA) items.add(File(root, "field-inbox/new-20261222/star-cam0-session-20261222-$n.zip") to "$n.A")
        for (n in batchB) items.add(File(root, "field-inbox/new-20261222-0244/star-cam0-session-20261222-$n.zip") to "$n.B")
        val pts = ArrayList<P>()
        for ((f, name) in items) if (f.isFile) pts.addAll(collect(f, cand, name))
        val fit = fit(pts, cand)
        if (fit != null) {
            println("PLUMB_SV_FIT ext=%.3f° n=%d dt=(%.3f,%.3f,%.3f) mag=%.3f° rms=%.3f° zeroRms=%.3f°".format(
                cand.angleDeg, fit.n, fit.deg[0], fit.deg[1], fit.deg[2],
                sqrt(fit.deg[0] * fit.deg[0] + fit.deg[1] * fit.deg[1] + fit.deg[2] * fit.deg[2]), fit.rmsDeg, fit.zeroRmsDeg))
            val errsZero = items.filter { it.first.isFile }.map { eval(it.first, cand, doubleArrayOf(0.0, 0.0, 0.0)) }.filter { it.isFinite() }
            val errsCand = items.filter { it.first.isFile }.map { eval(it.first, cand, fit.deg) }.filter { it.isFinite() }
            println("PLUMB_SV_POS zero n=%d median=%.1f mean=%.1f; cand n=%d median=%.1f mean=%.1f".format(
                errsZero.size, errsZero.sorted()[errsZero.size / 2], errsZero.average(),
                errsCand.size, errsCand.sorted()[errsCand.size / 2], errsCand.average()))
            // 回归产物只写 build 目录，避免全量测试悄悄改写与手机 active profile 对应的候选 JSON。
            val outDir = File(root, "app/build/diagnostics-test").apply { mkdirs() }
            val doc = File(outDir, "plumb-144209-sv-candidate.json")
            doc.writeText(StarVertical(
                doubleArrayOf(Math.toRadians(fit.deg[0]), Math.toRadians(fit.deg[1]), Math.toRadians(fit.deg[2])),
                note = "垂线外参 %.3f° 下今晚21有效星包拟合：%d帧，星图天顶RMS %.3f°→%.3f°".format(cand.angleDeg, fit.n, fit.zeroRmsDeg, fit.rmsDeg),
                source = "plumb-profile-star-vertical-fit",
                extrinsicFingerprint = cand.fingerprint(),
            ).toJson())
        }
    }
}
