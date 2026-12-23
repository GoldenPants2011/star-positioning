// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.astro

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * 最原始的“向量夹角”几何检查/求解：
 *  - 不直接在像素上量距离，而是把星点经内参反投影（以及折射改正）变成长度为 1 的相机向量 c_i；
 *  - 星表单位向量为 s_i；
 *  - 对每一对匹配星计算实测夹角 θ_ij=acos(c_i·c_j) 与理论夹角 φ_ij=acos(s_i·s_j)；
 *  - 任意两星还可以单独构造一个候选姿态 R_ij（相机正交基 → 星表正交基）；
 *    在所有 R_ij 中找支持星数最多的候选，再用其内点做 Wahba 精化。
 *
 * 夹角是旋转不变量，因此星对夹角残差不能区分整体旋转；真正给出姿态时必须像本文件这样
 * 用相机向量与星表向量的对应关系做正交基/Procrustes 对齐。
 */
object StarPairGeometry {
    data class StarPairResidual(
        val i: Int,
        val j: Int,
        val measuredRad: Double,
        val catalogRad: Double,
        val residualArcsec: Double,
    )

    data class StarPairSolution(
        val rotation: Array<DoubleArray>,
        val sourceI: Int,
        val sourceJ: Int,
        val support: Int,
        val total: Int,
        val rmsArcsec: Double,
    )

    data class StarPairAudit(
        val pairs: Int,
        val rmsArcsec: Double,
        val medianAbsArcsec: Double,
        val maxAbsArcsec: Double,
        val worstI: Int,
        val worstJ: Int,
        /**
         * 星对候选姿态里支持度最高的一个：有多少颗匹配星在它的 [toleranceArcsec] 内，
         * 以及它与正式 Wahba 姿态的夹角（度）。
         */
        val consensusSupport: Int,
        val consensusTotal: Int,
        val consensusDiffDeg: Double,
        val consensusRmsArcsec: Double,
        val starPairConsensusSourceI: Int,
        val starPairConsensusSourceJ: Int,
    )

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    )

    private fun unit(v: DoubleArray): DoubleArray? {
        val n = sqrt(dot(v, v))
        if (n < 1e-12) return null
        return doubleArrayOf(v[0] / n, v[1] / n, v[2] / n)
    }

    private fun subScaled(a: DoubleArray, b: DoubleArray, k: Double) =
        doubleArrayOf(a[0] - k * b[0], a[1] - k * b[1], a[2] - k * b[2])

    /** 由两个非共线向量构造右手正交基，列为基向量。 */
    private fun basis(a: DoubleArray, b: DoubleArray): Array<DoubleArray>? {
        val e1 = unit(a) ?: return null
        val e2 = unit(subScaled(b, e1, dot(b, e1))) ?: return null
        val e3 = unit(cross(e1, e2)) ?: return null
        return arrayOf(
            doubleArrayOf(e1[0], e2[0], e3[0]),
            doubleArrayOf(e1[1], e2[1], e3[1]),
            doubleArrayOf(e1[2], e2[2], e3[2]),
        )
    }

    private fun transpose(m: Array<DoubleArray>): Array<DoubleArray> =
        Array(3) { i -> DoubleArray(3) { j -> m[j][i] } }

    private fun matMul(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> {
        val c = Array(3) { DoubleArray(3) }
        for (i in 0..2) for (j in 0..2) for (k in 0..2) c[i][j] += a[i][k] * b[k][j]
        return c
    }

    private fun angleRad(c: DoubleArray, s: DoubleArray): Double =
        acos(dot(c, s).coerceIn(-1.0, 1.0))

    /**
     * 任意两星对应 (c1→s1, c2→s2) 解一个候选旋转。
     * 两向量夹角不一致时，这是把相机正交基转到星表正交基的最小二乘候选之一；
     * 返回 det=+1 的正常旋转。
     */
    fun rotationFromStarPair(
        c1: DoubleArray,
        c2: DoubleArray,
        s1: DoubleArray,
        s2: DoubleArray,
    ): Array<DoubleArray>? {
        val ca = basis(c1, c2) ?: return null
        val sa = basis(s1, s2) ?: return null
        return matMul(sa, transpose(ca))
    }

    fun starPairResiduals(cam: List<DoubleArray>, sky: List<DoubleArray>): List<StarPairResidual> {
        require(cam.size == sky.size)
        val out = ArrayList<StarPairResidual>()
        for (i in 0 until cam.size) for (j in i + 1 until cam.size) {
            val measured = angleRad(cam[i], cam[j])
            val catalog = angleRad(sky[i], sky[j])
            out.add(
                StarPairResidual(i, j, measured, catalog, (measured - catalog) * 206264.80624709636),
            )
        }
        return out
    }

    /**
     * 在所有两星候选中找支持星数最多者，并在内点上做 Wahba 精化。
     *
     * 性能优化：候选循环里只做点乘阈值判支持和残差评分，不在每个候选上调用 SVD/Wahba；
     * 整轮结束只对最佳候选做一次（必要时再一次）Wahba 精化。两星夹角残差超过
     * [toleranceArcsec]*2 的坏对直接跳过，避免坏匹配浪费时间。
     */
    fun consensus(
        cam: List<DoubleArray>,
        sky: List<DoubleArray>,
        toleranceArcsec: Double = 600.0,
        weights: DoubleArray? = null,
    ): StarPairSolution? {
        val n = cam.size
        if (n < 3 || n != sky.size) return null
        if (weights != null) require(weights.size == n)
        val tolRad = Math.toRadians(toleranceArcsec / 3600.0)
        val cosTol = kotlin.math.cos(tolRad)
        val pairRes = Array(n) { i -> DoubleArray(n) { j ->
            if (i < j) (angleRad(cam[i], cam[j]) - angleRad(sky[i], sky[j])) * 206264.80624709636 else 0.0
        } }
        val pairGate = toleranceArcsec * 2.0
        var bestRaw: Array<DoubleArray>? = null
        var bestI = -1; var bestJ = -1
        var bestInliers: IntArray = IntArray(0)
        var bestScore = Double.POSITIVE_INFINITY
        for (i in 0 until n) for (j in i + 1 until n) {
            if (abs(pairRes[i][j]) > pairGate) continue
            val r = rotationFromStarPair(cam[i], cam[j], sky[i], sky[j]) ?: continue
            var support = 0
            var sumSq = 0.0
            val inlierList = ArrayList<Int>(n)
            for (k in 0 until n) {
                val rc = apply(r, cam[k])
                val d = dot(rc, sky[k])
                if (d >= cosTol) {
                    support++
                    inlierList.add(k)
                    val a = angleRad(rc, sky[k])
                    sumSq += a * a
                }
            }
            if (support < 3) continue
            if (support > bestInliers.size || (support == bestInliers.size && sumSq < bestScore)) {
                bestRaw = r
                bestI = i; bestJ = j
                bestInliers = inlierList.toIntArray()
                bestScore = sumSq
            }
        }
        val raw = bestRaw ?: return null
        fun refine(inliers: IntArray): Array<DoubleArray> {
            val w = weights?.let { ws -> inliers.map { ws[it] }.toDoubleArray() }
            return runCatching {
                if (inliers.size >= 3) Attitude.wahba(inliers.map { cam[it] }, inliers.map { sky[it] }, w) else raw
            }.getOrDefault(raw)
        }
        var inliers = bestInliers
        var refined = refine(inliers)
        // 精化后支持集可能变化，最多再精化一次
        repeat(2) {
            val next = (0 until n).filter { angleRad(apply(refined, cam[it]), sky[it]) <= tolRad }.toIntArray()
            if (next.size < 3 || next.contentEquals(inliers)) return@repeat
            inliers = next
            refined = refine(inliers)
        }
        val res = DoubleArray(n) { angleRad(apply(refined, cam[it]), sky[it]) }
        val finalInliers = (0 until n).filter { res[it] <= tolRad }
        return StarPairSolution(
            rotation = refined, sourceI = bestI, sourceJ = bestJ,
            support = finalInliers.size, total = n,
            rmsArcsec = Math.toDegrees(rmsOf(res, finalInliers)) * 3600.0,
        )
    }

    private fun rmsOf(res: DoubleArray, inliers: List<Int>): Double {
        if (inliers.isEmpty()) return Double.NaN
        return sqrt(inliers.sumOf { res[it] * res[it] } / inliers.size)
    }

    /** 给 PlateSolver 的最终姿态增加一个星对夹角的独立审计。 */
    fun audit(
        rotation: Array<DoubleArray>,
        cam: List<DoubleArray>,
        sky: List<DoubleArray>,
        toleranceArcsec: Double = 600.0,
        weights: DoubleArray? = null,
    ): StarPairAudit? {
        if (cam.size < 3 || cam.size != sky.size) return null
        val residuals = starPairResiduals(cam, sky)
        if (residuals.isEmpty()) return null
        val rms = sqrt(residuals.sumOf { it.residualArcsec * it.residualArcsec } / residuals.size)
        val median = residuals.map { abs(it.residualArcsec) }.sorted()[residuals.size / 2]
        val worst = residuals.maxByOrNull { abs(it.residualArcsec) } ?: return null
        val c = consensus(cam, sky, toleranceArcsec, weights) ?: return null
        // 用 Rc·Rwahbaᵀ 的迹算完整 SO(3) 旋转角
        val rel = matMul(c.rotation, transpose(rotation))
        val trace = rel[0][0] + rel[1][1] + rel[2][2]
        val fullDiff = Math.toDegrees(acos(((trace - 1) / 2).coerceIn(-1.0, 1.0)))
        return StarPairAudit(
            pairs = residuals.size, rmsArcsec = rms, medianAbsArcsec = median, maxAbsArcsec = abs(worst.residualArcsec),
            worstI = worst.i, worstJ = worst.j,
            consensusSupport = c.support, consensusTotal = c.total,
            consensusDiffDeg = fullDiff, consensusRmsArcsec = c.rmsArcsec,
            starPairConsensusSourceI = c.sourceI, starPairConsensusSourceJ = c.sourceJ,
        )
    }
}
