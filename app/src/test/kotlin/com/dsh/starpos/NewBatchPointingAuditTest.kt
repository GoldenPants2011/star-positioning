// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.FrameAnalyzer
import com.dsh.starpos.astro.PlateSolver
import com.dsh.starpos.astro.Precession
import com.dsh.starpos.astro.SkyContext
import com.dsh.starpos.astro.SkyIndex
import com.dsh.starpos.astro.StarSolveParams
import com.dsh.starpos.astro.apply
import com.dsh.starpos.astro.mul
import com.dsh.starpos.astro.transpose
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import java.io.File
import kotlin.math.max
import org.junit.Test

/** 用星解旋转求每帧相机光轴指向的本地方位/仰角，检查实际覆盖的天空方向。 */
class NewBatchPointingAuditTest {
    @Test
    fun `pointing coverage of midnight batch`() {
        val root = File("..").absoluteFile
        val ext = ExtrinsicConfig.load(File(root, "config/extrinsic.json")) ?: return
        val dir = File(root, "field-inbox/new-20261222")
        val zips = dir.listFiles { f -> f.isFile && f.name.startsWith("star-") && f.name.endsWith(".zip") }?.sortedBy { it.name } ?: return
        for (zip in zips) {
            BundleReader.open(zip).use { r ->
                val intr = r.manifest.intrinsics ?: return@use
                val imu = r.readImu(); val truth = r.readGnss().lastOrNull { it.trusted } ?: return@use
                val meta = r.frameMetas().firstOrNull() ?: return@use
                val f = r.loadFrame(0)
                val cam = intr.toCameraIntrinsics(f.width, f.height)
                val orientation = r.manifest.camera?.sensorOrientation ?: 90
                val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                    ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
                val g = FieldAnalyzer.gravityAt(imu, meta, orientation, extrinsic = ext, accelBias = bias, accelMap = r.manifest.accelMap)
                val index = SkyIndex(Fixtures.catalog)
                val solver = PlateSolver(index, cam, triangleMagLimit = StarSolveParams.triangleMag(cam), maxResidualArcsec = max(60.0, 2.0 * 206264.8 / cam.fx))
                var plate: com.dsh.starpos.astro.PlateSolution? = null
                for (sig in doubleArrayOf(7.0, 5.5, 4.0, 9.0)) {
                    val det = FrameAnalyzer.analyze(f.luminance, f.width, f.height, thresholdSigma = sig, medianPrefilter = false)
                    val p = runCatching { solver.solve(det.detections.filter { StarSolveParams.accept(it, cam) }, maxImageStars = StarSolveParams.maxImageStars(cam), matchToleranceDeg = StarSolveParams.matchToleranceDeg(cam), upCam = g.upCam) }.getOrNull() ?: continue
                    if (plate == null || p.matchedStars > plate!!.matchedStars) plate = p
                    if (p.matchedStars >= 5) break
                }
                val sol = plate ?: return@use
                if (sol.matchedStars < 4) return@use
                val ctx = SkyContext.at(meta.utcMs)
                val rotTod = mul(Precession.icrsToTod(ctx.jdTt), sol.rotation)
                val z = apply(rotTod, doubleArrayOf(0.0, 0.0, 1.0)) // 光轴在 TOD 赤道坐标
                val ra = Math.toDegrees(Math.atan2(z[1], z[0]).let { if (it < 0) it + 2 * Math.PI else it })
                val dec = Math.toDegrees(Math.asin(z[2].coerceIn(-1.0, 1.0)))
                val lat = Math.toRadians(truth.lat); val lon = Math.toRadians(truth.lon)
                val ha = ctx.gast + lon - Math.toRadians(ra)
                val alt = Math.asin((Math.sin(lat) * z[2] + Math.cos(lat) * Math.sqrt(z[0] * z[0] + z[1] * z[1]) * Math.cos(ha)).coerceIn(-1.0, 1.0))
                val east = -Math.cos(Math.toRadians(dec)) * Math.sin(ha)
                val north = Math.sin(Math.toRadians(dec)) * Math.cos(lat) - Math.cos(Math.toRadians(dec)) * Math.cos(ha) * Math.sin(lat)
                var az = Math.toDegrees(Math.atan2(east, north)); if (az < 0) az += 360.0
                println("POINT %s match=%d axisAlt=%.1f az=%.1f ra=%.1f dec=%.1f".format(
                    zip.name.substringAfter("session-").removeSuffix(".zip"), sol.matchedStars, Math.toDegrees(alt), az, ra, dec,
                ))
            }
        }
    }
}
