// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.FrameAnalyzer
import com.dsh.starpos.astro.StarPairGeometry
import com.dsh.starpos.astro.PlateSolver
import com.dsh.starpos.astro.Refraction
import com.dsh.starpos.astro.SkyIndex
import com.dsh.starpos.astro.StarSolveParams
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import java.io.File
import kotlin.math.max
import org.junit.Test

/** 在真实星包上验证向量星对夹角的残差、候选支持度与 Wahba 姿态一致性。 */
class StarPairGeometryValidationTest {
    @Test
    fun `validate pairwise geometry on several star packages`() {
        val root = File("..").absoluteFile
        val ext = ExtrinsicConfig.load(File(root, "config/extrinsic.json")) ?: return
        val items = listOf(
            File(root, "field-inbox/new-20261222/star-cam0-session-20261222-005013.zip"),
            File(root, "field-inbox/new-20261222/star-cam0-session-20261222-005334.zip"),
            File(root, "field-inbox/new-20261222/star-cam0-session-20261222-005357.zip"),
            File(root, "field-inbox/new-20261222/star-cam0-session-20261222-005846.zip"),
            File(root, "field-inbox/new-20261222/star-cam0-session-20261222-005158.zip"),
            File(root, "field-inbox/new-20261222-0244/star-cam0-session-20261222-024237.zip"),
        )
        for (zip in items) {
            if (!zip.isFile) continue
            BundleReader.open(zip).use { r ->
                val intr = r.manifest.intrinsics ?: return@use
                val imu = r.readImu(); val meta = r.frameMetas().first(); val f = r.loadFrame(0)
                val cam = intr.toCameraIntrinsics(f.width, f.height); val so = r.manifest.camera?.sensorOrientation ?: 90
                val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                    ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
                val g = FieldAnalyzer.gravityAt(imu, meta, so, extrinsic = ext, accelBias = bias, accelMap = r.manifest.accelMap)
                val index = SkyIndex(Fixtures.catalog)
                val idToIndex = HashMap<Int, Int>(); index.ids.forEachIndexed { i, id -> idToIndex[id] = i }
                val solver = PlateSolver(index, cam, triangleMagLimit = StarSolveParams.triangleMag(cam), maxResidualArcsec = max(60.0, 2.0 * 206264.8 / cam.fx))
                var plate: com.dsh.starpos.astro.PlateSolution? = null
                var usedDets = emptyList<com.dsh.starpos.astro.Detection>()
                for (sig in doubleArrayOf(7.0, 5.5, 4.0, 9.0)) {
                    val det = FrameAnalyzer.analyze(f.luminance, f.width, f.height, thresholdSigma = sig, medianPrefilter = false)
                    val filtered = det.detections.filter { StarSolveParams.accept(it, cam) }
                    val p = runCatching { solver.solve(filtered, maxImageStars = StarSolveParams.maxImageStars(cam), matchToleranceDeg = StarSolveParams.matchToleranceDeg(cam), upCam = g.upCam) }.getOrNull() ?: continue
                    if (plate == null || p.matchedStars > plate!!.matchedStars) { plate = p; usedDets = filtered }
                    if (p.matchedStars >= 5) break
                }
                val sol = plate ?: run { println("PAIR %s no plate".format(zip.name)); return@use }
                val camList = sol.matches.map { m ->
                    val det = usedDets[m.detectionIndex]
                    Refraction.trueDirection(cam.unproject(det.x, det.y), g.upCam)
                }
                val skyList = sol.matches.map { m -> index.vectorOf(idToIndex[m.catalogIndex]!!) }
                val audit = sol.starPairAudit ?: StarPairGeometry.audit(sol.rotation, camList, skyList)
                val residuals = StarPairGeometry.starPairResiduals(camList, skyList)
                val med = residuals.map { kotlin.math.abs(it.residualArcsec) }.sorted()[residuals.size / 2]
                println("PAIR %s n=%d pairs=%d wahbaRms=%.1f\" pairRms=%.1f\" pairMedian=%.1f\" max=%.1f\" worst=(%d,%d) support=%s diffR=%.4f° consensusRms=%.1f\"".format(
                    zip.name.substringAfter("session-").removeSuffix(".zip"), sol.matchedStars, residuals.size,
                    sol.rmsArcsec, audit?.rmsArcsec ?: Double.NaN, med, audit?.maxAbsArcsec ?: Double.NaN,
                    audit?.worstI ?: -1, audit?.worstJ ?: -1,
                    audit?.let { "${it.consensusSupport}/${it.consensusTotal}" } ?: "-",
                    audit?.consensusDiffDeg ?: Double.NaN, audit?.consensusRmsArcsec ?: Double.NaN,
                ))
                // 每个两星候选姿态与正式 Wahba 姿态比较，看看有多少候选落在全局解附近
                val pairDiffs = ArrayList<Double>()
                for (i in 0 until camList.size) for (j in i + 1 until camList.size) {
                    val rc = StarPairGeometry.rotationFromStarPair(camList[i], camList[j], skyList[i], skyList[j]) ?: continue
                    val rel = Array(3) { a -> DoubleArray(3) { b ->
                        (0..2).sumOf { rc[a][it] * sol.rotation[b][it] } // (Rc * Rwahba^T)[a][b]
                    } }
                    val tr = rel[0][0] + rel[1][1] + rel[2][2]
                    pairDiffs.add(Math.toDegrees(kotlin.math.acos(((tr - 1) / 2).coerceIn(-1.0, 1.0))))
                }
                val sortedD = pairDiffs.sorted()
                println("  CANDIDATES n=%d close<0.1°=%d close<0.5°=%d medianDiff=%.3f° bestDiff=%.3f° worstDiff=%.3f°".format(
                    pairDiffs.size, pairDiffs.count { it < 0.1 }, pairDiffs.count { it < 0.5 },
                    sortedD[sortedD.size / 2], sortedD.first(), sortedD.last(),
                ))
                if (zip.name.contains("005357")) {
                    residuals.sortedByDescending { kotlin.math.abs(it.residualArcsec) }.take(5).forEach {
                        println("  worstPair i=%d j=%d theta=%.5f° phi=%.5f° resid=%.1f\"".format(
                            it.i, it.j, Math.toDegrees(it.measuredRad), Math.toDegrees(it.catalogRad), it.residualArcsec,
                        ))
                    }
                }
            }
        }
    }
}
