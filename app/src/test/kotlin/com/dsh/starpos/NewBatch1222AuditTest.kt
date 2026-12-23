// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.StarVertical
import java.io.File
import org.junit.Test

/** 2026-12-22 00:50–01:00 的 24 个单帧星包：逐包星解质量、重力稳定性、当前配置定位误差。 */
class NewBatch1222AuditTest {
    @Test
    fun `audit midnight single-frame star packages`() {
        val root = File("..").absoluteFile
        val ext = ExtrinsicConfig.load(File(root, "config/extrinsic.json")) ?: return
        val cand = ExtrinsicConfig(
            -0.00709828928340311, -0.018957166805805004, 0.012798485075147843,
            "dec07-handeye", "handeye",
        )
        val sv = StarVertical.load(File(root, "config/star-vertical.json"))
        val dir = File(root, "field-inbox/new-20261222")
        val zips = dir.listFiles { f -> f.isFile && f.name.startsWith("star-") && f.name.endsWith(".zip") }?.sortedBy { it.name } ?: return
        var ok = 0
        val oldErrs = ArrayList<Double>(); val candErrs = ArrayList<Double>()
        for (z in zips) {
            BundleReader.open(z).use { r ->
                val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                val a = FieldAnalyzer.analyze(r, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                // 相机姿态（相机系里的世界向上向量）与误差的东/北分量
                val imu = r.readImu()
                val meta = r.frameMetas().firstOrNull()
                val truth = r.manifest.gnssTruth
                if (meta != null && truth != null) {
                    val near = imu.filter { kotlin.math.abs(it.tNs - meta.sensorTimestampNs) <= 750_000_000L }
                    if (near.isNotEmpty()) {
                        val ax = near.map { it.ax }.average(); val ay = near.map { it.ay }.average(); val az = near.map { it.az }.average()
                        val bx = (bias?.get(0) ?: 0.0); val by = (bias?.get(1) ?: 0.0); val bz = (bias?.get(2) ?: 0.0)
                        val gx = ax - bx; val gy = ay - by; val gz = az - bz
                        val gn = kotlin.math.sqrt(gx * gx + gy * gy + gz * gz)
                        // DeviceFrame.cameraFromDevice(90)
                        val ux = -gy / gn; val uy = -gx / gn; val uz = -gz / gn
                        val altDeg = Math.toDegrees(kotlin.math.asin(uz.coerceIn(-1.0, 1.0)))
                        val rollDeg = Math.toDegrees(kotlin.math.atan2(uy, ux))
                        val fix = a.frames.firstOrNull { it.index == 0 }?.fix
                        if (fix != null) {
                            val dn = (fix.latDeg - truth.lat) * 111.32
                            val de = (fix.lonDeg - truth.lon) * 111.32 * Math.cos(Math.toRadians(truth.lat))
                            println("ORIENT %s alt=%.1f roll=%.1f dn=%.1f de=%.1f".format(
                                z.name.substringAfter("session-").removeSuffix(".zip"), altDeg, rollDeg, dn, de,
                            ))
                        }
                    }
                }
                val b = BundleReader.open(z).use { r2 ->
                    FieldAnalyzer.analyze(r2, Fixtures.catalog, cand, sv, accelBiasOverride = bias)
                }
                val extra = a.findings.filter {
                    it.contains("月亮") || it.contains("太阳") || it.contains("两体") || it.contains("行星")
                }
                if (extra.isNotEmpty()) println("FINDINGS " + z.name.substringAfter("session-") + " | " + extra.joinToString(" ; "))
                val extraCand = b.findings.filter { it.contains("月亮") && (it.contains("残差") || it.contains("过曝")) }
                if (extraCand.isNotEmpty()) println("CAND_MOON " + z.name.substringAfter("session-") + " | " + extraCand.joinToString(" ; "))
                for (f in a.frames) {
                    if (f.index < 0) continue
                    if (f.matched >= 5 && f.reason == null) ok++
                    val ce = b.frames.firstOrNull { it.index == f.index }?.truthErrorKm
                    if (f.reason == null && f.truthErrorKm != null) oldErrs.add(f.truthErrorKm)
                    if (f.reason == null && ce != null) candErrs.add(ce)
                    println("%s f%d det=%3d match=%2d rms=%5.1f\" att=%.3f grav=%.3f static=%s asp=%.2f errOld=%s errCand=%s reason=%s warn=%s".format(
                        z.name.substringAfter("session-").removeSuffix(".zip"), f.index, f.detections, f.matched,
                        f.rmsArcsec, f.attitudeSigmaDeg, f.gravitySigmaDeg, f.gravityStatic, f.maxPsfAspect,
                        f.truthErrorKm?.let { "%.0f".format(it) } ?: "-", ce?.let { "%.0f".format(it) } ?: "-",
                        f.reason ?: "-", f.warnings.joinToString("|"),
                    ))
                }
            }
        }
        fun med(v: List<Double>) = if (v.isEmpty()) Double.NaN else v.sorted()[v.size / 2]
        println("valid plates=$ok / ${zips.size}; valid err old median=%.1f mean=%.1f n=%d; cand137+oldDt median=%.1f mean=%.1f n=%d".format(
            med(oldErrs), oldErrs.average(), oldErrs.size, med(candErrs), candErrs.average(), candErrs.size,
        ))
    }
}
