// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.android

import android.content.Context
import com.dsh.starpos.astro.FrameAnalyzer
import com.dsh.starpos.astro.PlateSolver
import com.dsh.starpos.astro.Precession
import com.dsh.starpos.astro.SkyContext
import com.dsh.starpos.astro.SkyIndex
import com.dsh.starpos.astro.StarSolveParams
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.apply
import com.dsh.starpos.astro.mul
import com.dsh.starpos.astro.transpose
import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.StarVertical
import java.io.File
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 本机离线星垂工具：
 *  - 评估：对比"当前星垂 / 不修正"在同一批星光包上的真值误差；
 *  - 拟合：用星图天顶 vs IMU 天顶，拟合设备系 dt；
 *  - 写入：写私有 `star-vertical.json`（带 .bak 备份）。
 *
 * 不联网；只使用本机已有采集包 + 已有外参/零偏。
 */
object StarVerticalTool {

    data class Eval(
        val packages: Int,
        val frames: Int,
        val medianWithKm: Double,
        val medianWithoutKm: Double,
        val meanWithKm: Double,
        val meanWithoutKm: Double,
    ) {
        val summary: String
            get() = "包 $packages · 帧 $frames · 当前星垂中位 %.1f km / 均值 %.1f km；不修正中位 %.1f km / 均值 %.1f km".format(
                medianWithKm, meanWithKm, medianWithoutKm, meanWithoutKm,
            )
    }

    data class Fit(
        val vertical: StarVertical,
        val frames: Int,
        val sessions: Int,
        val rmsDeg: Double,
        val beforeRmsDeg: Double,
        /** 是否通过自动写入安全闸；false 时可用于“强制写入”。 */
        val safe: Boolean = false,
        val reasons: List<String> = emptyList(),
    )

    data class AutoResult(
        val eval: Eval?,
        val fit: Fit?,
        val wrote: Boolean,
        val forced: Boolean,
        val text: String,
    )

    data class FramePoint(
        val session: String,
        val upGravity: DoubleArray,
        val upStar: DoubleArray,
        val orientation: Int,
    )

    /**
     * 设备会话目录中的星光候选包，最新优先。
     * 新包有 star- 前缀；旧包没有前缀，按 note/曝光/ISO 轻量判断，排除日/月/标定包。
     */
    fun starPackages(context: Context, limit: Int = 20): List<File> {
        val root = File(context.getExternalFilesDir(null) ?: context.filesDir, "sessions")
        val files = root.listFiles { f -> f.isFile && f.name.endsWith(".zip") } ?: return emptyList()
        // 先按时间取最近一批再解 manifest；默认至少看最近40个，范围选100/200时按所选范围扫描（后台IO，UI显示扫描中）。
        val recent = files.sortedByDescending { it.lastModified() }.take(limit.coerceAtLeast(40))
        return recent.filter { f ->
            when {
                f.name.startsWith("star-") -> true
                f.name.startsWith("sun-") || f.name.startsWith("moon-") ||
                    f.name.startsWith("ext-") || f.name.startsWith("cal-") -> false
                else -> runCatching {
                    BundleReader.open(f).use { r ->
                        val note = (r.manifest.note ?: "").lowercase()
                        val exp = (r.manifest.capture["requested_exposure_ns"] as? Number)?.toLong() ?: 0L
                        // 星垂是逐台/逐镜头参数：只收主摄 cam0，避免把超广角/长焦包混进来。
                        val camId = r.manifest.camera?.usedCameraId?.toString() ?: "0"
                        camId == "0" &&
                            !note.contains("sun") && !note.contains("太阳") &&
                            !note.contains("moon") && !note.contains("月亮") &&
                            !note.contains("extrinsic") && !note.contains("calibration") &&
                            !note.contains("标定") && exp >= 500_000_000L
                    }
                }.getOrDefault(false)
            }
        }.sortedByDescending { it.lastModified() }.take(limit)
    }

    fun evaluate(
        context: Context,
        packages: List<File>,
        vertical: StarVertical? = DeviceParams.starVertical(context),
        extOverride: ExtrinsicConfig? = null,
    ): Eval {
        val ext = extOverride ?: ExtrinsicConfig.load(context)
        val current = vertical
        val bias = AccelBiasStore.load(context)?.bias
        val map = AccelBiasStore.loadMap(context)
        val with = ArrayList<Double>()
        val without = ArrayList<Double>()
        var used = 0
        for (zip in packages) {
            runCatching {
                BundleReader.open(zip).use { r ->
                    if (current != null) {
                        FieldAnalyzer.analyze(
                            r, com.dsh.starpos.android.CatalogHolder.catalog(context), ext, current,
                            accelBiasOverride = bias, accelMapOverride = map,
                        ).frames.mapNotNull { it.truthErrorKm }.forEach { with.add(it) }
                    }
                }
                BundleReader.open(zip).use { r ->
                    FieldAnalyzer.analyze(
                        r, com.dsh.starpos.android.CatalogHolder.catalog(context), ext, null,
                        accelBiasOverride = bias, accelMapOverride = map,
                    ).frames.mapNotNull { it.truthErrorKm }.forEach { without.add(it) }
                }
                used++
            }
        }
        fun med(v: List<Double>) = if (v.isEmpty()) Double.NaN else v.sorted()[v.size / 2]
        fun mean(v: List<Double>) = if (v.isEmpty()) Double.NaN else v.average()
        return Eval(
            packages = used,
            frames = max(with.size, without.size),
            medianWithKm = med(with),
            medianWithoutKm = med(without),
            meanWithKm = mean(with),
            meanWithoutKm = mean(without),
        )
    }

    /**
     * 用星光包的"星图天顶 vs IMU 天顶"拟合 dt。
     * 不依赖位置误差；GNSS 只用于把星图天顶转到当地天顶。
     */
    fun fit(context: Context, packages: List<File>, maxFrames: Int = 80): Fit? {
        val ext = ExtrinsicConfig.load(context) ?: return null
        return fitWith(context, packages, ext, DeviceParams.starVertical(context), maxFrames)
    }

    /** 在指定外参下拟合星垂（可针对未激活的候选 profile，不改 active 文件）。 */
    fun fitWith(
        context: Context,
        packages: List<File>,
        ext: ExtrinsicConfig,
        current: StarVertical?,
        maxFrames: Int = 80,
    ): Fit? {
        val bias = AccelBiasStore.load(context)?.bias
        val map = AccelBiasStore.loadMap(context)
        val points = ArrayList<FramePoint>()
        for (zip in packages) {
            runCatching {
                BundleReader.open(zip).use { r ->
                    val intr = r.manifest.intrinsics ?: return@use
                    val imu = r.readImu()
                    val truth = r.readGnss().lastOrNull { it.trusted } ?: return@use
                    val orientation = r.manifest.camera?.sensorOrientation ?: 90
                    val epochJd = r.frameMetas().firstOrNull()?.let { SkyContext.at(it.utcMs).jdTt } ?: com.dsh.starpos.astro.AstroTime.J2000
                    val index = SkyIndex(CatalogHolder.catalog(context), epochJd = epochJd)
                    for (meta in r.frameMetas()) {
                        if (points.size >= maxFrames) break
                        val f = runCatching { r.loadFrame(meta.index) }.getOrNull() ?: continue
                        val cam = intr.toCameraIntrinsics(f.width, f.height)
                        val gravity = FieldAnalyzer.gravityAt(
                            imu, meta, orientation, extrinsic = ext,
                            accelBias = bias, accelMap = map,
                        )
                        if (!gravity.valid) continue
                        val solver = PlateSolver(
                            index, cam,
                            triangleMagLimit = StarSolveParams.triangleMag(cam),
                            maxResidualArcsec = max(60.0, 2.0 * 206264.8 / cam.fx),
                        )
                        var plate: com.dsh.starpos.astro.PlateSolution? = null
                        for (sig in doubleArrayOf(7.0, 5.5, 4.0, 9.0)) {
                            val det = FrameAnalyzer.analyze(
                                f.luminance, f.width, f.height,
                                thresholdSigma = sig, medianPrefilter = false,
                            )
                            val p = runCatching {
                                solver.solve(
                                    det.detections.filter { StarSolveParams.accept(it, cam) },
                                    maxImageStars = StarSolveParams.maxImageStars(cam),
                                    matchToleranceDeg = StarSolveParams.matchToleranceDeg(cam),
                                    upCam = gravity.upCam,
                                )
                            }.getOrNull() ?: continue
                            if (plate == null || p.matchedStars > plate!!.matchedStars) plate = p
                            if (p.matchedStars >= 5) break
                        }
                        val sol = plate ?: continue
                        if (sol.matchedStars < 4) continue
                        val context = SkyContext.at(meta.utcMs)
                        val upTod = V.fromRaDec(
                            context.gast + Math.toRadians(truth.lon), Math.toRadians(truth.lat),
                        )
                        // 星解 rotation 是 camera→ICRS，而真值天顶 upTod 是 TOD；
                        // 必须先做 ICRS→TOD 岁差/章动变换，再转回相机系，否则
                        // ~0.35° 的坐标系差会被误拟进星垂 dt（且随天区/日期变化）。
                        val rotTod = mul(Precession.icrsToTod(context.jdTt), sol.rotation)
                        val upStar = V.unit(apply(transpose(rotTod), upTod))
                        points.add(
                            FramePoint(zip.name, V.unit(gravity.upCam), upStar, orientation),
                        )
                    }
                }
            }
        }
        // 少于 5 帧无法形成有意义的 dt；自动写入还会额外要求 8 帧 / 2 会话。
        if (points.size < 5) return null
        fun cost(deg: DoubleArray): Double {
            val sv = StarVertical(
                doubleArrayOf(Math.toRadians(deg[0]), Math.toRadians(deg[1]), Math.toRadians(deg[2])),
            )
            var sum = 0.0
            for (p in points) {
                val up = sv.correctUp(p.upGravity, ext, p.orientation)
                val a = V.angle(up, p.upStar)
                sum += a * a
            }
            return sum / points.size
        }
        val starts = ArrayList<DoubleArray>()
        if (current != null) starts.add(
            doubleArrayOf(
                Math.toDegrees(current.dtRad[0]),
                Math.toDegrees(current.dtRad[1]),
                Math.toDegrees(current.dtRad[2]),
            ),
        )
        starts.add(doubleArrayOf(0.0, 0.0, 0.0))
        var best = starts.minByOrNull { cost(it) } ?: doubleArrayOf(0.0, 0.0, 0.0)
        var step = 2.0
        repeat(60) {
            var improved = false
            for (axis in 0..2) for (sign in doubleArrayOf(-1.0, 1.0)) {
                val cand = best.copyOf()
                cand[axis] += sign * step
                if (cost(cand) + 1e-12 < cost(best)) {
                    best = cand
                    improved = true
                }
            }
            if (!improved) step *= 0.5
            if (step < 0.01) return@repeat
        }
        val before = sqrt(cost(current?.let {
            doubleArrayOf(
                Math.toDegrees(it.dtRad[0]),
                Math.toDegrees(it.dtRad[1]),
                Math.toDegrees(it.dtRad[2]),
            )
        } ?: doubleArrayOf(0.0, 0.0, 0.0)))
        val rms = Math.toDegrees(sqrt(cost(best)))
        // best 的三个分量已经是“度”（坐标下降在度空间进行），这里不能再 toDegrees；
        // 否则 5.68° 会被算成 325.4° 并触发 >15° 门限，导致 fit 恒返回 null。
        val magnitude = dtMagnitudeDeg(best)
        if (magnitude > 15.0) return null
        val sessions = points.map { it.session }.distinct().size
        val reasons = safetyReasons(points.size, sessions, rms, Math.toDegrees(before))
        val sv = StarVertical(
            doubleArrayOf(Math.toRadians(best[0]), Math.toRadians(best[1]), Math.toRadians(best[2])),
            note = "App 星垂自评估：%d 帧 / %d 包，星图天顶残差 %.2f°".format(points.size, sessions, rms),
            source = "app-star-vertical",
        )
        return Fit(
            sv, points.size, sessions, rms, Math.toDegrees(before),
            safe = reasons.isEmpty(), reasons = reasons,
        )
    }

    /** best 已是度数组：直接取欧氏范数，返回度。 */
    internal fun dtMagnitudeDeg(deg: DoubleArray): Double =
        sqrt(deg[0] * deg[0] + deg[1] * deg[1] + deg[2] * deg[2])

    /** 自动写入安全闸的纯函数版本：返回空列表才允许自动写入。 */
    fun safetyReasons(frames: Int, sessions: Int, rmsDeg: Double, beforeRmsDeg: Double): List<String> {
        val reasons = ArrayList<String>()
        if (frames < 8) reasons.add("帧数不足（$frames < 8）")
        if (sessions < 2) reasons.add("会话不足（$sessions < 2）")
        if (rmsDeg > 1.0) reasons.add("星图天顶 RMS %.2f° > 1°".format(rmsDeg))
        if (rmsDeg > beforeRmsDeg + 0.01) {
            reasons.add("未优于当前星垂（%.2f° vs %.2f°）".format(rmsDeg, beforeRmsDeg))
        }
        return reasons
    }

    /**
     * 位置误差安全闸：星图天顶 RMS 变好并不保证定位变好（自由 dt 实验出现过
     * RMS 0.834°→0.649° 但 Nov 定位反而 80–149 km）。自动写入还必须满足：
     *  - 候选的整体中位/均值不差于当前星垂；
     *  - 任何一个数据包的候选中位都不比当前明显变差（防止牺牲单个纪元/天区）。
     *
     * @param perPackage (包名, 当前中位 km, 候选中位 km)
     */
    fun positionReasons(
        current: Eval?,
        candidate: Eval?,
        perPackage: List<Triple<String, Double, Double>> = emptyList(),
    ): List<String> {
        val reasons = ArrayList<String>()
        if (current == null || candidate == null) {
            reasons.add("缺少定位误差评估")
            return reasons
        }
        fun finite(v: Double) = !v.isNaN() && !v.isInfinite()
        if (!finite(current.medianWithKm) || !finite(current.meanWithKm) ||
            !finite(candidate.medianWithKm) || !finite(candidate.meanWithKm)) {
            reasons.add("定位误差评估无有效帧")
            return reasons
        }
        // 0.5 km 是给浮点/帧集微小差异的容差，不是用来放过真实退化。
        if (candidate.medianWithKm > current.medianWithKm + 0.5) {
            reasons.add("定位中位变差（%.1f → %.1f km）".format(
                current.medianWithKm, candidate.medianWithKm,
            ))
        }
        if (candidate.meanWithKm > current.meanWithKm + 0.5) {
            reasons.add("定位均值变差（%.1f → %.1f km）".format(
                current.meanWithKm, candidate.meanWithKm,
            ))
        }
        for ((name, before, after) in perPackage) {
            if (!finite(before) || !finite(after)) continue
            // 小误差包（如 Dec07 4.8 km）按 km 容差卡住；大误差包允许 5% 的帧集噪声。
            val tolerance = maxOf(1.0, 0.05 * before)
            if (after > before + tolerance) {
                reasons.add("包 %s 定位中位变差（%.1f → %.1f km）".format(
                    name.removeSuffix(".zip"), before, after,
                ))
            }
        }
        return reasons
    }

    /**
     * 自动评估 + 自动写入：
     *  - 先评估当前星垂与不修正的误差；
     *  - 拟合候选 dt；
     *  - 仅当 Fit.safe 时自动写入；
     *  - force=true 时绕过统计安全闸（仍拒绝 >15° 的病态解）。
     */
    /** 仅评估/拟合并给出安全闸/逐包结果，不写入任何文件。 */
    fun evaluateOnly(
        context: Context,
        packages: List<File>,
    ): AutoResult = assess(context, packages, force = false, allowWrite = false)

    fun autoEvaluateAndWrite(
        context: Context,
        packages: List<File>,
        force: Boolean = false,
    ): AutoResult = assess(context, packages, force, allowWrite = true)

    private fun assess(
        context: Context,
        packages: List<File>,
        force: Boolean,
        allowWrite: Boolean,
    ): AutoResult {
        val current = DeviceParams.starVertical(context) ?: StarVertical.DEFAULT
        val eval = evaluate(context, packages, current)
        val fit = fit(context, packages)
        val sources = packages.joinToString("、") { it.name.removeSuffix(".zip") }
        if (fit == null) {
            return AutoResult(
                eval, null, false, false,
                "数据来源：$sources\n" +
                    "包 ${eval.packages} · 帧 ${eval.frames}\n" +
                    "使用当前星垂：%.2f° → 中位 %.1f km / 均值 %.1f km\n".format(
                        current.magnitudeDeg, eval.medianWithKm, eval.meanWithKm,
                    ) +
                    "使用数据包评估星垂：有效帧不足（需≥5 帧才能拟合）",
            )
        }
        val candidateEval = evaluate(context, packages, fit.vertical)
        // 逐包定位误差：不能因为某个小误差包退化被多数包平均掉就自动写入。
        val perPackage = ArrayList<Triple<String, Double, Double>>()
        for (zip in packages) {
            val cur = runCatching { evaluate(context, listOf(zip), current) }.getOrNull()
            val cand = runCatching { evaluate(context, listOf(zip), fit.vertical) }.getOrNull()
            if (cur != null && cand != null) {
                perPackage.add(Triple(zip.name, cur.medianWithKm, cand.medianWithKm))
            }
        }
        val positionReasons = positionReasons(eval, candidateEval, perPackage)
        val allReasons = fit.reasons + positionReasons
        val canWrite = allowWrite && ((fit.safe && positionReasons.isEmpty()) || force)
        val wrote = canWrite && write(context, fit.vertical)
        val reasons = if (allReasons.isEmpty()) "通过" else allReasons.joinToString("；")
        val action = if (!allowWrite) {
            if (fit.safe && positionReasons.isEmpty()) "仅评估（未写入）；满足安全闸，可点「自动评估并写入」" else "仅评估（未写入）；未通过安全闸"
        } else when {
            wrote && force -> "手动强制写入"
            wrote -> "自动写入（通过安全闸）"
            fit.safe && !wrote -> "通过安全闸但写入失败"
            force -> "强制写入失败"
            fit.safe && positionReasons.isNotEmpty() -> "未写入（位置误差安全闸未通过）"
            else -> "未写入（安全闸：$reasons）"
        }
        return AutoResult(
            eval, fit, wrote, force && wrote,
            "数据来源：$sources\n" +
                "包 ${eval.packages} · 帧 ${eval.frames} · 会话 ${fit.sessions}\n" +
                "使用当前星垂：%.2f° → 中位 %.1f km / 均值 %.1f km\n".format(
                    current.magnitudeDeg, eval.medianWithKm, eval.meanWithKm,
                ) +
                "使用数据包评估星垂：%.2f° → 中位 %.1f km / 均值 %.1f km（星图天顶 RMS %.2f° / 修正前 %.2f°）\n".format(
                    fit.vertical.magnitudeDeg, candidateEval.medianWithKm, candidateEval.meanWithKm,
                    fit.rmsDeg, fit.beforeRmsDeg,
                ) +
                "逐包定位中位：%s\n".format(
                    perPackage.joinToString("；") { "%s 当前 %.1f→候选 %.1f km".format(
                        it.first.removeSuffix(".zip"), it.second, it.third,
                    ) },
                ) +
                "安全闸：$reasons\n" +
                "动作：$action",
        )
    }

    /** 写私有 star-vertical.json；同时保留旧文件 .bak。 */
    fun write(context: Context, vertical: StarVertical): Boolean = runCatching {
        if (CalibrationProfiles.isActiveFrozen(context)) return false
        val fp = ExtrinsicConfig.load(context)?.fingerprint() ?: ""
        val stamped = StarVertical(
            vertical.dtRad, vertical.note, vertical.source, fp,
        )
        val f = File(context.filesDir, DeviceParams.STAR_VERTICAL_FILE)
        f.parentFile?.mkdirs()
        if (f.isFile) f.copyTo(File(f.parentFile, f.name + ".bak"), overwrite = true)
        f.writeText(stamped.toJson())
        CalibrationProfiles.syncActiveFromFiles(context)
        true
    }.getOrDefault(false)
}
