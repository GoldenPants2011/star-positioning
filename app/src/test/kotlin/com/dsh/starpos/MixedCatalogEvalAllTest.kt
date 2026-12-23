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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 扩大样本的混合星表评估：两批 2026-12-22 星包（69 个）+ 2026-12-07 星包（1 个）。
 *
 * - 生产分析路径 FieldAnalyzer.analyze，逐包使用当前 active 外参/星垂；
 * - 保留每包全部真实帧（index≥0；排除内部叠加帧 index=−1）：新星包每包 1 帧（A 24 + B 45），
 *   Dec07 旧包 5 个真实帧（另有内部叠加帧 −1 不计入）；同时保留首帧口径与旧四包结果对照；
 * - DE440s 已安装（生产默认）；星图分支不调用行星/日月星历，DE 开关不影响星图求解；
 * - J2000/HYBRID/J2016 三套星表都按同一拍摄时刻 epoch 自行传播，比较误差/RMS/匹配数。
 */
class MixedCatalogEvalAllTest {
    private data class Sample(
        val pkg: String,
        val frame: Int,
        val catalog: String,
        val fix: Boolean,
        val matched: Int,
        val errorKm: Double?,
        val rmsArcsec: Double,
        val reason: String?,
    )

    private fun median(xs: List<Double>): Double {
        if (xs.isEmpty()) return Double.NaN
        val s = xs.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else 0.5 * (s[s.size / 2 - 1] + s[s.size / 2])
    }

    private fun mean(xs: List<Double>): Double = if (xs.isEmpty()) Double.NaN else xs.average()

    @Test
    fun `compare three catalogs on all star packages`() {
        val root = File("..").absoluteFile
        val ext = ExtrinsicConfig.load(File(root, "docs/diagnostics/plumb-144209-candidate.json")) ?: error("extrinsic")
        val sv = StarVertical.load(File(root, "docs/diagnostics/plumb-144209-sv-candidate.json")) ?: StarVertical.DEFAULT
        val dirs = listOf("new-20261222", "new-20261222-0244")
        val pkgs = ArrayList<File>()
        for (d in dirs) {
            pkgs.addAll(File(root, "field-inbox/$d").listFiles { f -> f.name.startsWith("star-") && f.name.endsWith(".zip") }!!.sortedBy { it.name })
        }
        File(root, "field-inbox/star-cam0-session-20261207-032316.zip").takeIf { it.isFile }?.let { pkgs.add(it) }
        println("MIXED_ALL packages=${pkgs.size} dirs=$dirs plus=20261207")
        assertTrue("too few packages: ${pkgs.size}", pkgs.size >= 65)
        val cats = listOf(
            "J2000" to StarCatalog.fromFile(File(root, "app/src/main/assets/stars.bin"), AstroTime.J2000),
            "HYBRID" to StarCatalog.fromFile(File(root, "app/src/main/assets/stars-hybrid.bin"), 2461224.625),
            "J2016" to StarCatalog.fromFile(File(root, "app/src/main/assets/stars-j2016.bin"), 2457389.0),
        )
        val kernel = File(root, "ephemeris/de440s/de440s.bsp")
        assertTrue("DE440s install failed", JplEphemeris.install(kernel))
        val all = ArrayList<Sample>()
        try {
            for ((catalogIndex, pair) in cats.withIndex()) {
                val (label, cat) = pair
                val t0 = System.currentTimeMillis()
                val samples = ArrayList<Sample>()
                for ((pi, pkg) in pkgs.withIndex()) {
                    BundleReader.open(pkg).use { r ->
                        val a = FieldAnalyzer.analyze(r, cat, ext, sv)
                        // 内部叠加帧 index=−1，不属于真实曝光，统计时排除。
                        val frames = a.frames.filter { it.index >= 0 }.distinctBy { it.index }
                        for (fr in frames) {
                            samples.add(Sample(
                                pkg.name, fr.index, label,
                                fr.fix != null && fr.truthErrorKm != null,
                                fr.matched, fr.truthErrorKm, fr.rmsArcsec, fr.reason,
                            ))
                        }
                    }
                    if ((pi + 1) % 10 == 0 || pi == pkgs.lastIndex) {
                        println("MIXED_ALL_PROGRESS $label ${pi + 1}/${pkgs.size} elapsedMs=${System.currentTimeMillis() - t0}")
                    }
                }
                all.addAll(samples)
                val ok = samples.filter { it.fix && it.errorKm != null }
                val errs = ok.map { it.errorKm!! }
                val rmss = ok.filter { it.rmsArcsec > 0.0 }.map { it.rmsArcsec }
                println("MIXED_ALL_SUMMARY_ALL catalog=$label samples=${samples.size} solved=${ok.size} matchedSum=${samples.sumOf { it.matched }} " +
                    "errMedianKm=%.6f errMeanKm=%.6f rmsMeanArcsec=%.6f rmsMedianArcsec=%.6f".format(
                        median(errs), mean(errs), mean(rmss), median(rmss)))
                val firstFrames = samples.filter { it.frame == 0 }
                val ok0 = firstFrames.filter { it.fix && it.errorKm != null }
                val e0 = ok0.map { it.errorKm!! }
                val r0 = ok0.filter { it.rmsArcsec > 0.0 }.map { it.rmsArcsec }
                println("MIXED_ALL_SUMMARY_FRAME0 catalog=$label samples=${firstFrames.size} solved=${ok0.size} matchedSum=${firstFrames.sumOf { it.matched }} " +
                    "errMedianKm=%.6f errMeanKm=%.6f rmsMeanArcsec=%.6f".format(
                        median(e0), mean(e0), mean(r0)))
                // 每包首帧一行便于报告引用。
                for (s in firstFrames) {
                    println("MIXED_ALL_FRAME0 catalog=$label pkg=${s.pkg} fix=${s.fix} matched=${s.matched} errKm=%.6f rmsArcsec=%.6f reason=%s".format(
                        s.errorKm ?: Double.NaN, s.rmsArcsec, s.reason ?: ""))
                }
                println("MIXED_ALL_DONE catalog=$label index=$catalogIndex elapsedMs=${System.currentTimeMillis() - t0}")
            }
        } finally {
            JplEphemeris.uninstall()
        }

        // 逐采样点配对比较（同一包同一帧）证明三套星表差异量级。
        fun key(s: Sample) = s.pkg to s.frame
        for ((a, b) in listOf("HYBRID" to "J2000", "J2016" to "J2000", "J2016" to "HYBRID")) {
            val am = all.filter { it.catalog == a && it.fix && it.errorKm != null }.associateBy { key(it) }
            val bm = all.filter { it.catalog == b && it.fix && it.errorKm != null }.associateBy { key(it) }
            val keys = am.keys intersect bm.keys
            val de = keys.map { am.getValue(it).errorKm!! - bm.getValue(it).errorKm!! }
            val dr = keys.map { am.getValue(it).rmsArcsec - bm.getValue(it).rmsArcsec }
            val dmat = keys.map { am.getValue(it).matched - bm.getValue(it).matched }
            println("MIXED_ALL_PAIRS $a-$b paired=${keys.size} dErrMeanKm=%+.6f dErrMaxAbsKm=%.6f dRmsMeanArcsec=%+.6f dRmsMaxAbsArcsec=%.6f dMatchedMean=%+.3f dMatchedRange=%d..%d".format(
                mean(de), de.maxOfOrNull { Math.abs(it) } ?: Double.NaN, mean(dr), dr.maxOfOrNull { Math.abs(it) } ?: Double.NaN,
                dmat.map { it.toDouble() }.average(), (dmat.minOrNull() ?: 0), (dmat.maxOrNull() ?: 0),
            ))
        }

        val out = File(root, "docs/diagnostics/mixed-catalog-eval-20261222.csv")
        out.parentFile.mkdirs()
        out.writeText(buildString {
            append("package,frame,catalog,fix,matched,errorKm,rmsArcsec,reason\n")
            for (s in all) {
                append("${s.pkg},${s.frame},${s.catalog},${s.fix},${s.matched},")
                append(if (s.errorKm != null) "%.6f".format(s.errorKm) else "")
                append(",").append("%.6f".format(s.rmsArcsec)).append(',')
                append((s.reason ?: "").replace('"', '\'').replace('\n', ' ').replace(',', ';'))
                append("\n")
            }
        })
        println("MIXED_ALL_EXPORTED ${out.absolutePath} rows=${all.size}")
    }
}
