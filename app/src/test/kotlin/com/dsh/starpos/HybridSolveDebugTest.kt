// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos

import com.dsh.starpos.astro.AstroTime
import com.dsh.starpos.astro.StarCatalog
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.StarVertical
import java.io.File
import org.junit.Test

class HybridSolveDebugTest {
    @Test
    fun `solve star package with hybrid and j2000 catalog`() {
        val root = File("..").absoluteFile
        val zip = File(root, "field-inbox/new-20261222/star-cam0-session-20261222-005013.zip")
        val ext = ExtrinsicConfig.load(File(root, "docs/diagnostics/plumb-144209-candidate.json")) ?: return
        val sv = StarVertical.load(File(root, "docs/diagnostics/plumb-144209-sv-candidate.json"))
        for ((name, cat) in listOf(
            "J2000" to StarCatalog.fromFile(File(root, "app/src/main/assets/stars.bin"), AstroTime.J2000),
            "HYBRID" to StarCatalog.fromFile(File(root, "app/src/main/assets/stars-hybrid.bin"), 2461224.625),
            "J2016" to StarCatalog.fromFile(File(root, "app/src/main/assets/stars-j2016.bin"), 2457389.0),
        )) {
            BundleReader.open(zip).use { r ->
                val a = FieldAnalyzer.analyze(r, cat, ext, sv)
                val f = a.frames.firstOrNull()
                println("HYBRID_DBG $name reason=${f?.reason} err=${f?.truthErrorKm} matched=${f?.matched} rms=${f?.rmsArcsec} fix=${f?.fix}")
            }
        }
        // 检查 DE440s provider 安装后星包分析是否仍正常（异常会被捕获或打印）
        com.dsh.starpos.astro.ephemeris.JplEphemeris.install(File(root, "ephemeris/de440s/de440s.bsp"))
        val cat = StarCatalog.fromFile(File(root, "app/src/main/assets/stars-hybrid.bin"), 2461224.625)
        BundleReader.open(zip).use { r ->
            val a = runCatching { FieldAnalyzer.analyze(r, cat, ext, sv) }.getOrElse { e -> println("HYBRID_DBG DE440 EX ${e::class.simpleName}: ${e.message}"); return@use }
            val f = a.frames.firstOrNull()
            println("HYBRID_DBG DE440 reason=${f?.reason} matched=${f?.matched} err=${f?.truthErrorKm}")
        }
        com.dsh.starpos.astro.ephemeris.JplEphemeris.uninstall()
    }
}
