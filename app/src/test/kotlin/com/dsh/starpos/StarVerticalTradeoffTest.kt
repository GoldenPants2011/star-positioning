// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.StarVertical
import java.io.File
import org.junit.Test

/**
 * 诊断：固定 Dec07 1.37°，沿着“旧 dt”与“补偿旧映射的 dt”之间做一维星垂扫描，
 * 观察 Nov/Dec 是否存在同时小误差的区间。
 */
class StarVerticalTradeoffTest {
    private fun median(v: List<Double>): Double {
        if (v.isEmpty()) return Double.NaN
        return v.sorted()[v.size / 2]
    }

    @Test
    fun `scan dt tradeoff with ext 137`() {
        val root = File("..").absoluteFile
        val inbox = File(root, "field-inbox")
        val ext = ExtrinsicConfig(
            -0.00709828928340311, -0.018957166805805004, 0.012798485075147843,
            "dec07-handeye", "handeye",
        )
        val bias = doubleArrayOf(25.33192704e-3 * 9.80665, -19.57836125e-3 * 9.80665, 1.160718449e-3 * 9.80665)
        val decName = "star-cam0-session-20261207-032316.zip"
        val novNames = listOf(
            "session-20261120-003438.zip", "session-20261120-020344.zip",
            "session-20261120-034851.zip", "session-20261120-202453.zip", "session-20261122-000444.zip",
        )
        val comp = doubleArrayOf(0.34382289, -0.25039558, 1.32408654)
        val old = doubleArrayOf(2.974, -0.034, -4.835)
        val ts = listOf(0.0, 0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9, 1.0)
        for (t in ts) {
            val deg = DoubleArray(3) { comp[it] + t * (old[it] - comp[it]) }
            val sv = StarVertical(doubleArrayOf(Math.toRadians(deg[0]), Math.toRadians(deg[1]), Math.toRadians(deg[2])))
            val decErrs = BundleReader.open(File(inbox, decName)).use {
                FieldAnalyzer.analyze(it, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                    .frames.mapNotNull { f -> f.truthErrorKm }.filter { it.isFinite() }
            }
            val parts = ArrayList<String>()
            val allNov = ArrayList<Double>()
            for (name in novNames) {
                val z = File(inbox, name)
                if (!z.isFile) continue
                val e = BundleReader.open(z).use {
                    FieldAnalyzer.analyze(it, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                        .frames.mapNotNull { f -> f.truthErrorKm }.filter { it.isFinite() }
                }
                allNov.addAll(e)
                parts.add("%s:%.0f".format(name.substring(14, 20), median(e)))
            }
            println("t=%.1f dt=(%.2f,%.2f,%.2f) mag=%.2f | Dec=%.1f | Nov med=%.1f mean=%.1f | %s".format(
                t, deg[0], deg[1], deg[2],
                kotlin.math.sqrt(deg[0] * deg[0] + deg[1] * deg[1] + deg[2] * deg[2]),
                median(decErrs), median(allNov), allNov.average(), parts.joinToString(" "),
            ))
        }
    }
}
