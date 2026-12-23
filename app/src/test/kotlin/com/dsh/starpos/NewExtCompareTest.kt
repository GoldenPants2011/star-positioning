// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.StarVertical
import java.io.File
import org.junit.Test

class NewExtCompareTest {
    private fun median(v: List<Double>): Double {
        if (v.isEmpty()) return Double.NaN
        return v.sorted()[v.size / 2]
    }

    private fun eval(zip: File, ext: ExtrinsicConfig, sv: StarVertical?, bias: DoubleArray? = null): List<Double> {
        return BundleReader.open(zip).use { r ->
            FieldAnalyzer.analyze(r, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                .frames.mapNotNull { it.truthErrorKm }.filter { it.isFinite() }
        }
    }

    @Test
    fun `compare new 20261221 handeye candidate`() {
        val root = File("..").absoluteFile
        val inbox = File(root, "field-inbox")
        val old = ExtrinsicConfig.load(File(root, "config/extrinsic.json")) ?: return
        val sv = StarVertical.load(File(root, "config/star-vertical.json"))
        val new = ExtrinsicConfig(-0.034087, 0.036007, -0.077620, "new-20261221-handeye", "probe")
        val dec07 = ExtrinsicConfig(-0.00709828928340311, -0.018957166805805004, 0.012798485075147843, "dec07", "handeye")
        val bias = doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)

        val starNames = listOf(
            "star-cam0-session-20261207-032316.zip",
            "session-20261120-003438.zip", "session-20261120-020344.zip",
            "session-20261120-034851.zip", "session-20261120-202453.zip", "session-20261122-000444.zip",
        )
        for (name in starNames) {
            val z = File(inbox, name); if (!z.isFile) continue
            val a = eval(z, old, sv, bias)
            val b = eval(z, new, sv, bias)
            val c = eval(z, new, null, bias)
            val d = eval(z, dec07, sv, bias)
            println("%-38s old+sv=%5.1f new+sv=%5.1f new0=%5.1f dec07+sv=%5.1f".format(
                name.removeSuffix(".zip"), median(a), median(b), median(c), median(d)))
        }
        val extZip = File(inbox, "ext-cam0-session-20261221-042336.zip")
        if (extZip.isFile) {
            val a = eval(extZip, old, null, bias)
            val b = eval(extZip, new, null, bias)
            println("new ext package old=%s (${a.size}) new=%s (${b.size})".format(a.map { "%.1f".format(it) }, b.map { "%.1f".format(it) }))
        }
        val sunZip = File(inbox, "sun-cam0-session-20261220-103614.zip")
        if (sunZip.isFile) {
            for ((label, cfg) in listOf("old" to old, "new" to new, "dec07" to dec07)) {
                BundleReader.open(sunZip).use { r ->
                    val a = FieldAnalyzer.analyze(r, Fixtures.catalog, cfg, null, accelBiasOverride = bias)
                    println("sun $label: " + a.findings.filter { it.startsWith("太阳：") }.joinToString(" | "))
                }
            }
        }
    }
}
