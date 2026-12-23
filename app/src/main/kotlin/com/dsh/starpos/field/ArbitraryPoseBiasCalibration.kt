// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.field

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt
import org.apache.commons.math3.linear.Array2DRowRealMatrix
import org.apache.commons.math3.linear.EigenDecomposition

/**
 * 任意姿态加速度计零偏拟合（0.9.132 实验/主流程）。
 *
 * 旧六面法要求每个轴大致正对重力并取主轴平均；本方法只要求每次静止、姿态方向尽量分散：
 *   a_i = b + g u_i,  |u_i| = 1,  i = 1..N
 * 其中 a_i 是第 i 个静止姿态的加速度均值（设备系 m/s²），b 为零偏，g 为拟合的重力模长。
 * 通过最小化径向残差 Σ(||a_i - b|| - g)^2 同时求 b、g；不需要知道/记录每个姿态的欧拉角，
 * 也不要求桌面水平、不要求六面正对 ±X/±Y/±Z，因此对手机按键/镜头凸起造成的少量倾斜不敏感。
 *
 * 模型边界：这里只拟合 3 个零偏 + 1 个重力模长，假设刻度/轴间接近单位阵；
 * 3×3 刻度/轴间项仍由 AccelMapCalibration/星空自标定处理。若设备刻度/轴间误差明显，
 * 径向残差会偏大并在 warnings 中提示，而不是把它误吸收进零偏。
 */
object ArbitraryPoseBiasCalibration {
    const val MIN_POSES = 6
    const val MAX_RECOMMENDED = 12
    const val POSE_STD_WARN_MPS2 = 0.08
    const val RESIDUAL_RMS_WARN_MPS2 = 0.08
    private const val NOMINAL_G = 9.80665

    class Result(
        val bias: DoubleArray,
        val g: Double,
        /** 径向残差 RMS（m/s²）：||a_i-b|| - g。 */
        val rmsMps2: Double,
        val maxResidualMps2: Double,
        /** 每个姿态的径向残差（m/s²），顺序与输入一致。 */
        val residualsMps2: List<Double>,
        val poseCount: Int,
        val converged: Boolean,
        val warnings: List<String>,
    ) {
        val biasMagMg: Double get() = sqrt(bias[0] * bias[0] + bias[1] * bias[1] + bias[2] * bias[2]) / NOMINAL_G * 1000.0
        val biasMagMps2: Double get() = sqrt(bias[0] * bias[0] + bias[1] * bias[1] + bias[2] * bias[2])
        /** 零偏模长/重力模长对应的最大倾斜补偿角（度）。 */
        val tiltErrorDeg: Double get() = Math.toDegrees(atan(biasMagMps2 / g))
    }

    /**
     * @param samples 每个静止姿态的三轴加速度均值（m/s²）
     * @param poseStds 可选：每个姿态采集期间的抖动标准差（m/s²，三轴合并）；只用于警告
     * @return 拟合结果；样本不足/非有限/数值奇异时返回 null
     */
    fun solve(samples: List<DoubleArray>, poseStds: List<Double> = emptyList()): Result? {
        if (samples.size < MIN_POSES) return null
        for (v in samples) {
            if (v.size != 3 || v.any { !it.isFinite() }) return null
        }
        val n = samples.size
        val warnings = ArrayList<String>()

        // ---- 初值：代数球面拟合（把 ||a-b||²=g² 展开成 4 个未知量的线性最小二乘）----
        // 2 a·b - c = ||a||²，其中 c = ||b||² - g²。
        val normal = Array(4) { DoubleArray(4) }
        val rhs = DoubleArray(4)
        for (a in samples) {
            val row = doubleArrayOf(2.0 * a[0], 2.0 * a[1], 2.0 * a[2], -1.0)
            val y = a[0] * a[0] + a[1] * a[1] + a[2] * a[2]
            for (i in 0 until 4) {
                rhs[i] += row[i] * y
                for (j in 0 until 4) normal[i][j] += row[i] * row[j]
            }
        }
        var b = DoubleArray(3)
        var g = 0.0
        val initial = solve4(normal, rhs)
        if (initial != null) {
            val g2 = initial[0] * initial[0] + initial[1] * initial[1] + initial[2] * initial[2] - initial[3]
            if (g2.isFinite() && g2 > 1e-6) {
                b = doubleArrayOf(initial[0], initial[1], initial[2])
                g = sqrt(g2)
            }
        }
        if (g <= 0.0) {
            // 退化覆盖时代数解不可靠：用均值中心 + 平均半径作初值，让 LM/覆盖警告接手。
            for (a in samples) for (i in 0..2) b[i] += a[i] / n
            var rsum = 0.0
            for (a in samples) rsum += sqrt(
                (a[0] - b[0]) * (a[0] - b[0]) +
                    (a[1] - b[1]) * (a[1] - b[1]) +
                    (a[2] - b[2]) * (a[2] - b[2]),
            )
            g = rsum / n
            if (!g.isFinite() || g <= 1e-6) return null
        }

        fun residualsFor(bb: DoubleArray, gg: Double): DoubleArray = DoubleArray(n) { i ->
            val a = samples[i]
            val d = sqrt(
                (a[0] - bb[0]) * (a[0] - bb[0]) +
                    (a[1] - bb[1]) * (a[1] - bb[1]) +
                    (a[2] - bb[2]) * (a[2] - bb[2]),
            )
            d - gg
        }
        fun costOf(bb: DoubleArray, gg: Double): Double {
            val r = residualsFor(bb, gg)
            var s = 0.0
            for (x in r) s += x * x
            return s
        }

        // ---- Levenberg–Marquardt：解 4 个未知量 (bx, by, bz, g) ----
        var lambda = 1e-3
        var cost = costOf(b, g)
        var converged = false
        for (iter in 0 until 100) {
            val jtj = Array(4) { DoubleArray(4) }
            val jtr = DoubleArray(4)
            for (a in samples) {
                val dx = a[0] - b[0]; val dy = a[1] - b[1]; val dz = a[2] - b[2]
                val d = sqrt(dx * dx + dy * dy + dz * dz)
                if (d < 1e-9) continue
                val r = d - g
                val j = doubleArrayOf(-dx / d, -dy / d, -dz / d, -1.0)
                for (p in 0 until 4) {
                    jtr[p] += j[p] * r
                    for (q in 0 until 4) jtj[p][q] += j[p] * j[q]
                }
            }
            var accepted = false
            var lastDelta = DoubleArray(4)
            for (attempt in 0 until 12) {
                val aug = Array(4) { i -> DoubleArray(4) { j -> jtj[i][j] + if (i == j) lambda * (jtj[i][i] + 1e-9) else 0.0 } }
                val rhsStep = DoubleArray(4) { -jtr[it] }
                val delta = solve4(aug, rhsStep)
                if (delta == null) {
                    lambda *= 10.0
                    continue
                }
                val nb = doubleArrayOf(b[0] + delta[0], b[1] + delta[1], b[2] + delta[2])
                val ng = g + delta[3]
                if (!ng.isFinite() || ng <= 1e-6) {
                    lambda *= 10.0
                    continue
                }
                val nc = costOf(nb, ng)
                if (nc.isFinite() && nc <= cost) {
                    b = nb; g = ng; cost = nc
                    lastDelta = delta
                    lambda = (lambda / 3.0).coerceAtLeast(1e-12)
                    accepted = true
                    break
                }
                lambda = (lambda * 10.0).coerceAtMost(1e12)
            }
            if (!accepted) break
            val stepNorm = sqrt(lastDelta.sumOf { it * it })
            if (stepNorm < 1e-11) {
                converged = true
                break
            }
        }
        if (!converged) {
            // 小残差/小步长也可能因浮点精度没触发严格阈值；只要不是明显未收敛且拟合合理，仍给结果。
            val grad = DoubleArray(4)
            for (a in samples) {
                val dx = a[0] - b[0]; val dy = a[1] - b[1]; val dz = a[2] - b[2]
                val d = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-9)
                val r = d - g
                val j = doubleArrayOf(-dx / d, -dy / d, -dz / d, -1.0)
                for (p in 0 until 4) grad[p] += j[p] * r
            }
            val gradNorm = sqrt(grad.sumOf { it * it })
            converged = gradNorm < 1e-5 || sqrt(cost / n) < 1e-3
        }

        // ---- 质量检查/覆盖评估 ----
        val residuals = residualsFor(b, g)
        val rms = sqrt(cost / n)
        val maxRes = residuals.maxOfOrNull { abs(it) } ?: 0.0
        if (samples.size < 8) warnings.add("仅 ${samples.size} 个姿态：建议 8–12 个不同朝向，结果更稳健")
        if (abs(g - NOMINAL_G) > 0.5) {
            warnings.add("估出重力 %.3f m/s²，偏离标称 9.807 较多；检查是否静止/姿态是否覆盖各方向".format(g))
        }
        if (rms > RESIDUAL_RMS_WARN_MPS2) {
            warnings.add(
                "径向残差 RMS %.3f m/s² 偏大：可能姿态抖动/温漂、或刻度/轴间非单位阵（本模型只拟合零偏+重力模长）".format(rms),
            )
        }
        val worst = residuals.indices.maxByOrNull { abs(residuals[it]) }
        if (worst != null && abs(residuals[worst]) > max(0.12, 3.0 * rms)) {
            warnings.add("姿态 #${worst + 1} 残差最大 %.3f m/s²（%.1f mg），建议重采该姿态".format(
                abs(residuals[worst]), abs(residuals[worst]) / NOMINAL_G * 1000.0))
        }
        for (i in poseStds.indices) {
            if (poseStds[i] > POSE_STD_WARN_MPS2) {
                warnings.add("姿态 #${i + 1} 采集抖动 %.3f m/s² 偏大，可能影响零偏".format(poseStds[i]))
            }
        }

        // 方向覆盖：u_i=(a_i-b)/|a_i-b| 的散布矩阵特征值。理想六面 ±轴各占 1/3；
        // 近似共线/共面时最小特征值接近 0，此时球心（零偏）在退化方向上不可观测/病态。
        val scatter = Array(3) { DoubleArray(3) }
        for (a in samples) {
            val dx = a[0] - b[0]; val dy = a[1] - b[1]; val dz = a[2] - b[2]
            val d = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-12)
            val u = doubleArrayOf(dx / d, dy / d, dz / d)
            for (p in 0..2) for (q in 0..2) scatter[p][q] += u[p] * u[q] / n
        }
        val eig = eigen3(scatter) // ascending
        if (eig[0] < 0.03 || eig[1] < 0.08) {
            warnings.add(
                "姿态方向覆盖不足（特征值 %.3f/%.3f/%.3f）：请增加不同朝向，尤其不同倾斜方向/侧放/斜靠".format(
                    eig[0], eig[1], eig[2]),
            )
        }

        return Result(b, g, rms, maxRes, residuals.toList(), n, converged, warnings)
    }

    private fun max(a: Double, b: Double): Double = if (a > b) a else b

    /** 4×4 高斯消元（部分选主元）；奇异返回 null。solve 修改的是副本，不动输入。 */
    private fun solve4(a0: Array<DoubleArray>, b0: DoubleArray): DoubleArray? {
        val a = Array(4) { a0[it].copyOf() }
        val b = b0.copyOf()
        for (col in 0 until 4) {
            var pivot = col
            for (r in col + 1 until 4) if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
            if (abs(a[pivot][col]) < 1e-14) return null
            if (pivot != col) {
                val tr = a[pivot]; a[pivot] = a[col]; a[col] = tr
                val tb = b[pivot]; b[pivot] = b[col]; b[col] = tb
            }
            val div = a[col][col]
            for (c in col until 4) a[col][c] /= div
            b[col] /= div
            for (r in 0 until 4) {
                if (r == col) continue
                val f = a[r][col]
                if (f == 0.0) continue
                for (c in col until 4) a[r][c] -= f * a[col][c]
                b[r] -= f * b[col]
            }
        }
        return b
    }

    /** 3×3 实对称矩阵特征值，升序返回（commons-math3 已随项目打包）。 */
    private fun eigen3(m0: Array<DoubleArray>): DoubleArray =
        EigenDecomposition(Array2DRowRealMatrix(m0)).realEigenvalues.sortedArray()
}
