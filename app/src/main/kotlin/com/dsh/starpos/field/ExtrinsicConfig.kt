// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.field

import android.content.Context
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.apply
import com.dsh.starpos.astro.rotAngleDeg
import java.io.File
import kotlin.math.sqrt

/**
 * 相机 ↔ IMU 外参修正（需求 FR-03）。
 *
 * 传感器朝向（0/90/180/270）只解决整数部分；剩下的安装/模块小倾斜必须逐台标定。
 * 本机（Redmi 24122RKC7C）实测：不修正时定位误差约 293 km，用本文件给出的
 * 小角度旋转向量 (rx, ry, rz) 修正后，三组真值数据误差 1.8–20.2 km。
 *
 * 配置文件：`filesDir/extrinsic.json`，`{"rx":…, "ry":…, "rz":…, "note":…}`
 * （单位弧度，作用在"相机坐标系里的重力/天顶方向"上，小角度近似 R ≈ I + [r]×）。
 *
 * **没有配置文件时不做任何修正**，并在 UI 标出"未标定"——错误的确定性比错误的数值更危险。
 */
class ExtrinsicConfig(
    val rx: Double,
    val ry: Double,
    val rz: Double,
    val note: String = "",
    val source: String = "file",
    /**
     * 可选的完整 3×3 线性映射（行优先 9 个数）：up_corrected ∝ M · up_est。
     * 比小旋转多吸收"加速度计轴间串扰/刻度误差"。2026-11-20 实测：残差 0.396° → 0.198°。
     */
    val m: DoubleArray? = null,
) {
    /**
     * 修正旋转总量（度），用于界面显示。
     *
     * 带 m 时先把三列正交化再取真正的旋转角；不能再用 trace/3，
     * 否则当前配置会显示 3.99° 而实际约 4.89°。
     */
    val angleDeg: Double get() = if (m != null) {
        rotAngleDeg(orthonormalized(matrix()))
    } else Math.toDegrees(sqrt(rx * rx + ry * ry + rz * rz))

    /** 行优先 3×3 修正矩阵；小旋转时即为 I + [r]×。 */
    fun matrix(): Array<DoubleArray> {
        val mm = m
        return if (mm != null) {
            arrayOf(
                doubleArrayOf(mm[0], mm[1], mm[2]),
                doubleArrayOf(mm[3], mm[4], mm[5]),
                doubleArrayOf(mm[6], mm[7], mm[8]),
            )
        } else {
            arrayOf(
                doubleArrayOf(1.0, -rz, ry),
                doubleArrayOf(rz, 1.0, -rx),
                doubleArrayOf(-ry, rx, 1.0),
            )
        }
    }

    /**
     * 两个外参作用到相机系方向上的最大夹角（度）。
     * 安全闸应使用这个量，而不是 rx/ry/rz 的差。
     */
    fun maxMappingDiffDeg(other: ExtrinsicConfig?): Double {
        if (other == null) return angleDeg
        val a = matrix()
        val b = other.matrix()
        var maxDiff = 0.0
        for (v in sampleDirections()) {
            val ua = V.unit(apply(a, v))
            val ub = V.unit(apply(b, v))
            val d = Math.toDegrees(V.angle(ua, ub))
            if (d > maxDiff) maxDiff = d
        }
        return maxDiff
    }

    /** 相对旋转角（度）：M_new · M_oldᵀ 的正交化旋转角。 */
    fun relativeRotationDeg(other: ExtrinsicConfig?): Double {
        if (other == null) return angleDeg
        val m = matrix()
        val o = other.matrix()
        val rel = Array(3) { i ->
            DoubleArray(3) { j -> m[i][0] * o[j][0] + m[i][1] * o[j][1] + m[i][2] * o[j][2] }
        }
        return rotAngleDeg(orthonormalized(rel))
    }

    /**
     * 当前修正矩阵的稳定指纹；星垂文件用它判断“是否仍配套当前外参”。
     * 只取矩阵数值，不含 note/source，避免日志变化导致误失效。
     */
    fun fingerprint(): String {
        val mm = matrix()
        return buildString {
            for (row in mm) for (v in row) {
                if (isNotEmpty()) append(',')
                append("%.8f".format(java.util.Locale.US, v))
            }
        }
    }

    /** 对"相机坐标系里的方向向量"施加修正（单位化）。 */
    fun applyTo(up: DoubleArray): DoubleArray {
        val mm = m
        if (mm != null) {
            val mat = arrayOf(
                doubleArrayOf(mm[0], mm[1], mm[2]),
                doubleArrayOf(mm[3], mm[4], mm[5]),
                doubleArrayOf(mm[6], mm[7], mm[8]),
            )
            return V.unit(apply(mat, up))
        }
        val mat = arrayOf(
            doubleArrayOf(1.0, -rz, ry),
            doubleArrayOf(rz, 1.0, -rx),
            doubleArrayOf(-ry, rx, 1.0),
        )
        return V.unit(apply(mat, up))
    }

    fun toJson(): String {
        val mPart = m?.let { mm -> ",\"m\":[" + mm.joinToString(",") + "]" } ?: ""
        return """{"rx":$rx,"ry":$ry,"rz":$rz,"note":"$note","source":"$source"$mPart}"""
    }

    private fun orthonormalized(mat: Array<DoubleArray>): Array<DoubleArray> {
        // 取列向量做 Gram-Schmidt；m 可能含刻度/轴间串扰，但方向比较只需要它的旋转部分。
        val c0 = V.unit(doubleArrayOf(mat[0][0], mat[1][0], mat[2][0]))
        val raw1 = doubleArrayOf(mat[0][1], mat[1][1], mat[2][1])
        val c1 = V.unit(V.sub(raw1, V.scale(c0, V.dot(c0, raw1))))
        val c2 = V.cross(c0, c1)
        return arrayOf(
            doubleArrayOf(c0[0], c1[0], c2[0]),
            doubleArrayOf(c0[1], c1[1], c2[1]),
            doubleArrayOf(c0[2], c1[2], c2[2]),
        )
    }

    private fun sampleDirections(): List<DoubleArray> {
        val dirs = ArrayList<DoubleArray>()
        // 6 轴 + 8 个角方向 + 12 个面对角方向，足够覆盖门闸需要检出的最坏方向。
        dirs += listOf(
            doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(-1.0, 0.0, 0.0),
            doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.0, -1.0, 0.0),
            doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, -1.0),
        )
        for (x in doubleArrayOf(-1.0, 1.0)) for (y in doubleArrayOf(-1.0, 1.0)) for (z in doubleArrayOf(-1.0, 1.0)) {
            dirs += V.unit(doubleArrayOf(x, y, z))
        }
        for (a in 0..2) for (b in a + 1..2) for (sa in doubleArrayOf(-1.0, 1.0)) for (sb in doubleArrayOf(-1.0, 1.0)) {
            val v = doubleArrayOf(0.0, 0.0, 0.0)
            v[a] = sa; v[b] = sb
            dirs += V.unit(v)
        }
        return dirs
    }

    companion object {
        const val FILE = "extrinsic.json"

        /**
         * 查找顺序（不再从 APK assets 读取任何调试机参数）：
         *  1. 内部私有目录（App 自标定写入，`/data/data/<pkg>/files/extrinsic.json`）
         *  2. 外部私有目录（adb push 方便，`/sdcard/Android/data/<pkg>/files/extrinsic.json`）
         * 首次安装由 DeviceParams 写入零值文件；升级不覆盖已有文件。
         */
        fun load(context: Context): ExtrinsicConfig? {
            load(File(context.filesDir, FILE))?.let { return it }
            context.getExternalFilesDir(null)?.let { dir ->
                load(File(dir, FILE))?.let { return it }
            }
            return null
        }

        /** 合理的修正量上限：超过 15° 说明标定数据有问题，直接忽略（沿用下一来源）。 */
        private const val MAX_PLAUSIBLE_DEG = 15.0

        fun load(file: File): ExtrinsicConfig? {
            if (!file.isFile) return null
            return runCatching {
                val m = JsonText.parse(file.readText()).asMap()
                // 可选完整矩阵 m（9 个数）：比小角度更准，能吸收刻度/轴间串扰
                val mMatrix = (m["m"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
                    ?.takeIf { it.size == 9 }?.toDoubleArray()
                val cfg = ExtrinsicConfig(
                    rx = m.num("rx"), ry = m.num("ry"), rz = m.num("rz"),
                    note = m.str("note"), source = m.str("source", "file"),
                    m = mMatrix,
                )
                // 早期自动标定曾写出 137°/161° 的垃圾值，载入时必须拦住
                if (cfg.angleDeg > MAX_PLAUSIBLE_DEG) null else cfg
            }.getOrNull()
        }
    }
}
