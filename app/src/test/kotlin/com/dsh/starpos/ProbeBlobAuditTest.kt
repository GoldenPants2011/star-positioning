// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.FrameAnalyzer
import com.dsh.starpos.field.BundleReader
import java.io.File
import org.junit.Test

/** 对比 raw 帧里真实星点与建筑亮纹理的检测属性，辅助设计预览候选过滤。 */
class ProbeBlobAuditTest {
    @Test
    fun `inspect detections building vs stars`() {
        val zip = File(File("..").absoluteFile, "field-inbox/new-20261222-0244/star-cam0-session-20261222-024357.zip")
        BundleReader.open(zip).use { r ->
            val f = r.loadFrame(0)
            val det = FrameAnalyzer.analyze(f.luminance, f.width, f.height, thresholdSigma = 6.0, maxComponents = 4000)
            println("total det=${det.detections.size}")
            det.detections.sortedByDescending { it.peak }.take(40).forEachIndexed { i, d ->
                println("%2d peak=%.3f flux=%.4g area=%d aspect=%.2f sat=%s x=%.0f y=%.0f".format(i, d.peak, d.flux, d.area, d.aspect, d.saturated, d.x, d.y))
            }
            // 近似预览探测：降到 1024×768 再套用 0.9.113 的暗环/小面积候选过滤
            val w2 = f.width / 2; val h2 = f.height / 2
            val small = FloatArray(w2 * h2)
            for (y in 0 until h2) for (x in 0 until w2) {
                val i0 = (2 * y) * f.width + 2 * x
                small[y * w2 + x] = (f.luminance[i0] + f.luminance[i0 + 1] + f.luminance[i0 + f.width] + f.luminance[i0 + f.width + 1]) / 4f
            }
            val dsmall = FrameAnalyzer.analyze(small, w2, h2, thresholdSigma = 6.0, maxComponents = 4000)
            fun ring(cx: Double, cy: Double, r: Double): Pair<Double, Double> {
                var s = 0.0; var s2 = 0.0; var n = 0
                for (ring in 0 until 3) for (k in 0 until 24) {
                    val rr = r * (1.0 + 0.25 * ring); val a = k * Math.PI * 2 / 24.0
                    val xx = (cx + rr * Math.cos(a)).toInt(); val yy = (cy + rr * Math.sin(a)).toInt()
                    if (xx in 0 until w2 && yy in 0 until h2) { val v = small[yy * w2 + xx].toDouble(); s += v; s2 += v * v; n++ }
                }
                val m = if (n > 0) s / n else Double.MAX_VALUE
                return m to if (n > 0) kotlin.math.sqrt((s2 / n - m * m).coerceAtLeast(0.0)) else Double.MAX_VALUE
            }
            val kept = dsmall.detections.filter { it.aspect < 2.0 && it.area in 2..40 && !it.saturated }.mapNotNull { d ->
                val (bg, sd) = ring(d.x, d.y, kotlin.math.max(5.0, kotlin.math.sqrt(d.area.toDouble()) * 2.0))
                if (bg > 0.28 || sd > 0.10 || d.peak < bg + 0.06) null
                else Triple(d.x, d.y, d.peak - bg)
            }.sortedByDescending { it.third }
            println("PROBE_SIM det=${dsmall.detections.size} kept=${kept.size}")
            kept.take(8).forEach { println("  PROBE top x=%.0f y=%.0f contrast=%.3f".format(it.first, it.second, it.third)) }
        }
    }
}
