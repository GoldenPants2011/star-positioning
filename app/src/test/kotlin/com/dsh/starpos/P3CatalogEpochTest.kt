// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.*
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import java.io.File
import kotlin.math.max
import org.junit.Test

/** P3：恒星自行从 J2000 传播到拍摄历元，对星图姿态残差/天顶 theta 的影响。 */
class P3CatalogEpochTest {
    @Test
    fun `catalog proper motion epoch propagation effect`() {
        val root = File("..").absoluteFile
        val ext = ExtrinsicConfig.load(File(root, "docs/diagnostics/plumb-144209-candidate.json")) ?: return
        val names = listOf("005013","005334","005357","005846","005158","024237")
        for (n in names) {
            val zip = listOf(File(root, "field-inbox/new-20261222/star-cam0-session-20261222-$n.zip"), File(root, "field-inbox/new-20261222-0244/star-cam0-session-20261222-$n.zip")).firstOrNull { it.isFile } ?: continue
            BundleReader.open(zip).use { r ->
                val intr = r.manifest.intrinsics ?: return@use; val meta = r.frameMetas().first(); val truth = r.readGnss().lastOrNull { it.trusted } ?: return@use
                val lf = r.loadFrame(0); val cam = intr.toCameraIntrinsics(lf.width, lf.height)
                val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                    ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
                val g = FieldAnalyzer.gravityAt(
                    r.readImu(), meta, r.manifest.camera?.sensorOrientation ?: 90,
                    extrinsic = ext, accelBias = bias, accelMap = r.manifest.accelMap,
                )
                val ctx = SkyContext.at(meta.utcMs)
                for ((label, idx) in listOf("J2000" to SkyIndex(Fixtures.catalog), "epoch" to SkyIndex(Fixtures.catalog, magLimit = 6.5, epochJd = ctx.jdTt))) {
                    val solver = PlateSolver(idx, cam, triangleMagLimit = StarSolveParams.triangleMag(cam), maxResidualArcsec = max(60.0, 2.0 * 206264.8 / cam.fx))
                    var best: PlateSolution? = null
                    for (sig in doubleArrayOf(7.0, 5.5, 4.0, 9.0)) {
                        val det = FrameAnalyzer.analyze(lf.luminance, lf.width, lf.height, thresholdSigma = sig, medianPrefilter = false)
                        val p = runCatching { solver.solve(det.detections.filter { StarSolveParams.accept(it, cam) }, maxImageStars = StarSolveParams.maxImageStars(cam), matchToleranceDeg = StarSolveParams.matchToleranceDeg(cam), upCam = g.upCam) }.getOrNull() ?: continue
                        if (best == null || p.matchedStars > best!!.matchedStars) best = p
                        if (p.matchedStars >= 5) break
                    }
                    val sol = best ?: continue
                    val rotTod = mul(Precession.icrsToTod(ctx.jdTt), sol.rotation)
                    val upTod = V.fromRaDec(ctx.gast + Math.toRadians(truth.lon), Math.toRadians(truth.lat))
                    val theta = Math.toDegrees(V.angle(g.upCam, apply(transpose(rotTod), upTod)))
                    println("P3_CAT %s %s n=%d rms=%.1f\" theta=%.3f°".format(n, label, sol.matchedStars, sol.rmsArcsec, theta))
                }
            }
        }
    }
}
