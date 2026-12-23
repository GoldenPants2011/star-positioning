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

/**
 * 用 12/22 今晚两批有效星包，分别固定旧外参/候选外参自由重拟 dt，比较：
 * 星图天顶配对残差、实际位置误差、以及新 dt 是否能让候选外参同时解释星光与月亮。
 */
class TonightRefitTest {
    data class P(val session: String, val upGravity: DoubleArray, val upStar: DoubleArray, val orientation: Int)
    data class Fit(val deg: DoubleArray, val rmsDeg: Double, val zeroRmsDeg: Double, val n: Int)
    data class Item(val path: File, val name: String, val batch: String)

    private val batchA = listOf(
        "005013", "005158", "005334", "005357", "005420", "005438", "005556",
        "005704", "005742", "005811", "005846", "005906", "005926", "005958",
    )
    private val batchB = listOf("023359", "023829", "024100", "024237", "024357", "024543", "024949")

    private fun collect(zip: File, ext: ExtrinsicConfig, session: String): List<P> {
        val out = ArrayList<P>()
        BundleReader.open(zip).use { r ->
            val intr = r.manifest.intrinsics ?: return@use
            val imu = r.readImu()
            val truth = r.readGnss().lastOrNull { it.trusted } ?: return@use
            val orientation = r.manifest.camera?.sensorOrientation ?: 90
            val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
            val index = SkyIndex(Fixtures.catalog)
            for (meta in r.frameMetas()) {
                val f = runCatching { r.loadFrame(meta.index) }.getOrNull() ?: continue
                val cam = intr.toCameraIntrinsics(f.width, f.height)
                val gravity = FieldAnalyzer.gravityAt(
                    imu, meta, orientation, extrinsic = ext, accelBias = bias, accelMap = r.manifest.accelMap,
                )
                if (!gravity.valid) continue
                val solver = PlateSolver(
                    index, cam,
                    triangleMagLimit = StarSolveParams.triangleMag(cam),
                    maxResidualArcsec = max(60.0, 2.0 * 206264.8 / cam.fx),
                )
                var plate: com.dsh.starpos.astro.PlateSolution? = null
                for (sig in doubleArrayOf(7.0, 5.5, 4.0, 9.0)) {
                    val det = FrameAnalyzer.analyze(f.luminance, f.width, f.height, thresholdSigma = sig, medianPrefilter = false)
                    val p = runCatching {
                        solver.solve(
                            det.detections.filter { StarSolveParams.accept(it, cam) },
                            maxImageStars = StarSolveParams.maxImageStars(cam),
                            matchToleranceDeg = StarSolveParams.matchToleranceDeg(cam),
                            upCam = gravity.upCam,
                        )
                    }.getOrNull() ?: continue
                    if (plate == null || p.matchedStars > plate!!.matchedStars) plate = p
                    if (p.matchedStars >= 5) break
                }
                val sol = plate ?: continue
                if (sol.matchedStars < 5) continue
                val context = SkyContext.at(meta.utcMs)
                val upTod = V.fromRaDec(context.gast + Math.toRadians(truth.lon), Math.toRadians(truth.lat))
                val rotTod = mul(Precession.icrsToTod(context.jdTt), sol.rotation)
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
            for (p in points) {
                val up = sv.correctUp(p.upGravity, ext, p.orientation)
                val a = V.angle(up, p.upStar)
                sum += a * a
            }
            return sum / points.size
        }
        val starts = listOf(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(2.974, -0.034, -4.835))
        var best = starts.minByOrNull { cost(it) } ?: return null
        var step = 2.0
        repeat(80) {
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

    private fun median(v: List<Double>) = if (v.isEmpty()) Double.NaN else v.sorted()[v.size / 2]

    @Test
    fun `refit dt on tonight valid stars with old and candidate ext`() {
        val root = File("..").absoluteFile
        val old = ExtrinsicConfig.load(File(root, "config/extrinsic.json")) ?: return
        val cand = ExtrinsicConfig(
            -0.00709828928340311, -0.018957166805805004, 0.012798485075147843, "dec07-handeye", "handeye",
        )
        val items = ArrayList<Item>()
        for (n in batchA) items.add(Item(File(root, "field-inbox/new-20261222/star-cam0-session-20261222-$n.zip"), "$n.A", "A"))
        for (n in batchB) items.add(Item(File(root, "field-inbox/new-20261222-0244/star-cam0-session-20261222-$n.zip"), "$n.B", "B"))
        for ((extLabel, ext) in listOf("old" to old, "cand137" to cand)) {
            val allPts = ArrayList<P>(); val aPts = ArrayList<P>(); val bPts = ArrayList<P>()
            for (it in items) {
                if (!it.path.isFile) continue
                val pts = collect(it.path, ext, it.name)
                allPts.addAll(pts)
                if (it.batch == "A") aPts.addAll(pts) else bPts.addAll(pts)
            }
            for ((label, pts) in listOf("ALL" to allPts, "A" to aPts, "B" to bPts)) {
                val f = fit(pts, ext) ?: continue
                println("FIT ext=$extLabel set=$label n=${f.n} dt=(%.3f,%.3f,%.3f) mag=%.3f rms=%.3f zero=%.3f".format(
                    f.deg[0], f.deg[1], f.deg[2], sqrt(f.deg[0] * f.deg[0] + f.deg[1] * f.deg[1] + f.deg[2] * f.deg[2]),
                    f.rmsDeg, f.zeroRmsDeg,
                ))
                if (label == "ALL") {
                    val errs = items.filter { it.path.isFile }.map { eval(it.path, ext, f.deg) }
                    println("  POS ext=$extLabel N=${errs.count { !it.isNaN() }} median=%.1f mean=%.1f errs=%s".format(
                        median(errs.filter { !it.isNaN() }), errs.filter { !it.isNaN() }.average(),
                        errs.joinToString(",") { if (it.isNaN()) "-" else "%.0f".format(it) },
                    ))
                }
            }
        }
    }
}
