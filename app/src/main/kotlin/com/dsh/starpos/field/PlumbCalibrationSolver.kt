// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.field

import com.dsh.starpos.astro.Attitude
import com.dsh.starpos.astro.CameraIntrinsics
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.apply
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 室内双铅垂线外参：半自动（方案 B）。
 *
 * 用户只负责在每帧图上粗点两根亮线/暗线的两个端点；算法沿点击线段在垂直方向搜索线脊、
 * 拟合无线条方程；两线交会得相机系铅垂方向，再与同帧 IMU 原始重力做 Wahba，得到外参修正 E。
 * 不修改任何现有配置：只产出候选 ExtrinsicConfig，由上层保存为候选/独立备注。
 */
object PlumbCalibrationSolver {
    data class Tap(val x: Double, val y: Double)
    data class TapPair(val p1: Tap, val p2: Tap)
    data class FittedLine(
        val a: Double,
        val b: Double,
        val c: Double,
        val rmsPx: Double,
        val contrast: Double,
        val samples: Int,
    )

    data class FrameResult(
        val index: Int,
        val line1: FittedLine?,
        val line2: FittedLine?,
        val rawUpCam: DoubleArray?,
        val lineUpCam: DoubleArray?,
        val imuDiffDeg: Double,
        val ok: Boolean,
        val note: String,
    )

    data class Solution(
        val config: ExtrinsicConfig,
        val framesUsed: Int,
        val framesTotal: Int,
        val rmsDeg: Double,
        val maxDeg: Double,
        val residualDeg: DoubleArray,
        val safe: Boolean,
        val reasons: List<String>,
    )

    private fun bilinear(lum: FloatArray, w: Int, h: Int, x: Double, y: Double): Float {
        val xc = x.coerceIn(0.0, (w - 1).toDouble())
        val yc = y.coerceIn(0.0, (h - 1).toDouble())
        val x0 = xc.toInt().coerceAtMost(w - 2)
        val y0 = yc.toInt().coerceAtMost(h - 2)
        val fx = (xc - x0).toFloat()
        val fy = (yc - y0).toFloat()
        val i = y0 * w + x0
        val a = lum[i]; val b = lum[i + 1]; val c = lum[i + w]; val d = lum[i + w + 1]
        return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy
    }

    private fun median(values: DoubleArray): Double {
        if (values.isEmpty()) return 0.0
        val s = values.sorted()
        return s[s.size / 2]
    }

    /**
     * 沿用户点的线段搜索亮点/暗线脊并做总体最小二乘拟合。
     * 线方程 a*x+b*y+c=0，已归一化 a²+b²=1。
     */
    fun fitLine(
        lum: FloatArray,
        width: Int,
        height: Int,
        tap: TapPair,
        searchRadiusPx: Double? = null,
    ): FittedLine? {
        val dx = tap.p2.x - tap.p1.x
        val dy = tap.p2.y - tap.p1.y
        val length = hypot(dx, dy)
        if (length < 24.0) return null
        val ux = dx / length; val uy = dy / length
        val nx = -uy; val ny = ux
        // 人手点击端点通常偏离真实线几十像素：扩大搜索窗到约线长的15%（20–120px），取窗口内最强线脊
        val radius = searchRadiusPx ?: (length * 0.15).coerceIn(20.0, 120.0)
        val samples = 96
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>(); val cons = ArrayList<Double>()
        for (k in 0 until samples) {
            val t = 0.06 + 0.88 * k / (samples - 1)
            val cx = tap.p1.x + dx * t
            val cy = tap.p1.y + dy * t
            val prof = DoubleArray((radius * 2).toInt() + 1)
            for (s in prof.indices) {
                val off = s - radius.toInt()
                prof[s] = bilinear(lum, width, height, cx + nx * off, cy + ny * off).toDouble()
            }
            // 墙面/天花板有强烈照明渐变；先用一次直线拟合扣掉背景坡度，再找亮脊/暗脊。
            val n = prof.size
            val meanS = (n - 1) / 2.0
            var meanV = 0.0
            for (v in prof) meanV += v
            meanV /= n
            var cov = 0.0; var varS = 0.0
            for (s in prof.indices) {
                val ds = s - meanS
                cov += ds * (prof[s] - meanV)
                varS += ds * ds
            }
            val slope = if (varS > 1e-9) cov / varS else 0.0
            val intercept = meanV - slope * meanS
            var bestS = 0; var best = Double.NEGATIVE_INFINITY
            for (s in prof.indices) {
                val valSig = abs(prof[s] - (intercept + slope * s))
                if (valSig > best) { best = valSig; bestS = s }
            }
            val off = bestS - radius.toInt()
            if (best < 0.004) continue
            xs.add(cx + nx * off); ys.add(cy + ny * off); cons.add(best)
        }
        if (xs.size < 20) return null
        fun fit(pointsX: List<Double>, pointsY: List<Double>): FittedLine {
            val mx = pointsX.average(); val my = pointsY.average()
            var sxx = 0.0; var syy = 0.0; var sxy = 0.0
            for (i in pointsX.indices) {
                val ax = pointsX[i] - mx; val ay = pointsY[i] - my
                sxx += ax * ax; syy += ay * ay; sxy += ax * ay
            }
            // 主方向 = 最大特征值方向；法向取较小特征值方向
            val theta = 0.5 * kotlin.math.atan2(2 * sxy, sxx - syy)
            val dirX = cos(theta); val dirY = sin(theta)
            val a = -dirY; val b = dirX
            val norm = sqrt(a * a + b * b)
            val aa = a / norm; val bb = b / norm
            val cc = -(aa * mx + bb * my)
            var rms = 0.0
            for (i in pointsX.indices) {
                val d = aa * pointsX[i] + bb * pointsY[i] + cc
                rms += d * d
            }
            rms = sqrt(rms / pointsX.size)
            return FittedLine(aa, bb, cc, rms, median(cons.toDoubleArray()), pointsX.size)
        }
        var line = fit(xs, ys)
        // 一次内点剔除重拟合
        val keepIdx = xs.indices.filter { i ->
            abs(line.a * xs[i] + line.b * ys[i] + line.c) <= max(2.0, 2.5 * line.rmsPx)
        }
        if (keepIdx.size >= 20) line = fit(keepIdx.map { xs[it] }, keepIdx.map { ys[it] })
        if (line.rmsPx > 8.0 || line.contrast < 0.006) return null
        return line
    }

    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    )

    /**
     * 一帧：线1/线2 → 相机系铅垂方向 lineUpCam（与 rawUpCam 同号）。
     * K 必须与图像像素尺寸匹配；rawUpCam 为未加外参的相机系重力向上方向（可为 null）。
     */
    fun fitFrame(
        index: Int,
        lum: FloatArray,
        width: Int,
        height: Int,
        intr: CameraIntrinsics,
        rawUpCam: DoubleArray?,
        line1Tap: TapPair,
        line2Tap: TapPair,
    ): FrameResult {
        val l1 = fitLine(lum, width, height, line1Tap)
        val l2 = fitLine(lum, width, height, line2Tap)
        if (l1 == null || l2 == null) {
            return FrameResult(index, l1, l2, rawUpCam, null, Double.NaN, false,
                if (l1 == null) "第1根线未拟合到清晰的亮/暗线脊" else "第2根线未拟合到清晰的亮/暗线脊")
        }
        fun plane(line: FittedLine): DoubleArray {
            val l = doubleArrayOf(line.a, line.b, line.c)
            // K^T · l，K=[[fx,0,cx],[0,fy,cy],[0,0,1]]
            return doubleArrayOf(
                intr.fx * l[0],
                intr.fy * l[1],
                intr.cx * l[0] + intr.cy * l[1] + l[2],
            )
        }
        val m1 = plane(l1); val m2 = plane(l2)
        val n1 = sqrt(m1[0] * m1[0] + m1[1] * m1[1] + m1[2] * m1[2])
        val n2 = sqrt(m2[0] * m2[0] + m2[1] * m2[1] + m2[2] * m2[2])
        val cr = cross(m1, m2)
        val cn = sqrt(cr[0] * cr[0] + cr[1] * cr[1] + cr[2] * cr[2])
        val sinAngle = cn / (n1 * n2).coerceAtLeast(1e-12)
        if (sinAngle < 0.01 || cn < 1e-10) {
            return FrameResult(index, l1, l2, rawUpCam, null, Double.NaN, false,
                "两线几乎平行（消失点太远），请换更大俯仰/滚转或更近拍摄")
        }
        var up = doubleArrayOf(cr[0] / cn, cr[1] / cn, cr[2] / cn)
        if (rawUpCam != null && V.dot(up, rawUpCam) < 0) up = doubleArrayOf(-up[0], -up[1], -up[2])
        val diff = if (rawUpCam != null) Math.toDegrees(acos(V.dot(up, V.unit(rawUpCam)).coerceIn(-1.0, 1.0))) else Double.NaN
        if (rawUpCam == null) return FrameResult(index, l1, l2, rawUpCam, up, Double.NaN, false, "该帧没有有效 IMU 重力")
        if (diff > 15.0) return FrameResult(index, l1, l2, rawUpCam, up, diff, false,
            "线解天顶与 IMU 原始方向差 %.1f° > 15°，可能点错线或两线不平行于重力".format(diff))
        return FrameResult(index, l1, l2, rawUpCam, up, diff, true, "")
    }

    /**
     * 多帧：E * rawUpCam ≈ lineUpCam，Wahba 求外参修正 E。
     * E 作用在相机系（与 ExtrinsicConfig/gravityAt 的约定一致）。
     */
    fun solve(frameResults: List<FrameResult>, note: String = "室内双铅垂线（人工选线）"): Solution? {
        val good = frameResults.filter { it.ok && it.rawUpCam != null && it.lineUpCam != null }
        if (good.size < 3) return null
        val cams = good.map { it.rawUpCam!! }
        val skys = good.map { it.lineUpCam!! }
        val e = runCatching { Attitude.wahba(cams, skys) }.getOrNull() ?: return null
        val angle = acos(((e[0][0] + e[1][1] + e[2][2] - 1) / 2).coerceIn(-1.0, 1.0))
        val factor = if (angle > 1e-9) angle / (2 * sin(angle)) else 0.5
        val rx = (e[2][1] - e[1][2]) * factor
        val ry = (e[0][2] - e[2][0]) * factor
        val rz = (e[1][0] - e[0][1]) * factor
        val m = DoubleArray(9) { k -> e[k / 3][k % 3] }
        val cfg = ExtrinsicConfig(rx, ry, rz, note, "plumb-line-manual", m)
        val residuals = good.map { fr ->
            val pred = V.unit(apply(e, fr.rawUpCam!!))
            Math.toDegrees(acos(V.dot(pred, fr.lineUpCam!!).coerceIn(-1.0, 1.0)))
        }.toDoubleArray()
        val rms = sqrt(residuals.sumOf { it * it } / residuals.size)
        val mx = residuals.maxOrNull() ?: Double.NaN
        val reasons = ArrayList<String>()
        if (good.size < 4) reasons.add("有效帧不足（${good.size} < 4）")
        if (rms > 1.0) reasons.add("外参残差 RMS %.2f° > 1.0°".format(rms))
        if (mx > 2.0) reasons.add("最大帧残差 %.2f° > 2.0°".format(mx))
        if (cfg.angleDeg > 15.0) reasons.add("修正量 %.1f° > 15° 病态".format(cfg.angleDeg))
        return Solution(cfg, good.size, frameResults.size, rms, mx, residuals, reasons.isEmpty(), reasons)
    }
}
