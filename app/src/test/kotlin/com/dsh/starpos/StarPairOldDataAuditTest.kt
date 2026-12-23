// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.FrameAnalyzer
import com.dsh.starpos.astro.PlateSolver
import com.dsh.starpos.astro.StarSolveParams
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import java.io.File
import kotlin.math.max
import org.junit.Test

/** 用带星对矢量法审计的 PlateSolver 跑更早的 Nov/Dec07 多帧星包，检查支持度/一致性。 */
class StarPairOldDataAuditTest {
    @Test
    fun `run pairwise audit on older star packages`() {
        val root = File("..").absoluteFile
        val ext = ExtrinsicConfig.load(File(root, "config/extrinsic.json")) ?: return
        val names = listOf(
            "session-20261120-034851.zip", "session-20261122-000444.zip",
            "session-20261120-003438.zip", "star-cam0-session-20261207-032316.zip",
        )
        var total = 0; var full = 0; var partial = 0
        val diffs = ArrayList<Double>()
        for (name in names) {
            val zip = File(root, "field-inbox/$name"); if (!zip.isFile) continue
            BundleReader.open(zip).use { r ->
                val intr = r.manifest.intrinsics ?: return@use
                val imu = r.readImu(); val so = r.manifest.camera?.sensorOrientation ?: 90
                val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                    ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
                val index = com.dsh.starpos.astro.SkyIndex(Fixtures.catalog)
                for (meta in r.frameMetas()) {
                    val f = runCatching { r.loadFrame(meta.index) }.getOrNull() ?: continue
                    val cam = intr.toCameraIntrinsics(f.width, f.height)
                    val g = FieldAnalyzer.gravityAt(imu, meta, so, extrinsic = ext, accelBias = bias, accelMap = r.manifest.accelMap)
                    if (!g.valid) continue
                    val solver = PlateSolver(index, cam, triangleMagLimit = StarSolveParams.triangleMag(cam), maxResidualArcsec = max(60.0, 2.0 * 206264.8 / cam.fx))
                    var plate: com.dsh.starpos.astro.PlateSolution? = null
                    for (sig in doubleArrayOf(7.0, 5.5, 4.0, 9.0)) {
                        val det = FrameAnalyzer.analyze(f.luminance, f.width, f.height, thresholdSigma = sig, medianPrefilter = false)
                        val p = runCatching { solver.solve(det.detections.filter { StarSolveParams.accept(it, cam) }, maxImageStars = StarSolveParams.maxImageStars(cam), matchToleranceDeg = StarSolveParams.matchToleranceDeg(cam), upCam = g.upCam) }.getOrNull() ?: continue
                        if (plate == null || p.matchedStars > plate!!.matchedStars) plate = p
                        if (p.matchedStars >= 5) break
                    }
                    val sol = plate ?: continue
                    if (sol.matchedStars < 5 || sol.starPairAudit == null) continue
                    val a = sol.starPairAudit!!
                    total++
                    if (a.consensusSupport == a.consensusTotal) full++ else partial++
                    diffs.add(a.consensusDiffDeg)
                    println("OLD_PAIR %s f%d n=%d wahba=%.1f\" pairRms=%.1f\" med=%.1f\" max=%.1f\" support=%d/%d diffWahba=%.4f° consensusRms=%.1f\" src=(%d,%d)".format(
                        name.removeSuffix(".zip"), meta.index, sol.matchedStars, sol.rmsArcsec, a.rmsArcsec, a.medianAbsArcsec, a.maxAbsArcsec,
                        a.consensusSupport, a.consensusTotal, a.consensusDiffDeg, a.consensusRmsArcsec, a.starPairConsensusSourceI, a.starPairConsensusSourceJ,
                    ))
                }
            }
        }
        println("OLD_PAIR_SUMMARY frames=$total fullSupport=$full partial=$partial medianDiff=%.4f° maxDiff=%.4f°".format(
            diffs.sorted().getOrElse(diffs.size / 2) { Double.NaN }, diffs.maxOrNull() ?: Double.NaN,
        ))
    }
}
