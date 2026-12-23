// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.StarVertical
import java.io.File
import org.junit.Test

/** 临时工作区完整重拟合结果验证：只读临时 config 与复制出的数据，不碰生产配置。 */
class TempRefitValidateTest {
    @Test
    fun `validate fresh ext and star vertical in temp workspace`() {
        val tmp = File("E:/dsh-toolchain/.tmp/starpos-refit-20261222")
        val inbox = File(tmp, "field-inbox")
        val ext = ExtrinsicConfig.load(File(tmp, "config/extrinsic.json")) ?: return
        val sv = StarVertical.load(File(tmp, "config/star-vertical.json"))
        println("TEMP_CONFIG ext=${ext.angleDeg}° (${ext.source}) sv=${sv?.magnitudeDeg}° fp='${sv?.extrinsicFingerprint ?: ""}'")
        val starZips = inbox.listFiles { f -> f.isFile && f.name.startsWith("star-") && f.name.endsWith(".zip") }?.sortedBy { it.name } ?: emptyList()
        val allErr = ArrayList<Double>()
        for (z in starZips) {
            BundleReader.open(z).use { r ->
                val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                    ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
                val a = FieldAnalyzer.analyze(r, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                val f = a.frames.firstOrNull { it.index == 0 } ?: return@use
                val ok = f.reason == null && f.matched >= 5 && f.truthErrorKm != null
                if (ok) allErr.add(f.truthErrorKm!!)
                println("TEMP_STAR %s err=%s match=%d rms=%.1f reason=%s".format(
                    z.name.substringAfter("session-").removeSuffix(".zip"),
                    f.truthErrorKm?.let { "%.1f".format(it) } ?: "-", f.matched, f.rmsArcsec, f.reason ?: "-",
                ))
                for (line in a.findings) if (line.contains("月亮") && (line.contains("残差") || line.contains("过曝"))) {
                    println("TEMP_MOON " + z.name.substringAfter("session-") + " | " + line.take(180))
                }
            }
        }
        fun med(v: List<Double>) = if (v.isEmpty()) Double.NaN else v.sorted()[v.size / 2]
        println("TEMP_STAR_SUMMARY n=%d median=%.1f mean=%.1f".format(allErr.size, med(allErr), allErr.average()))
        val sun = File(inbox, "sun-cam0-session-20261220-103614.zip")
        if (sun.isFile) BundleReader.open(sun).use { r ->
            val a = FieldAnalyzer.analyze(r, Fixtures.catalog, ext, null)
            println("TEMP_SUN " + a.findings.filter { it.startsWith("太阳：") }.joinToString(" | "))
        }
    }
}
