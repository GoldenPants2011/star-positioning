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
 * 固定 Dec07 1.37° 外参，在 11 月多朝向星包上自由拟合 dt；
 * 看 dt 是否回到合理值，以及同 dt 对 Dec07/Nov 的定位误差。
 */
class StarVerticalFreeFitTest {
    data class P(val session: String, val upGravity: DoubleArray, val upStar: DoubleArray, val orientation: Int)
    data class Fit(val deg: DoubleArray, val rmsDeg: Double, val zeroRmsDeg: Double, val n: Int)

    private fun median(v: List<Double>): Double {
        if (v.isEmpty()) return Double.NaN
        return v.sorted()[v.size / 2]
    }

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
                    imu, meta, orientation, extrinsic = ext,
                    accelBias = bias, accelMap = r.manifest.accelMap,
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
                if (sol.matchedStars < 4) continue
                val context = SkyContext.at(meta.utcMs)
                val upTod = V.fromRaDec(
                    context.gast + Math.toRadians(truth.lon), Math.toRadians(truth.lat),
                )
                // 与 FieldAnalyzer 星光定位一致：R_tod = P_icrsToTod · R_cam→icrs。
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
        repeat(70) {
            var improved = false
            for (axis in 0..2) for (sign in doubleArrayOf(-1.0, 1.0)) {
                val cand = best.copyOf()
                cand[axis] += sign * step
                if (Math.toDegrees(sqrt(cand[0] * cand[0] + cand[1] * cand[1] + cand[2] * cand[2])) > 15.0) continue
                if (cost(cand) + 1e-12 < cost(best)) {
                    best = cand
                    improved = true
                }
            }
            if (!improved) step *= 0.5
            if (step < 0.005) return@repeat
        }
        return Fit(best, Math.toDegrees(sqrt(cost(best))), Math.toDegrees(sqrt(cost(doubleArrayOf(0.0, 0.0, 0.0)))), points.size)
    }

    private fun eval(zip: File, ext: ExtrinsicConfig, deg: DoubleArray): List<Double> {
        val sv = StarVertical(doubleArrayOf(Math.toRadians(deg[0]), Math.toRadians(deg[1]), Math.toRadians(deg[2])))
        return BundleReader.open(zip).use { r ->
            val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
            FieldAnalyzer.analyze(r, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                .frames.mapNotNull { it.truthErrorKm }.filter { it.isFinite() }
        }
    }

    @Test
    fun `free dt fit with ext 137 on Nov and Dec`() {
        val root = File("..").absoluteFile
        val inbox = File(root, "field-inbox")
        val ext = ExtrinsicConfig(
            -0.00709828928340311, -0.018957166805805004, 0.012798485075147843,
            "dec07-handeye", "handeye",
        )
        val novNames = listOf(
            "session-20261120-003438.zip", "session-20261120-020344.zip",
            "session-20261120-034851.zip", "session-20261120-202453.zip", "session-20261122-000444.zip",
        )
        val decName = "star-cam0-session-20261207-032316.zip"
        val all = LinkedHashMap<String, List<P>>()
        for (name in novNames + decName) {
            val z = File(inbox, name); if (!z.isFile) continue
            all[name] = collect(z, ext, name)
            println("points $name = ${all[name]!!.size}")
        }
        val novPts = novNames.flatMap { all[it] ?: emptyList() }
        val decPts = all[decName] ?: emptyList()
        fun show(label: String, pts: List<P>) {
            val f = fit(pts, ext) ?: run { println("$label: FIT NULL"); return }
            println("$label: n=${f.n} dt=(%.3f, %.3f, %.3f) mag=%.3f rms=%.3f zeroRms=%.3f".format(
                f.deg[0], f.deg[1], f.deg[2],
                sqrt(f.deg[0] * f.deg[0] + f.deg[1] * f.deg[1] + f.deg[2] * f.deg[2]),
                f.rmsDeg, f.zeroRmsDeg,
            ))
        }
        show("Nov-all", novPts)
        for ((name, pts) in all) show("session-${name.substringAfter("session-").take(20)}", pts)
        show("Dec-only", decPts)
        show("Nov+Dec", novPts + decPts)
        // leave one Nov session out, fit remaining, print fit instability
        for ((name, pts) in all) {
            if (!name.startsWith("session-")) continue
            show("LOO-excl-${name.substring(14,20)}", novPts.filter { it.session != name })
        }
        val novFit = fit(novPts, ext)!!.deg
        val decFit = fit(decPts, ext)?.deg
        val bothFit = fit(novPts + decPts, ext)!!.deg
        fun info(label: String, pts: List<P>, deg: DoubleArray) {
            fun resid(d: DoubleArray): DoubleArray {
                val sv = StarVertical(doubleArrayOf(Math.toRadians(d[0]), Math.toRadians(d[1]), Math.toRadians(d[2])))
                val out = DoubleArray(pts.size * 3)
                for ((i, p) in pts.withIndex()) {
                    val u = sv.correctUp(p.upGravity, ext, p.orientation)
                    for (k in 0..2) out[i * 3 + k] = u[k] - p.upStar[k]
                }
                return out
            }
            val r0 = resid(deg)
            val sigma = Math.toDegrees(sqrt(r0.sumOf { it * it } / pts.size))
            val h = 0.01
            val J = Array(3) { DoubleArray(r0.size) }
            for (axis in 0..2) {
                val plus = deg.copyOf(); plus[axis] += h
                val minus = deg.copyOf(); minus[axis] -= h
                val rp = resid(plus); val rm = resid(minus)
                for (i in r0.indices) J[axis][i] = (rp[i] - rm[i]) / (2 * h)
            }
            val H = Array(3) { i -> DoubleArray(3) { j -> J[i].indices.sumOf { J[i][it] * J[j][it] } } }
            // Jacobi eigensolver for symmetric 3x3
            val a = Array(3) { H[it].copyOf() }
            val v = Array(3) { i -> DoubleArray(3) { j -> if (i == j) 1.0 else 0.0 } }
            for (sweep in 0 until 30) {
                for (p in 0..1) for (q in p + 1..2) {
                    if (kotlin.math.abs(a[p][q]) < 1e-15) continue
                    val phi = 0.5 * kotlin.math.atan2(2 * a[p][q], a[q][q] - a[p][p])
                    val c = kotlin.math.cos(phi); val s = kotlin.math.sin(phi)
                    for (k in 0..2) {
                        val akp = a[k][p]; val akq = a[k][q]
                        a[k][p] = c * akp - s * akq; a[k][q] = s * akp + c * akq
                    }
                    for (k in 0..2) {
                        val apk = a[p][k]; val aqk = a[q][k]
                        a[p][k] = c * apk - s * aqk; a[q][k] = s * apk + c * aqk
                    }
                    for (k in 0..2) {
                        val vkp = v[k][p]; val vkq = v[k][q]
                        v[k][p] = c * vkp - s * vkq; v[k][q] = s * vkp + c * vkq
                    }
                }
            }
            val order = (0..2).sortedBy { a[it][it] }
            println("$label identifiability: sigma=%.3f° eig(H)=[%s] std(1sigma)=[%s] worstDir=(%.3f,%.3f,%.3f)".format(
                sigma,
                order.joinToString(",") { "%.3e".format(a[it][it]) },
                order.joinToString(",") { val lam = a[it][it]; if (lam < 1e-12) "inf" else "%.2f°".format(sigma / sqrt(lam)) },
                v[0][order[0]], v[1][order[0]], v[2][order[0]],
            ))
        }
        info("Nov-all", novPts, novFit)
        if (decFit != null) info("Dec-only", decPts, decFit)
        info("Nov+Dec", novPts + decPts, bothFit)
        val oldDt = doubleArrayOf(2.974, -0.034, -4.835)
        for ((label, deg) in listOf("NovFit" to novFit, "DecFit" to (decFit ?: oldDt), "BothFit" to bothFit, "OldDT" to oldDt)) {
            println("--- eval $label dt=${deg.joinToString { "%.2f".format(it) }}")
            for (name in novNames + decName) {
                val z = File(inbox, name); if (!z.isFile) continue
                val e = eval(z, ext, deg)
                if (e.isNotEmpty()) println("  %-34s med=%5.1f mean=%5.1f n=%d".format(name, median(e), e.average(), e.size))
            }
        }
    }
}
