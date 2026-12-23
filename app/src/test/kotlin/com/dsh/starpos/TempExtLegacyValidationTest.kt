// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.StarVertical
import java.io.File
import org.junit.Test

/** 把临时工作区拟合出的外参(1.31796°)套到更早的数据上：Nov星包、Dec07星包、Dec20太阳。 */
class TempExtLegacyValidationTest {
    @Test
    fun `apply temporary extrinsic to earlier datasets`() {
        val root = File("..").absoluteFile
        val tmp = File("E:/dsh-toolchain/.tmp/starpos-refit-20261222")
        val ext = ExtrinsicConfig.load(File(tmp, "config/extrinsic.json")) ?: return
        val tempSv = StarVertical.load(File(tmp, "config/star-vertical.json"))
        val oldSv = StarVertical(doubleArrayOf(Math.toRadians(2.974), Math.toRadians(-0.034), Math.toRadians(-4.835)))
        println("TEMP_EXT angle=${ext.angleDeg}° tempSv=${tempSv?.magnitudeDeg}° oldSv=${oldSv.magnitudeDeg}°")
        fun eval(zip: File, sv: StarVertical?): Pair<Double, List<Double>> {
            return BundleReader.open(zip).use { r ->
                val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                    ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
                val e = FieldAnalyzer.analyze(r, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                    .frames.filter { it.index >= 0 && it.reason == null }.mapNotNull { it.truthErrorKm }.filter { it.isFinite() }
                (if (e.isEmpty()) Double.NaN else e.sorted()[e.size / 2]) to e
            }
        }
        fun med(v: List<Double>) = if (v.isEmpty()) Double.NaN else v.sorted()[v.size / 2]
        val groups = linkedMapOf(
            "Nov20-22 star" to listOf(
                "session-20261120-003438.zip", "session-20261120-034851.zip",
                "session-20261120-202453.zip", "session-20261122-000444.zip",
                "session-20261122-000620.zip", "session-20261122-000708.zip",
                "session-20261122-000809.zip", "session-20261122-000847.zip",
                "session-20261122-000924.zip", "session-20261122-001007.zip",
            ),
            "Dec07 star" to listOf("star-cam0-session-20261207-032316.zip"),
        )
        val inbox = File(root, "field-inbox")
        for ((group, names) in groups) {
            for (label in listOf("tempSv", "oldSv")) {
                val sv = if (label == "tempSv") tempSv else oldSv
                val all = ArrayList<Double>()
                val parts = ArrayList<String>()
                for (n in names) {
                    val z = File(inbox, n); if (!z.isFile) continue
                    val (m, e) = eval(z, sv); all.addAll(e)
                    parts.add("%s:%s".format(n.substringAfter("session-").substringAfter("star-cam0-session-").removeSuffix(".zip"), if (m.isNaN()) "-" else "%.0f".format(m)))
                }
                println("LEGACY group=%s cfg=%s n=%d median=%.1f mean=%.1f | %s".format(
                    group, label, all.size, med(all), all.average(), parts.joinToString(" "),
                ))
            }
        }
        val sun = File(inbox, "sun-cam0-session-20261220-103614.zip")
        if (sun.isFile) BundleReader.open(sun).use { r ->
            val a = FieldAnalyzer.analyze(r, Fixtures.catalog, ext, null)
            println("LEGACY_SUN tempExt: " + a.findings.filter { it.startsWith("太阳：") }.joinToString(" | "))
        }
        // 旧外参+旧星垂在同样 10 个 Nov 包/Dec07 上的基线
        val oldExt = ExtrinsicConfig.load(File(root, "config/extrinsic.json")) ?: return
        for ((group, names) in groups) {
            val all = ArrayList<Double>(); val parts = ArrayList<String>()
            for (n in names) {
                val z = File(inbox, n); if (!z.isFile) continue
                val e = BundleReader.open(z).use { r ->
                    val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                        ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
                    FieldAnalyzer.analyze(r, Fixtures.catalog, oldExt, oldSv, accelBiasOverride = bias)
                        .frames.filter { it.index >= 0 && it.reason == null }.mapNotNull { it.truthErrorKm }.filter { it.isFinite() }
                }
                all.addAll(e); parts.add("%s:%s".format(n.substringAfter("session-").substringAfter("star-cam0-session-").removeSuffix(".zip"), if (e.isEmpty()) "-" else "%.0f".format(med(e))))
            }
            println("LEGACY group=%s cfg=oldExtOldSv n=%d median=%.1f mean=%.1f | %s".format(
                group, all.size, med(all), all.average(), parts.joinToString(" "),
            ))
        }
    }
}
