// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.StarVertical
import java.io.File
import org.junit.Test

class CandidateExtCheckTest {
    private fun median(v: List<Double>): Double {
        if (v.isEmpty()) return Double.NaN
        return v.sorted()[v.size / 2]
    }

    private fun eval(zip: File, ext: ExtrinsicConfig, sv: StarVertical?, bias: DoubleArray? = null): List<Double> =
        BundleReader.open(zip).use { r ->
            FieldAnalyzer.analyze(r, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                .frames.mapNotNull { it.truthErrorKm }.filter { it.isFinite() }
        }

    @Test
    fun `check dotgrid candidate on current data`() {
        val root = File("..").absoluteFile
        val inbox = File(root, "field-inbox")
        val old = ExtrinsicConfig.load(File(root, "config/extrinsic.json")) ?: return
        val sv = StarVertical.load(File(root, "config/star-vertical.json"))
        val dec07 = ExtrinsicConfig(
            -0.00709828928340311, -0.018957166805805004, 0.012798485075147843,
            "dec07-handeye", "handeye",
        )
        val cand = ExtrinsicConfig(
            rx = Math.toRadians(-0.303), ry = Math.toRadians(-1.281), rz = Math.toRadians(0.037),
            note = "dotgrid-pnp-20261221",
            source = "analysis",
            m = doubleArrayOf(
                0.99974953, -0.00048882, -0.0223751,
                0.00060755, 0.99998577, 0.00529951,
                0.02237219, -0.00531178, 0.9997356,
            ),
        )
        val bias = doubleArrayOf(25.33192704e-3 * 9.80665, -19.57836125e-3 * 9.80665, 1.160718449e-3 * 9.80665)

        val dec07Star = File(inbox, "star-cam0-session-20261207-032316.zip")
        for ((label, cfg) in listOf("old" to old, "dec07" to dec07, "dotgrid" to cand)) {
            if (dec07Star.isFile) {
                println("Dec07 star $label + oldSV median=%.1f km n=%d".format(
                    median(eval(dec07Star, cfg, sv, bias)), eval(dec07Star, cfg, sv, bias).size,
                ))
                println("Dec07 star $label + zeroSV median=%.1f km n=%d".format(
                    median(eval(dec07Star, cfg, null, bias)), eval(dec07Star, cfg, null, bias).size,
                ))
            }
        }

        val sun = File(inbox, "sun-cam0-session-20261220-103614.zip")
        if (sun.isFile) {
            for ((label, cfg) in listOf("old" to old, "dec07" to dec07, "dotgrid" to cand)) {
                BundleReader.open(sun).use { r ->
                    val a = FieldAnalyzer.analyze(r, Fixtures.catalog, cfg, null, accelBiasOverride = bias)
                    println("sun $label: " + a.findings.filter { it.startsWith("太阳：") }.joinToString(" | "))
                }
            }
        }

        val starNames = listOf(
            "session-20261120-003438.zip", "session-20261120-020344.zip",
            "session-20261120-034851.zip", "session-20261120-202453.zip", "session-20261122-000444.zip",
        )
        for (name in starNames) {
            val z = File(inbox, name); if (!z.isFile) continue
            println("%-32s old+sv=%5.1f cand+sv=%5.1f cand0=%5.1f".format(
                name, median(eval(z, old, sv, bias)), median(eval(z, cand, sv, bias)), median(eval(z, cand, null, bias)),
            ))
        }
    }
}
