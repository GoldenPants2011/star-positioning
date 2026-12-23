// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.FrameAnalyzer
import com.dsh.starpos.astro.StarPairGeometry
import com.dsh.starpos.astro.PlateSolver
import com.dsh.starpos.astro.Precession
import com.dsh.starpos.astro.Refraction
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
 * 导出高质量星包的匹配星点坐标、星表真赤经赤纬、以及由
 * “像素+内参+折射改正(外参/IMU upCam)+星图姿态R”解算的赤经赤纬，供渲染标注图。
 */
class StarPointAnnotationExportTest {
    @Test
    fun `export selected star point annotations`() {
        val root = File("..").absoluteFile
        val ext = ExtrinsicConfig.load(File(root, "config/extrinsic.json")) ?: return
        val sv = StarVertical.load(File(root, "config/star-vertical.json"))
        val selected = listOf(
            "star-cam0-session-20261222-005013.zip",
            "star-cam0-session-20261222-005334.zip",
            "star-cam0-session-20261222-005357.zip",
            "star-cam0-session-20261222-005846.zip",
        )
        val outDir = File(root, "docs/diagnostics/20261222-star-points"); outDir.mkdirs()
        val points = StringBuilder("package,x,y,flux,mag,hr,cat_ra_rad,cat_dec_rad,sol_ra_rad,sol_dec_rad,residual_arcsec\n")
        val frames = StringBuilder("package,alt,roll,az,err_km,dn_km,de_km,rms_arcsec,matched,ext_angle,sv_deg\n")
        val grid = StringBuilder("package,Rtod00,Rtod01,Rtod02,Rtod10,Rtod11,Rtod12,Rtod20,Rtod21,Rtod22,upStarX,upStarY,upStarZ,upModelX,upModelY,upModelZ,lat,lon,gast,alt,roll,az,err_km,dn_km,de_km,rms_arcsec,matched,ext_angle,sv_deg,pairRtod00,pairRtod01,pairRtod02,pairRtod10,pairRtod11,pairRtod12,pairRtod20,pairRtod21,pairRtod22,upPairX,upPairY,upPairZ,pairSupport,pairTotal,pairZenithDiffDeg\n")
        for (name in selected) {
            val zip = File(root, "field-inbox/new-20261222/$name")
            if (!zip.isFile) { println("missing $name"); continue }
            BundleReader.open(zip).use { r ->
                val tr = r.manifest.gnssTruth ?: return@use
                val truth = r.readGnss().lastOrNull { it.trusted } ?: return@use
                val intr = r.manifest.intrinsics ?: return@use
                val imu = r.readImu()
                val meta = r.frameMetas().first()
                val f = r.loadFrame(0)
                val cam = intr.toCameraIntrinsics(f.width, f.height)
                val orientation = r.manifest.camera?.sensorOrientation ?: 90
                val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                    ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
                val g = FieldAnalyzer.gravityAt(imu, meta, orientation, extrinsic = ext, accelBias = bias, accelMap = r.manifest.accelMap)
                val index = SkyIndex(Fixtures.catalog)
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
                val sol = plate ?: run { println("no plate $name"); return@use }
                val fa = FieldAnalyzer.analyze(r, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                val fr = fa.frames.firstOrNull { it.index == 0 }
                // 相机姿态（重力向上向量在相机系，用于 alt/az/roll）
                val near = imu.filter { kotlin.math.abs(it.tNs - meta.sensorTimestampNs) <= 750_000_000L }
                val ax = near.map { it.ax }.average(); val ay = near.map { it.ay }.average(); val az = near.map { it.az }.average()
                val gx = ax - bias[0]; val gy = ay - bias[1]; val gz = az - bias[2]
                val gn = kotlin.math.sqrt(gx * gx + gy * gy + gz * gz)
                val ux = -gy / gn; val uy = -gx / gn; val uz = -gz / gn
                val altDeg = Math.toDegrees(kotlin.math.asin(uz.coerceIn(-1.0, 1.0)))
                val rollDeg = Math.toDegrees(kotlin.math.atan2(uy, ux))
                // 方位：由星解 R 的光轴方向换算
                var azDeg = Double.NaN
                run {
                    val z = apply(sol.rotation, doubleArrayOf(0.0, 0.0, 1.0))
                    val ra = Math.atan2(z[1], z[0]).let { if (it < 0) it + 2 * Math.PI else it }
                    val dec = Math.asin(z[2].coerceIn(-1.0, 1.0))
                    val gast = com.dsh.starpos.astro.SkyContext.at(meta.utcMs).gast
                    val ha = gast + Math.toRadians(truth.lon) - ra
                    val lat = Math.toRadians(truth.lat)
                    val east = -Math.cos(dec) * Math.sin(ha)
                    val north = Math.sin(dec) * Math.cos(lat) - Math.cos(dec) * Math.cos(ha) * Math.sin(lat)
                    azDeg = Math.toDegrees(Math.atan2(east, north)); if (azDeg < 0) azDeg += 360.0
                }
                val fix = fr?.fix
                val dn = if (fix != null) (fix.latDeg - truth.lat) * 111.32 else Double.NaN
                val de = if (fix != null) (fix.lonDeg - truth.lon) * 111.32 * Math.cos(Math.toRadians(truth.lat)) else Double.NaN
                // 供 RA/Dec 网格与天顶误差可视化：R_tod、星图真天顶、模型(外参+IMU+星垂)天顶
                val context = SkyContext.at(meta.utcMs)
                val upTod = V.fromRaDec(context.gast + Math.toRadians(truth.lon), Math.toRadians(truth.lat))
                val rotTod = mul(Precession.icrsToTod(context.jdTt), sol.rotation)
                val upStar = V.unit(apply(transpose(rotTod), upTod))
                val upModel = if (sv != null) sv.correctUp(g.upCam, ext, orientation) else V.unit(g.upCam)
                // 向量星对夹角法独立求姿态，再换算星图天顶
                val idToIndex = HashMap<Int, Int>(); index.ids.forEachIndexed { idx, id -> idToIndex[id] = idx }
                val camList = sol.matches.map { m ->
                    val det = usedDets[m.detectionIndex]
                    Refraction.trueDirection(cam.unproject(det.x, det.y), g.upCam)
                }
                val skyList = sol.matches.map { m -> index.vectorOf(idToIndex[m.catalogIndex]!!) }
                val pairSol = StarPairGeometry.consensus(camList, skyList, toleranceArcsec = 600.0)
                val pairRtod = pairSol?.let { mul(Precession.icrsToTod(context.jdTt), it.rotation) }
                val upPair = pairRtod?.let { V.unit(apply(transpose(it), upTod)) }
                val pairZenithDiff = if (upPair != null) Math.toDegrees(kotlin.math.acos((upStar[0] * upPair[0] + upStar[1] * upPair[1] + upStar[2] * upPair[2]).coerceIn(-1.0, 1.0))) else Double.NaN
                grid.append(name)
                for (i in 0..2) for (j in 0..2) grid.append(",%.12f".format(rotTod[i][j]))
                for (i in 0..2) grid.append(",%.12f".format(upStar[i]))
                for (i in 0..2) grid.append(",%.12f".format(upModel[i]))
                grid.append(",%.10f,%.10f,%.12f,%.3f,%.3f,%.3f,%.2f,%.2f,%.2f,%.2f,%d,%.4f,%.4f".format(
                    truth.lat, truth.lon, context.gast, altDeg, rollDeg, azDeg,
                    fr?.truthErrorKm ?: Double.NaN, dn, de, sol.rmsArcsec, sol.matchedStars, ext.angleDeg, sv?.magnitudeDeg ?: 0.0,
                ))
                if (pairRtod != null && upPair != null && pairSol != null) {
                    for (i in 0..2) for (j in 0..2) grid.append(",%.12f".format(pairRtod[i][j]))
                    for (i in 0..2) grid.append(",%.12f".format(upPair[i]))
                    grid.append(",%d,%d,%.5f".format(pairSol.support, pairSol.total, pairZenithDiff))
                } else {
                    for (i in 0..8) grid.append(",NaN")
                    grid.append(",NaN,NaN,NaN,-1,0,NaN")
                }
                grid.append("\n")
                frames.append("%s,%.3f,%.3f,%.3f,%.2f,%.2f,%.2f,%.2f,%d,%.4f,%.4f\n".format(
                    name, altDeg, rollDeg, azDeg, fr?.truthErrorKm ?: Double.NaN, dn, de, sol.rmsArcsec, sol.matchedStars,
                    ext.angleDeg, sv?.magnitudeDeg ?: 0.0,
                ))
                println("ANNOT $name matched=${sol.matchedStars} rms=%.1f\" alt=%.1f az=%.1f roll=%.1f err=%.0f".format(
                    sol.rmsArcsec, altDeg, azDeg, rollDeg, fr?.truthErrorKm ?: Double.NaN,
                ))
                for (m in sol.matches) {
                    val det = usedDets[m.detectionIndex]
                    val star = Fixtures.catalog.star(m.catalogIndex)
                    val camVec = cam.unproject(det.x, det.y)
                    val trueVec = Refraction.trueDirection(camVec, g.upCam)
                    val sky = apply(sol.rotation, trueVec)
                    val sra = Math.atan2(sky[1], sky[0]).let { if (it < 0) it + 2 * Math.PI else it }
                    val sdec = Math.asin(sky[2].coerceIn(-1.0, 1.0))
                    points.append("%s,%.3f,%.3f,%.4f,%.3f,%d,%.12f,%.12f,%.12f,%.12f,%.3f\n".format(
                        name, det.x, det.y, det.flux, star.mag, star.hr, star.raRad, star.decRad, sra, sdec, m.residualArcsec,
                    ))
                }
            }
        }
        File(outDir, "points.csv").writeText(points.toString())
        File(outDir, "frames.csv").writeText(frames.toString())
        File(outDir, "grid_frames.csv").writeText(grid.toString())
        println("WROTE ${outDir.absolutePath}")
    }
}
