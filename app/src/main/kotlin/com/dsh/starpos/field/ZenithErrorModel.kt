// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.field

import com.dsh.starpos.astro.SkyContext
import com.dsh.starpos.astro.StarCatalog
import com.dsh.starpos.astro.CameraIntrinsics
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.apply
import com.dsh.starpos.astro.norm2pi
import com.dsh.starpos.astro.transpose
import java.io.File
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 天顶误差示意图的数据模型（0.9.135）：
 *
 * - 估计天顶：星光姿态 R_tod ×（IMU 重力 + 外参 + 星垂修正后的 upCam），即 `FrameAnalysis.zenithTod`；
 *   与 PositionSolver 用来求经纬度的 z 完全同一个方向；
 * - GNSS 真天顶（仅当本会话有实时可信 GNSS 真值时）：TOD 下 RA=GAST+λ、Dec=φ，东/北切平面偏移即天顶误差；
 * - GNSS 不可用：不伪造真值/误差！仍绘制估计天顶；放大区原点取本包估计天顶的均值，
 *   显示相对离散（明确标注“非真误差”）。
 */
object ZenithErrorModel {
    const val RAD_TO_ARCSEC = 206264.80624709636

    data class FramePoint(
        val frameIndex: Int,
        val utcMs: Long,
        val estRaDeg: Double,
        val estDecDeg: Double,
        val trueRaDeg: Double?,
        val trueDecDeg: Double?,
        /** 估计 − GNSS 真天顶（东/北切平面，角秒）；GNSS 不可用时为 null。 */
        val errorEastArcsec: Double?,
        val errorNorthArcsec: Double?,
        val errorArcsec: Double?,
        /** 相对本包估计天顶均值的离散（东/北，角秒）；无GNSS时作为放大区示意，明确不是真误差。 */
        val relativeEastArcsec: Double,
        val relativeNorthArcsec: Double,
        val relativeArcsec: Double,
        val rmsArcsec: Double,
        val matched: Int,
        val gravitySigmaDeg: Double,
        val truthErrorKm: Double?,
        /** 星图姿态 camera→TOD（该帧原始拍摄时刻），用于把 RA/Dec 网格/天顶投到星空底图。 */
        val rotationTod: Array<DoubleArray>? = null,
        /** 模型估计天顶（相机系 upForPos，已含外参/星垂）。 */
        val upModelCam: DoubleArray? = null,
        /** GNSS 真天顶在相机系的方向（仅 GNSS 可用；R_tod^T × 真天顶TOD）。 */
        val upTruthCam: DoubleArray? = null,
        /** 该帧相机内参（源图像素坐标口径）。 */
        val camera: CameraIntrinsics? = null,
        /** 该帧匹配星（按亮度降序）；用于底图编号圆/右侧逐星简化数据。 */
        val matchedStars: List<MatchedStarPoint> = emptyList(),
        /** 星对矢量天顶（相机系方向；星对夹角候选共识+Wahba 的 R_pair_tod^T×GNSS真天顶；需要可信GNSS真值）。 */
        val upPairCam: DoubleArray? = null,
        val pairSupport: Int = 0,
        val pairTotal: Int = 0,
        /** 星对矢量天顶与 Wahba 星图真天顶夹角（角秒）；无真值/无星对解时 null。 */
        val pairZenithDiffArcsec: Double? = null,
    )

    data class PackageDiagram(
        val id: String,
        val fileName: String,
        val gnssAvailable: Boolean,
        val truthLatDeg: Double?,
        val truthLonDeg: Double?,
        val truthAccuracyM: Double?,
        val frames: List<FramePoint>,
        val skippedFrames: Int,
        val notes: List<String>,
        val errorMessage: String? = null,
        /** 原始采集包路径：渲染星空底图时按 frameIndex 读取该帧 luminance。 */
        val filePath: String = "",
    ) {
        val usableFrames: Int get() = frames.size

        /** 示意图页数：每页一张真实星空帧（没有可用帧时仍给出1页空图）。 */
        fun pageCount(): Int = if (frames.isEmpty()) 1 else frames.size

        /** 第 page 页对应的真实帧（自动钳制到有效范围）。 */
        fun frameAt(page: Int): FramePoint? {
            if (frames.isEmpty()) return null
            return frames[page.coerceIn(0, frames.size - 1)]
        }

        /** 放大区误差/相对离散的绝对值上限（角秒）。 */
        fun maxMagnitudeArcsec(): Double {
            val vals = if (gnssAvailable) frames.mapNotNull { it.errorArcsec }
            else frames.map { it.relativeArcsec }
            return vals.maxOrNull() ?: 0.0
        }

        fun meanMagnitudeArcsec(): Double {
            val vals = if (gnssAvailable) frames.mapNotNull { it.errorArcsec }
            else frames.map { it.relativeArcsec }
            return if (vals.isEmpty()) 0.0 else vals.average()
        }

        fun rmsOfErrorsArcsec(): Double {
            val vals = if (gnssAvailable) frames.mapNotNull { it.errorArcsec }
            else frames.map { it.relativeArcsec }
            return if (vals.isEmpty()) 0.0 else sqrt(vals.sumOf { it * it } / vals.size)
        }
    }

    private data class Raw(
        val fr: FrameAnalysis,
        val utcMs: Long,
        val estTod: DoubleArray,
        val trueTod: DoubleArray?,
        val gast: Double,
        val upModelCam: DoubleArray?,
        val upTruthCam: DoubleArray?,
        val camera: CameraIntrinsics?,
        val matchedStars: List<MatchedStarPoint>,
        val upPairCam: DoubleArray?,
        val pairSupport: Int,
        val pairTotal: Int,
        val pairZenithDiffArcsec: Double?,
    )

    /**
     * 计算某星包的天顶示意图数据。读取与分析沿用生产 `FieldAnalyzer.analyze`（当前 active catalog/ext/sv）。
     * 只有 index≥0 的真实帧且解出估计天顶才进入 frames；内部叠加帧 index=-1 不重复统计。
     */
    fun analyze(
        file: File,
        catalog: StarCatalog,
        extrinsic: ExtrinsicConfig?,
        starVertical: StarVertical?,
    ): PackageDiagram {
        val fileName = file.name
        return runCatching {
            BundleReader.open(file).use { reader ->
                val a = FieldAnalyzer.analyze(reader, catalog, extrinsic, starVertical, includeStarPairZenith = true)
                val truth = a.truth?.takeIf { it.lat.isFinite() && it.lon.isFinite() && it.lat != 0.0 && it.lon != 0.0 }
                val gnssAvailable = truth != null
                val metas = reader.frameMetas().associateBy { it.index }
                val raw = a.frames.filter { it.index >= 0 && it.zenithTod != null }
                val skipped = a.frames.count { it.index >= 0 && it.zenithTod == null }
                if (raw.isEmpty()) {
                    return@use PackageDiagram(
                        id = fileName, fileName = fileName, gnssAvailable = gnssAvailable,
                        truthLatDeg = truth?.lat, truthLonDeg = truth?.lon, truthAccuracyM = truth?.accuracyM,
                        frames = emptyList(), skippedFrames = skipped,
                        filePath = file.absolutePath,
                        notes = buildList {
                            add("没有可用星光天顶：需有 IMU 重力、可用内参并且星图解出有效姿态。")
                            if (skipped > 0) add("共 $skipped 帧未解出/缺少天顶。")
                            if (!gnssAvailable) add("GNSS 不可用：没有本次会话的实时可信 GNSS 真值。")
                        },
                    )
                }
                // 每帧的估计天顶（TOD）与 GNSS 真天顶；真天顶用该帧时刻的 GAST 计算。
                val raws = raw.mapNotNull { fr ->
                    val meta = metas[fr.index] ?: return@mapNotNull null
                    val est = V.unit(fr.zenithTod!!)
                    val gast = SkyContext.at(meta.utcMs).gast
                    val trueTod = truth?.let { t -> zenithTod(t.lat, t.lon, gast) }
                    val rot = fr.rotationTod
                    val upTruthCam = if (rot != null && trueTod != null) V.unit(apply(transpose(rot), trueTod)) else null
                    Raw(
                        fr, meta.utcMs, est, trueTod, gast,
                        fr.upModelCam?.let { V.unit(it) }, upTruthCam, fr.camera, fr.matchedStars,
                        fr.upPairCam?.let { V.unit(it) }, fr.pairSupport, fr.pairTotal, fr.pairZenithDiffArcsec,
                    )
                }.sortedBy { it.utcMs }
                if (raws.isEmpty()) {
                    return@use PackageDiagram(
                        id = fileName, fileName = fileName, gnssAvailable = gnssAvailable,
                        truthLatDeg = truth?.lat, truthLonDeg = truth?.lon, truthAccuracyM = truth?.accuracyM,
                        frames = emptyList(), skippedFrames = skipped,
                        notes = listOf("帧元数据缺失，无法定位每帧时刻。"),
                        filePath = file.absolutePath,
                    )
                }
                // 把所有帧的天顶旋转到首帧时刻的 TOD 参考（绕地轴 / 赤经增加 GAST首帧−GAST帧）。
                // 否则同一地点不同时间拍摄的帧会因为地球自转而 RA 相差很大，无法公平比较/叠加。
                val refGast = raws.first().gast
                val common = raws.map { r ->
                    val d = refGast - r.gast
                    Raw(
                        r.fr, r.utcMs, rotateRaTod(r.estTod, d), r.trueTod?.let { rotateRaTod(it, d) }, r.gast,
                        r.upModelCam, r.upTruthCam, r.camera, r.matchedStars,
                        r.upPairCam, r.pairSupport, r.pairTotal, r.pairZenithDiffArcsec,
                    )
                }
                // 无GNSS时放大区的参考方向 = 各帧（共同参考时刻）估计天顶单位向量均值；有GNSS时相对项仅作补充字段。
                val refEst = meanUnit(common.map { it.estTod })
                val frames = common.map { r ->
                    val (eRa, eDec) = raDecDeg(r.estTod)
                    val (tRa, tDec) = if (r.trueTod != null) raDecDeg(r.trueTod) else null to null
                    val err = if (r.trueTod != null) tangentArcsec(r.trueTod, r.estTod) else null
                    val rel = tangentArcsec(refEst, r.estTod)
                    FramePoint(
                        frameIndex = r.fr.index,
                        utcMs = r.utcMs,
                        estRaDeg = eRa, estDecDeg = eDec,
                        trueRaDeg = tRa, trueDecDeg = tDec,
                        errorEastArcsec = err?.get(0), errorNorthArcsec = err?.get(1),
                        errorArcsec = if (r.trueTod != null) angleArcsec(r.trueTod, r.estTod) else null,
                        relativeEastArcsec = rel[0], relativeNorthArcsec = rel[1],
                        relativeArcsec = hypot(rel[0], rel[1]),
                        rmsArcsec = r.fr.rmsArcsec, matched = r.fr.matched,
                        gravitySigmaDeg = r.fr.gravitySigmaDeg,
                        truthErrorKm = r.fr.truthErrorKm,
                        rotationTod = r.fr.rotationTod,
                        upModelCam = r.upModelCam,
                        upTruthCam = r.upTruthCam,
                        camera = r.camera,
                        matchedStars = r.matchedStars,
                        upPairCam = r.upPairCam,
                        pairSupport = r.pairSupport,
                        pairTotal = r.pairTotal,
                        pairZenithDiffArcsec = r.pairZenithDiffArcsec,
                    )
                }.sortedBy { it.utcMs }
                val notes = ArrayList<String>()
                if (gnssAvailable) {
                    notes.add("GNSS 真值：%.6f°, %.6f°（±%.1f m）；误差=估计天顶−真天顶（东/北切平面，角秒）；紫菱形=星对矢量天顶（星对共识姿态×GNSS真顶）；各帧已旋转到首帧时刻的 TOD 参考。".format(
                        truth!!.lat, truth.lon, truth.accuracyM))
                } else {
                    notes.add("GNSS 不可用：没有本次会话的实时可信 GNSS 真值；只显示估计天顶，星对矢量天顶不可用（需真天顶方向）；放大区改用“相对估计天顶均值的离散”，不是真误差。各帧已旋转到首帧时刻的 TOD 参考。")
                }
                if (skipped > 0) notes.add("另有 $skipped 帧未解出/缺少天顶，未计入。")
                if (!gnssAvailable && frames.size == 1) notes.add("仅 1 帧可用：相对离散恒为 0，无法评估帧间一致性。")
                if (!gnssAvailable && frames.size >= 2 && frames.maxOf { it.relativeArcsec } > 1800.0) {
                    notes.add("相对离散 >30′：各帧估计天顶彼此严重不一致（常见于旧包/低匹配/当前标定不适用），只能作为异常提示，不是真误差。")
                }
                PackageDiagram(
                    id = fileName, fileName = fileName, gnssAvailable = gnssAvailable,
                    truthLatDeg = truth?.lat, truthLonDeg = truth?.lon, truthAccuracyM = truth?.accuracyM,
                    frames = frames, skippedFrames = skipped, notes = notes,
                    filePath = file.absolutePath,
                )
            }
        }.getOrElse { t ->
            PackageDiagram(
                id = fileName, fileName = fileName, gnssAvailable = false,
                truthLatDeg = null, truthLonDeg = null, truthAccuracyM = null,
                frames = emptyList(), skippedFrames = 0,
                notes = listOf("读取/分析失败：${t.javaClass.simpleName}: ${t.message ?: ""}"),
                errorMessage = t.message ?: t.javaClass.simpleName,
                filePath = file.absolutePath,
            )
        }
    }

    /** 由 GNSS 纬度/经度与该帧 GAST 得到 TOD 真天顶单位向量（与 PositionSolver/星图同一约定）。 */
    fun zenithTod(latDeg: Double, lonDeg: Double, gastRad: Double): DoubleArray =
        V.fromRaDec(norm2pi(gastRad + Math.toRadians(lonDeg)), Math.toRadians(latDeg))

    /** 绕天球赤轴把 TOD 方向旋转 dGast（弧度）：等价于把不同拍摄时刻的赤经归算到同一参考时刻。 */
    fun rotateRaTod(v: DoubleArray, dGastRad: Double): DoubleArray {
        val n = V.unit(v)
        val ra = atan2(n[1], n[0]) + dGastRad
        val dec = asin(n[2].coerceIn(-1.0, 1.0))
        return V.fromRaDec(norm2pi(ra), dec)
    }

    fun raDecDeg(v: DoubleArray): Pair<Double, Double> {
        val n = V.unit(v)
        val ra = Math.toDegrees(atan2(n[1], n[0]).let { if (it < 0) it + 2 * Math.PI else it })
        val dec = Math.toDegrees(asin(n[2].coerceIn(-1.0, 1.0)))
        return ra to dec
    }

    /** 以 refTod 为原点（东/北切平面），targetTod 的偏移 [east,north]（角秒）；小误差近似为切平面向量。 */
    fun tangentArcsec(refTod: DoubleArray, targetTod: DoubleArray): DoubleArray {
        val ref = V.unit(refTod)
        val target = V.unit(targetTod)
        val ra = atan2(ref[1], ref[0])
        val dec = asin(ref[2].coerceIn(-1.0, 1.0))
        val east = doubleArrayOf(-sin(ra), cos(ra), 0.0)
        val north = doubleArrayOf(-sin(dec) * cos(ra), -sin(dec) * sin(ra), cos(dec))
        return doubleArrayOf(
            V.dot(target, east) * RAD_TO_ARCSEC,
            V.dot(target, north) * RAD_TO_ARCSEC,
        )
    }

    /** 两个单位方向夹角（角秒），不经小球近似。 */
    fun angleArcsec(a: DoubleArray, b: DoubleArray): Double {
        val ua = V.unit(a); val ub = V.unit(b)
        val c = V.dot(ua, ub).coerceIn(-1.0, 1.0)
        return acos(c) * RAD_TO_ARCSEC
    }

    fun meanUnit(vectors: List<DoubleArray>): DoubleArray {
        val s = DoubleArray(3)
        for (v in vectors) for (i in 0..2) s[i] += v[i]
        val n = sqrt(s[0] * s[0] + s[1] * s[1] + s[2] * s[2])
        return if (n > 1e-12) doubleArrayOf(s[0] / n, s[1] / n, s[2] / n)
        else vectors.firstOrNull()?.let { V.unit(it) } ?: doubleArrayOf(0.0, 0.0, 1.0)
    }

    /** 给放大区选一个合适的对称量程（角秒）：至少 1″，向上取 1/2/5×10^n。 */
    fun niceArcsecRange(maxAbsArcsec: Double): Double {
        val need = maxOf(maxAbsArcsec * 1.15, 1.0)
        val exp = kotlin.math.floor(kotlin.math.log10(need))
        val base = Math.pow(10.0, exp)
        val f = need / base
        val nice = when {
            f <= 1.0 -> 1.0
            f <= 2.0 -> 2.0
            f <= 5.0 -> 5.0
            else -> 10.0
        }
        return nice * base
    }

    /** 简化展示用：误差/离散水平、帧数等。 */
    fun abs(v: Double?): Double = if (v == null) Double.NaN else abs(v)

    /**
     * 导出当前包全部真实帧的 CSV（不只是一页）。GNSS 不可用时 error_* 留空，
     * mode 列标注 relative_dispersion_only，relative_* 明确是相对估计均值的离散而非真误差。
     */
    fun csv(data: PackageDiagram): String {
        val sb = StringBuilder()
        sb.append("package,frame,utc_ms,mode,est_ra_deg,est_dec_deg,true_ra_deg,true_dec_deg,")
        sb.append("error_east_arcsec,error_north_arcsec,error_arcsec,relative_east_arcsec,relative_north_arcsec,relative_arcsec,")
        sb.append("rms_arcsec,matched,gravity_sigma_deg,truth_error_km,pair_support,pair_total,pair_zenith_diff_arcsec,pair_zenith_available\n")
        val mode = if (data.gnssAvailable) "gnss_truth" else "relative_dispersion_only"
        fun n(v: Double?, digits: Int = 4): String = if (v == null || !v.isFinite()) "" else "%.${digits}f".format(java.util.Locale.US, v)
        val safeName = data.fileName.replace(",", "_")
        for (f in data.frames) {
            sb.append(safeName).append(',')
                .append(f.frameIndex).append(',').append(f.utcMs).append(',').append(mode).append(',')
                .append(n(f.estRaDeg, 6)).append(',').append(n(f.estDecDeg, 6)).append(',')
                .append(n(f.trueRaDeg, 6)).append(',').append(n(f.trueDecDeg, 6)).append(',')
                .append(n(f.errorEastArcsec)).append(',').append(n(f.errorNorthArcsec)).append(',').append(n(f.errorArcsec)).append(',')
                .append(n(f.relativeEastArcsec)).append(',').append(n(f.relativeNorthArcsec)).append(',').append(n(f.relativeArcsec)).append(',')
                .append(n(f.rmsArcsec)).append(',').append(f.matched).append(',')
                .append(n(f.gravitySigmaDeg, 3)).append(',').append(n(f.truthErrorKm, 3))
                .append(',').append(f.pairSupport).append(',').append(f.pairTotal)
                .append(',').append(n(f.pairZenithDiffArcsec)).append(',')
                .append(if (f.upPairCam != null) "1" else "0").append('\n')
        }
        return sb.toString()
    }
}
