// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.DeviceFrame
import com.dsh.starpos.astro.FrameAnalyzer
import com.dsh.starpos.astro.HandEye
import com.dsh.starpos.astro.PlateSolver
import com.dsh.starpos.astro.SkyIndex
import com.dsh.starpos.astro.StarSolveParams
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.transpose
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.ExtrinsicEstimator
import com.dsh.starpos.field.FrameMeta
import java.io.File
import kotlin.math.max
import kotlin.math.sqrt
import org.junit.Test

/**
 * 12 月 7 日 ext-cam0-session-20261207-032514 的手眼自举稳定性诊断。
 *
 * 重新收集与 ExtrinsicEstimator 相同的相邻帧对，然后做：
 *  - 全部帧对；
 *  - 留一帧对；
 *  - 全部 5 对 / 4 对子集。
 * 输出外参修正角分布，判断 1.37° 是否由少数帧对牵引。
 */
class ExtrinsicBootstrapTest {

    data class HandPair(val label: String, val a: Array<DoubleArray>, val b: Array<DoubleArray>)

    private fun mul(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> {
        val o = Array(3) { DoubleArray(3) }
        for (i in 0..2) for (j in 0..2) for (k in 0..2) o[i][j] += a[i][k] * b[k][j]
        return o
    }

    private fun collect(zip: File): List<HandPair> {
        val out = ArrayList<HandPair>()
        BundleReader.open(zip).use { reader ->
            val intr = reader.manifest.intrinsics ?: return@use
            val imu = reader.readImu()
            val index = SkyIndex(Fixtures.catalog)
            val solved = ArrayList<Pair<FrameMeta, Array<DoubleArray>>>()
            for (m in reader.frameMetas()) {
                val expEnd = m.sensorTimestampNs + m.exposureNs
                val expRows = imu.filter { it.tNs in m.sensorTimestampNs..expEnd }
                val expGyro = if (expRows.isEmpty()) Double.NaN else
                    expRows.map { sqrt(it.gx * it.gx + it.gy * it.gy + it.gz * it.gz) }.average()
                if (!expGyro.isNaN() && expGyro > 0.02) continue
                val f = reader.loadFrame(m.index)
                val cam = intr.toCameraIntrinsics(f.width, f.height)
                val solver = PlateSolver(
                    index, cam,
                    triangleMagLimit = StarSolveParams.triangleMag(cam),
                    maxResidualArcsec = max(60.0, 2.0 * 206264.8 / cam.fx),
                )
                var sol: com.dsh.starpos.astro.PlateSolution? = null
                for (thr in (doubleArrayOf(9.0) + StarSolveParams.thresholds(cam))) {
                    val det = FrameAnalyzer.analyze(
                        f.luminance, f.width, f.height,
                        thresholdSigma = thr, medianPrefilter = false,
                    )
                    val starLike = det.detections.filter { StarSolveParams.accept(it, cam) }
                    val attempt = runCatching {
                        solver.solve(
                            starLike,
                            maxImageStars = StarSolveParams.maxImageStars(cam),
                            matchToleranceDeg = StarSolveParams.matchToleranceDeg(cam),
                        )
                    }.getOrNull()
                    if (attempt != null && attempt.matchedStars >= 4) {
                        sol = attempt
                        break
                    }
                }
                if (sol != null) solved.add(m to sol.rotation)
            }
            for (i in 0 until solved.size - 1) {
                val (m0, r0) = solved[i]
                val (m1, r1) = solved[i + 1]
                val a = mul(transpose(r0), r1)
                val g = HandEye.integrateGyroDebiased(
                    imu, m0.sensorTimestampNs, m1.sensorTimestampNs, m0.exposureNs,
                ) ?: continue
                out.add(HandPair("${m0.index}->${m1.index}", a, g))
            }
        }
        return out
    }

    private fun correction(pairs: List<HandPair>): Array<DoubleArray>? {
        val x = HandEye.solve(pairs.map { it.a to it.b }) ?: return null
        val x0 = DeviceFrame.cameraFromDevice(90)
        return mul(x, transpose(x0))
    }

    private fun angleDeg(corr: Array<DoubleArray>): Double =
        Math.toDegrees(V.norm(HandEye.rotationVector(corr)))

    private fun <T> subsets(list: List<T>, k: Int, start: Int = 0, cur: MutableList<T> = ArrayList(), out: MutableList<List<T>> = ArrayList()): List<List<T>> {
        if (cur.size == k) {
            out.add(cur.toList())
            return out
        }
        for (i in start..list.size - (k - cur.size)) {
            cur.add(list[i])
            subsets(list, k, i + 1, cur, out)
            cur.removeAt(cur.size - 1)
        }
        return out
    }

    private fun summarize(name: String, vals: List<Double>) {
        if (vals.isEmpty()) { println("$name: 无有效解"); return }
        val s = vals.sorted()
        println("$name: n=${s.size} min=%.3f° p25=%.3f° median=%.3f° p75=%.3f° max=%.3f°".format(
            s.first(), s[s.size / 4], s[s.size / 2], s[s.size * 3 / 4], s.last(),
        ))
    }

    @Test
    fun `bootstrap hand-eye on 20261207 ext package`() {
        val zip = File("../field-inbox/ext-cam0-session-20261207-032514.zip")
        if (!zip.isFile) {
            println("缺少 $zip，跳过自举")
            return
        }
        val pairs = collect(zip)
        println("重新收集帧对=${pairs.size}: ${pairs.joinToString { it.label }}")
        val all = correction(pairs)
        println("全部帧对手眼修正=%s".format(all?.let { "%.3f°".format(angleDeg(it)) } ?: "null"))
        BundleReader.open(zip).use { r ->
            val est = ExtrinsicEstimator.estimate(r, Fixtures.catalog)
            println("ExtrinsicEstimator 原结果: ${est.message}; pairs=${est.pairsUsed}; angle=${est.config?.angleDeg}")
        }
        if (pairs.size >= 2) {
            val loo = pairs.indices.mapNotNull { i ->
                correction(pairs.filterIndexed { j, _ -> j != i })?.let { angleDeg(it) }
            }
            summarize("留一帧对", loo)
            val detail = pairs.indices.mapNotNull { i ->
                correction(pairs.filterIndexed { j, _ -> j != i })?.let {
                    "去掉 ${pairs[i].label}=%.3f°".format(angleDeg(it))
                }
            }
            println("留一明细: ${detail.joinToString("；")}")
        }
        for (k in listOf(5, 4)) {
            if (pairs.size >= k) {
                val vals = subsets(pairs, k).mapNotNull { sub -> correction(sub)?.let { angleDeg(it) } }
                summarize("全部 $k 对子集", vals)
            }
        }
        // 按顺序前后半段，检查时间漂移
        if (pairs.size >= 6) {
            val h = pairs.size / 2
            println("前半 %d 对=%s".format(h, correction(pairs.take(h))?.let { "%.3f°".format(angleDeg(it)) } ?: "null"))
            println("后半 %d 对=%s".format(pairs.size - h, correction(pairs.drop(h))?.let { "%.3f°".format(angleDeg(it)) } ?: "null"))
        }
    }
}
