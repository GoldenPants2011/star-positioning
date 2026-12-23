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
import org.junit.Test

/**
 * 用每个有效星包的星解姿态求：光轴指向（alt/az）、相机滚转、天顶在相机系中的方向，
 * 并把该帧位置误差/模型天顶偏转也投到相机系与本地东北天，检查姿态方向与误差的关系。
 */
class TonightAttitudeErrorAuditTest {
    private val a = listOf("005013","005158","005334","005357","005420","005438","005556","005704","005742","005811","005846","005906","005926","005958")
    private val b = listOf("023359","023829","024100","024237","024357","024543","024949")

    @Test
    fun `attitude directions vs per-package errors`() {
        val root = File("..").absoluteFile
        val ext = ExtrinsicConfig.load(File(root, "config/extrinsic.json")) ?: return
        val sv = StarVertical.load(File(root, "config/star-vertical.json"))
        val outDir = File(root, "docs/diagnostics/20261222-star-points"); outDir.mkdirs()
        val items = ArrayList<Pair<File, String>>()
        for (n in a) items.add(File(root, "field-inbox/new-20261222/star-cam0-session-20261222-$n.zip") to "$n.A")
        for (n in b) items.add(File(root, "field-inbox/new-20261222-0244/star-cam0-session-20261222-$n.zip") to "$n.B")
        val sb = StringBuilder("session,batch,alt,az,rollUpStar,upStarX,upStarY,upStarZ,upModelX,upModelY,upModelZ,dn_km,de_km,err_km,theta_deg,errCamX,errCamY,errCamAngleDeg,errLocalAngleDeg,Rtod00,Rtod01,Rtod02,Rtod10,Rtod11,Rtod12,Rtod20,Rtod21,Rtod22\n")
        for ((zip, sess) in items) {
            if (!zip.isFile) continue
            BundleReader.open(zip).use { r ->
                val truth = r.manifest.gnssTruth ?: return@use
                val intr = r.manifest.intrinsics ?: return@use
                val imu = r.readImu(); val meta = r.frameMetas().first(); val f = r.loadFrame(0)
                val cam = intr.toCameraIntrinsics(f.width, f.height); val so = r.manifest.camera?.sensorOrientation ?: 90
                val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                    ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
                val g = FieldAnalyzer.gravityAt(imu, meta, so, extrinsic = ext, accelBias = bias, accelMap = r.manifest.accelMap)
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
                if (sol.matchedStars < 5) return@use
                val ctx = SkyContext.at(meta.utcMs)
                val lat = Math.toRadians(truth.lat); val lon = Math.toRadians(truth.lon); val theta = ctx.gast + lon
                val upTod = V.fromRaDec(theta, lat)
                val eastTod = doubleArrayOf(-Math.sin(theta), Math.cos(theta), 0.0)
                val northTod = doubleArrayOf(-Math.sin(lat) * Math.cos(theta), -Math.sin(lat) * Math.sin(theta), Math.cos(lat))
                val rotTod = mul(Precession.icrsToTod(ctx.jdTt), sol.rotation)
                val upStar = V.unit(apply(transpose(rotTod), upTod))
                val upModel = if (sv != null) sv.correctUp(g.upCam, ext, so) else V.unit(g.upCam)
                val axis = apply(rotTod, doubleArrayOf(0.0, 0.0, 1.0))
                val alt = Math.toDegrees(kotlin.math.asin((axis[0] * upTod[0] + axis[1] * upTod[1] + axis[2] * upTod[2]).coerceIn(-1.0, 1.0)))
                val eastAxis = axis[0] * eastTod[0] + axis[1] * eastTod[1] + axis[2] * eastTod[2]
                val northAxis = axis[0] * northTod[0] + axis[1] * northTod[1] + axis[2] * northTod[2]
                var az = Math.toDegrees(kotlin.math.atan2(eastAxis, northAxis)); if (az < 0) az += 360.0
                val roll = Math.toDegrees(kotlin.math.atan2(upStar[1], upStar[0]))
                val fa = FieldAnalyzer.analyze(r, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                val fix = fa.frames.firstOrNull { it.index == 0 }?.fix ?: return@use
                val dn = (fix.latDeg - truth.lat) * 111.32
                val de = (fix.lonDeg - truth.lon) * 111.32 * Math.cos(lat)
                val err = fa.frames.firstOrNull { it.index == 0 }?.truthErrorKm ?: return@use
                val dtheta = Math.toDegrees(kotlin.math.acos((upStar[0] * upModel[0] + upStar[1] * upModel[1] + upStar[2] * upModel[2]).coerceIn(-1.0, 1.0)))
                // 模型天顶偏转在相机像面的方向（upStar→upModel，取相机 x/y 分量）；小角度足够
                val ex = upModel[0] - upStar[0]; val ey = upModel[1] - upStar[1]
                val camAng = Math.toDegrees(kotlin.math.atan2(ey, ex))
                val localAng = Math.toDegrees(kotlin.math.atan2(de, dn))
                sb.append("%s,%s,%.3f,%.3f,%.3f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.3f,%.3f,%.3f,%.4f,%.7f,%.7f,%.2f,%.2f".format(
                    sess, sess.takeLast(1), alt, az, roll, upStar[0], upStar[1], upStar[2], upModel[0], upModel[1], upModel[2],
                    dn, de, err, dtheta, ex, ey, camAng, localAng,
                ))
                for (i in 0..2) for (j in 0..2) sb.append(",%.12f".format(rotTod[i][j]))
                sb.append("\n")
                println("ATT %s alt=%.1f az=%.1f roll=%.1f theta=%.3f° err=%.0f km localDir=%.1f° camErrDir=%.1f°".format(
                    sess, alt, az, roll, dtheta, err, localAng, camAng,
                ))
            }
        }
        File(outDir, "attitude_errors.csv").writeText(sb.toString())
        println("WROTE attitude_errors.csv rows=${sb.toString().lines().size - 1}")
    }
}
