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
import java.io.File
import kotlin.math.max
import org.junit.Test

/**
 * 临时工作区完整重拟合第一步：在 ext=identity 下导出有效星包的重力原始方向与星图真天顶，
 * 供独立拟合星垂 dt。不读取生产 config。
 */
class TempRefitExportTest {
    @Test
    fun `export raw star up pairs from temporary workspace`() {
        val tmp = File("E:/dsh-toolchain/.tmp/starpos-refit-20261222")
        val inbox = File(tmp, "field-inbox")
        val results = File(tmp, "results"); results.mkdirs()
        val identity = ExtrinsicConfig(0.0, 0.0, 0.0, "TEMP REFIT identity", "reset-zero")
        val zips = inbox.listFiles { f -> f.isFile && f.name.startsWith("star-") && f.name.endsWith(".zip") }?.sortedBy { it.name } ?: return
        val sb = StringBuilder("session,upRawX,upRawY,upRawZ,upStarX,upStarY,upStarZ,orientation\n")
        val names = StringBuilder()
        for (zip in zips) {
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
                    val gravity = FieldAnalyzer.gravityAt(imu, meta, orientation, extrinsic = identity, accelBias = bias, accelMap = r.manifest.accelMap)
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
                    val context = SkyContext.at(meta.utcMs)
                    val upTod = V.fromRaDec(context.gast + Math.toRadians(truth.lon), Math.toRadians(truth.lat))
                    val rotTod = mul(Precession.icrsToTod(context.jdTt), sol.rotation)
                    val upStar = V.unit(apply(transpose(rotTod), upTod))
                    val upRaw = V.unit(gravity.upCam)
                    sb.append("%s,%.12f,%.12f,%.12f,%.12f,%.12f,%.12f,%d\n".format(
                        zip.name, upRaw[0], upRaw[1], upRaw[2], upStar[0], upStar[1], upStar[2], orientation,
                    ))
                    names.append(zip.name).append('\n')
                }
            }
        }
        File(results, "star_points_raw.csv").writeText(sb.toString())
        File(results, "selected_packages.txt").writeText(zips.joinToString("\n") { it.name + "\n" })
        println("TEMP_EXPORT star_zips=${zips.size} point_lines=${sb.toString().lines().size - 1}")
    }
}
