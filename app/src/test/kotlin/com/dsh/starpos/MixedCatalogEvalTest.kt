// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos

import com.dsh.starpos.astro.AstroTime
import com.dsh.starpos.astro.StarCatalog
import com.dsh.starpos.astro.ephemeris.JplEphemeris
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.StarVertical
import java.io.File
import org.junit.Test

/** 三套星表跨几个有效星包的误差/RMS对照（当前active配置，DE440s开关两种状态）。 */
class MixedCatalogEvalTest {
    @Test
    fun `compare j2000 hybrid j2016 on several star packages`() {
        val root = File("..").absoluteFile
        val ext = ExtrinsicConfig.load(File(root, "docs/diagnostics/plumb-144209-candidate.json")) ?: return
        val sv = StarVertical.load(File(root, "docs/diagnostics/plumb-144209-sv-candidate.json")) ?: StarVertical.DEFAULT
        val names = listOf("005013", "005334", "005357", "005811")
        val cats = listOf(
            "J2000" to StarCatalog.fromFile(File(root, "app/src/main/assets/stars.bin"), AstroTime.J2000),
            "HYBRID" to StarCatalog.fromFile(File(root, "app/src/main/assets/stars-hybrid.bin"), 2461224.625),
            "J2016" to StarCatalog.fromFile(File(root, "app/src/main/assets/stars-j2016.bin"), 2457389.0),
        )
        for (deOn in listOf(false, true)) {
            if (deOn) JplEphemeris.install(File(root, "ephemeris/de440s/de440s.bsp"))
            for ((label, cat) in cats) {
                val errs = ArrayList<Double>(); val rmss = ArrayList<Double>(); var matched = 0; var n = 0
                for (name in names) {
                    val f = File(root, "field-inbox/new-20261222/star-cam0-session-20261222-$name.zip")
                    BundleReader.open(f).use { r ->
                        val a = FieldAnalyzer.analyze(r, cat, ext, sv)
                        val fr = a.frames.firstOrNull()
                        val e = fr?.truthErrorKm
                        if (fr?.fix != null && e != null) { n++; errs.add(e); rmss.add(fr.rmsArcsec); matched += fr.matched }
                    }
                }
                println("MIXED_EVAL de=${if(deOn) "on" else "off"} catalog=$label frames=$n matched=$matched median=%s mean=%s rmsMean=%s".format(
                    errs.sorted().getOrElse(n / 2) { Double.NaN }, if (n > 0) errs.average() else Double.NaN, if (n > 0) rmss.average() else Double.NaN))
            }
            if (deOn) JplEphemeris.uninstall()
        }
    }
}
