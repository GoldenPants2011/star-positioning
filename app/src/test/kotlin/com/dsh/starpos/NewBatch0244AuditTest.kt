// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.StarVertical
import java.io.File
import org.junit.Test

/** 2026-12-22 02:33–02:51 的45个单帧星包（0.9.112）：实际参数、星解质量与定位误差。 */
class NewBatch0244AuditTest {
    @Test
    fun `audit 0233-0251 single-frame star packages`() {
        val root = File("..").absoluteFile
        val ext = ExtrinsicConfig.load(File(root, "config/extrinsic.json")) ?: return
        val sv = StarVertical.load(File(root, "config/star-vertical.json"))
        val dir = File(root, "field-inbox/new-20261222-0244")
        val zips = dir.listFiles { f -> f.isFile && f.name.startsWith("star-") && f.name.endsWith(".zip") }?.sortedBy { it.name } ?: return
        val errs = ArrayList<Double>()
        val reasons = LinkedHashMap<String, Int>()
        var good = 0
        val matchCounts = ArrayList<Int>()
        for (z in zips) {
            BundleReader.open(z).use { r ->
                val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                val a = FieldAnalyzer.analyze(r, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                val f = a.frames.firstOrNull { it.index == 0 } ?: return@use
                val ok = f.reason == null && f.matched >= 5 && f.truthErrorKm != null
                if (ok) { good++; errs.add(f.truthErrorKm!!); matchCounts.add(f.matched) }
                val rk = f.reason ?: if (ok) "OK" else "matched<5"
                reasons[rk] = (reasons[rk] ?: 0) + 1
                println("%s det=%3d match=%2d rms=%5.1f\" att=%.3f grav=%.3f static=%s asp=%5.2f err=%s reason=%s warn=%s".format(
                    z.name.substringAfter("session-").removeSuffix(".zip"), f.detections, f.matched, f.rmsArcsec,
                    f.attitudeSigmaDeg, f.gravitySigmaDeg, f.gravityStatic, f.maxPsfAspect,
                    f.truthErrorKm?.let { "%.0f".format(it) } ?: "-", rk, f.warnings.joinToString("|"),
                ))
            }
        }
        fun med(v: List<Double>) = if (v.isEmpty()) Double.NaN else v.sorted()[v.size / 2]
        println("SUMMARY total=${zips.size} good=$good reasons=$reasons errMedian=%.1f errMean=%.1f matchMedian=%.1f".format(
            med(errs), errs.average(), med(matchCounts.map { it.toDouble() }),
        ))
    }
}
