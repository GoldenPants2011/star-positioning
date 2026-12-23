// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.field

import com.dsh.starpos.astro.EphemerisProvider

import android.content.Context
import com.dsh.starpos.android.AccelBiasStore
import com.dsh.starpos.android.CatalogHolder
import com.dsh.starpos.astro.FrameAnalyzer
import com.dsh.starpos.astro.Moon
import com.dsh.starpos.astro.Planets
import com.dsh.starpos.astro.TwoBody
import com.dsh.starpos.astro.apply
import com.dsh.starpos.astro.mul
import com.dsh.starpos.astro.transpose
import com.dsh.starpos.astro.SkyContext
import com.dsh.starpos.astro.V
import java.io.File
import kotlin.math.asin
import kotlin.math.sqrt

/**
 * 从采集包提取联合解算观测（结果页用）：
 *  - sun-/ session-* 备注含 SUN → 太阳视高度（盒均值定心 + 重力天顶）；
 *  - moon-* → 月亮视高度（圆面拟合 + 重力天顶）；
 *  - 其它（star/ext/cal）暂不参与高度联合解（星光 FixObs 待接）。
 * 只做读包/取观测，不写文件、不联网。
 */
object SessionJointAnalyzer {

    /** 旧包类型推断缓存：路径 -> (lastModified, kind)，避免每次刷新都解压 manifest。 */
    private val kindCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()

    data class MirrorFrame(
        val index: Int,
        val mirrorAltDeg: Double,
        val imuAltDeg: Double,
        val zenithDiffDeg: Double,
        val residualDeg: Double,
        val ephemDiffDeg: Double?,
    )

    data class MirrorReport(
        val frames: List<MirrorFrame>,
        val medianMirrorAltDeg: Double,
        val medianImuAltDeg: Double,
        val medianZenithDiffDeg: Double,
        val medianResidualDeg: Double,
        val medianEphemDiffDeg: Double?,
        val note: String,
    )

    data class SessionData(
        val file: File,
        val kind: String,
        val note: String,
        val truthLatDeg: Double?,
        val truthLonDeg: Double?,
        val truthAccuracyM: Double?,
        val observations: List<JointSolver.AltObs>,
        /** 星光/两体的 2D 位置观测（1σ 椭圆；每包最多 1 个）。 */
        val fixObs: JointSolver.FixObs? = null,
        val error: String? = null,
        /** 水镜采集标记与镜头高度（新包记录；旧包为 false/null）。 */
        val mirrorEnabled: Boolean = false,
        val mirrorMeta: Boolean = false,
        val mirrorHeightM: Double? = null,
        val mirrorReport: MirrorReport? = null,
    )

    /** 只看文件名（快，不读包）：给列表首屏用；旧包返回 legacy。 */
    fun kindOfName(file: File): String = when {
        file.name.startsWith("sun-") -> "sun"
        file.name.startsWith("moon-") -> "moon"
        file.name.startsWith("star-") -> "star"
        file.name.startsWith("ext-") -> "ext"
        file.name.startsWith("cal-") -> "cal"
        else -> "legacy"
    }

    fun kindOf(file: File): String {
        val named = kindOfName(file)
        if (named != "legacy") return named
        // 旧包没有类型前缀：从 manifest 的备注/曝光/ISO 推断，避免把星光包当月亮解
        val cacheKey = file.absolutePath
        kindCache[cacheKey]?.let { (mtime, kind) -> if (mtime == file.lastModified()) return kind }
        val inferred = runCatching {
            BundleReader.open(file).use { reader ->
                val m = reader.manifest
                val note = m.note
                when {
                    note.contains("EXTRINSIC", true) || note.contains("CALIBRATION", true) ||
                        note.contains("标定", true) -> "cal"
                    note.contains("SUN", true) || note.contains("太阳", true) -> "sun"
                    note.contains("MOON", true) || note.contains("月亮", true) -> "moon"
                    else -> {
                        val exp = (m.capture["requested_exposure_ns"] as? Number)?.toLong() ?: 0L
                        val iso = (m.capture["requested_iso"] as? Number)?.toInt() ?: 0
                        if (exp >= 500_000_000L && iso >= 1600) "star" else "legacy"
                    }
                }
            }
        }.getOrDefault("legacy")
        kindCache[cacheKey] = file.lastModified() to inferred
        return inferred
    }

    fun extract(
        context: Context,
        file: File,
        starVertical: StarVertical? = null,
        treatAsMirror: Boolean = false,
        useSnapshotCalibration: Boolean = true,
    ): SessionData {
        val kind = kindOf(file)
        if (kind == "ext" || kind == "cal") {
            return SessionData(file, kind, "", null, null, null, emptyList(), null, "该类型包不参与自动解算（标定包）")
        }
        if (kind == "star") {
            return runCatching {
                BundleReader.open(file).use { reader ->
                    val noteText = reader.manifest.note ?: ""
                    if (noteText.contains("EXTRINSIC", true) || noteText.contains("CALIBRATION", true) ||
                        noteText.contains("标定", true)
                    ) {
                        return SessionData(
                            file, kind, noteText, null, null, null, emptyList(), null,
                            "该包是标定包（${noteText}），不能当星光定位数据使用",
                        )
                    }
                    val truth = reader.readGnss().filter { it.trusted }.let { g ->
                        if (g.isEmpty()) null else Triple(g.sumOf { it.lat } / g.size, g.sumOf { it.lon } / g.size, g.sumOf { it.accuracyM } / g.size)
                    }
                    val catalog = CatalogHolder.catalog(context)
                    val snapshot = if (useSnapshotCalibration) reader.manifest.calibration else null
                    val ext = if (snapshot != null) snapshot.extrinsic else ExtrinsicConfig.load(context)
                    val sv = if (snapshot != null) snapshot.starVertical else starVertical
                    // 老包 manifest 没有记录加速度零偏/映射：必须把本机已标定的兜底值传进去，
                    // 否则重力天顶会系统偏 ~1.4°，星光单包可差 200 km 量级。
                    val bias = if (snapshot != null) snapshot.accelBiasMg?.let(::biasMps2)
                        else AccelBiasStore.load(context)?.bias
                    val map = if (snapshot != null) snapshot.accelMap else AccelBiasStore.loadMap(context)
                    val analysis = FieldAnalyzer.analyze(
                        reader, catalog, ext, sv,
                        accelBiasOverride = bias, accelMapOverride = map,
                    )
                    val fixes = analysis.frames.mapNotNull { f ->
                        val fx = f.fix ?: return@mapNotNull null
                        val el = f.ellipse ?: return@mapNotNull null
                        Triple(fx, el, f.matched)
                    }
                    if (fixes.isEmpty()) {
                        SessionData(
                            file, kind, reader.manifest.note ?: "", truth?.first, truth?.second, truth?.third,
                            emptyList(), null,
                            "星图解算未得到位置（0 帧成功）" + (analysis.findings.firstOrNull()?.let { "：$it" } ?: ""),
                        )
                    } else {
                        fun median(v: List<Double>): Double = v.sorted()[v.size / 2]
                        val lat = median(fixes.map { Math.toRadians(it.first.latDeg) })
                        val lon = median(fixes.map { Math.toRadians(it.first.lonDeg) })
                        val major95 = median(fixes.map { it.second.semiMajorM })
                        val minor95 = median(fixes.map { it.second.semiMinorM })
                        val az = fixes.first().second.azimuthDeg
                        val fix = JointSolver.FixObs(
                            latRad = lat, lonRad = lon,
                            sigmaMajorM = (major95 / 2.4477).coerceAtLeast(1.0),
                            sigmaMinorM = (minor95 / 2.4477).coerceAtLeast(1.0),
                            azimuthDeg = az,
                            session = file.name.removeSuffix(".zip"),
                        )
                        SessionData(
                            file, kind, reader.manifest.note ?: "", truth?.first, truth?.second, truth?.third,
                            emptyList(), fix, null,
                        )
                    }
                }
            }.getOrElse {
                SessionData(file, kind, "", null, null, null, emptyList(), null, "星图解算异常：${it.javaClass.simpleName}: ${it.message}")
            }
        }
        return runCatching {
            BundleReader.open(file).use { reader ->
                val intr = reader.manifest.intrinsics
                    ?: return SessionData(file, kind, "", null, null, null, emptyList(), null, "包内没有内参")
                val orientation = reader.manifest.camera?.sensorOrientation ?: 90
                val imu = reader.readImu()
                val snapshot = if (useSnapshotCalibration) reader.manifest.calibration else null
                val extrinsic = if (snapshot != null) snapshot.extrinsic else ExtrinsicConfig.load(context)
                val cap = reader.manifest.capture
                val mirrorOn = (cap["mirror_enabled"] as? Boolean) ?: false
                val mirrorH = (cap["mirror_height_m"] as? Number)?.toDouble()
                val gnss = reader.readGnss().filter { it.trusted }
                val truth = if (gnss.isNotEmpty()) {
                    val n = gnss.size
                    Triple(gnss.sumOf { it.lat } / n, gnss.sumOf { it.lon } / n, gnss.sumOf { it.accuracyM } / n)
                } else null
                val obs = ArrayList<JointSolver.AltObs>()
                val mirrorFrames = ArrayList<MirrorFrame>()
                val treatMirror = mirrorOn || treatAsMirror
                val site = truth?.let { Moon.Site(Math.toRadians(it.first), Math.toRadians(it.second)) }
                val isSun = kind == "sun" ||
                    (reader.manifest.note ?: "").contains("SUN", true) ||
                    (reader.manifest.note ?: "").contains("太阳")
                // 日月分支此前只认目标终端的 zero-bias；现在同样优先包内快照/清单，保证跨终端复现。
                val biasFromPackage = snapshot?.accelBiasMg ?: reader.manifest.accelBiasMg
                val biasEff = if (snapshot != null) snapshot.accelBiasMg?.let(::biasMps2)
                    else biasFromPackage?.let(::biasMps2) ?: AccelBiasStore.load(context)?.bias
                val mapEff = if (snapshot != null) snapshot.accelMap
                    else reader.manifest.accelMap ?: AccelBiasStore.loadMap(context)
                FieldAnalyzer.accelBias = biasEff
                FieldAnalyzer.accelMap = mapEff
                // HDR 日月包：长曝光帧用于背景/土星/HDR 合成，月面/日面通常过曝；
                // 只用最短曝光帧做圆面拟合，避免把长曝光帧的假圆面混进高度观测。
                val frameMetas = reader.frameMetas()
                val minExpNs = frameMetas.mapNotNull { it.exposureNs.takeIf { e -> e > 0 } }.minOrNull()
                for (meta in frameMetas) {
                    if (minExpNs != null && meta.exposureNs > minExpNs * 3) continue
                    val f = runCatching { reader.loadFrame(meta.index) }.getOrNull() ?: continue
                    val cam = intr.toCameraIntrinsics(f.width, f.height)
                    val grav = FieldAnalyzer.gravityAt(
                        imu, meta, orientation, extrinsic = extrinsic,
                        accelBias = biasEff, accelMap = mapEff,
                    )
                    if (!grav.valid) continue
                    val up = V.unit(grav.upCam)
                    if (treatMirror) {
                        detectMirrorPair(f.luminance, f.width, f.height, cam, up)?.let { (pair, dpx) ->
                            val uD = V.unit(cam.unproject(dpx[0], dpx[1]))
                            val imuAlt = Math.toDegrees(
                                asin((uD[0] * up[0] + uD[1] * up[1] + uD[2] * up[2]).coerceIn(-1.0, 1.0)),
                            )
                            val zenith = Math.toDegrees(
                                Math.acos(
                                    (pair.upCam[0] * up[0] + pair.upCam[1] * up[1] + pair.upCam[2] * up[2])
                                        .coerceIn(-1.0, 1.0),
                                ),
                            )
                            val ephemAlt = site?.let { st ->
                                val ctx = SkyContext.at(meta.utcMs)
                                val ep = if (isSun) EphemerisProvider.sunGeocentricTod(meta.utcMs) else EphemerisProvider.moonGeocentricTod(meta.utcMs)
                                Math.toDegrees(Moon.altitudeRad(st, ep, meta.utcMs, ctx.gast))
                            }
                            mirrorFrames.add(
                                MirrorFrame(
                                    index = meta.index,
                                    mirrorAltDeg = Math.toDegrees(pair.apparentAltRad),
                                    imuAltDeg = imuAlt,
                                    zenithDiffDeg = zenith,
                                    residualDeg = pair.residualDeg,
                                    ephemDiffDeg = ephemAlt?.let { it - Math.toDegrees(pair.apparentAltRad) },
                                ),
                            )
                        }
                    }
                    val center: Pair<Double, Double>? = if (isSun) {
                        sunCenter(f.luminance, f.width, f.height)
                    } else {
                        val fit = Moon.fitDisk(f.luminance, f.width, f.height, minAreaPx = 32, minRadiusPx = 2.5)
                        fit?.let { it.cx to it.cy }
                    }
                    val c = center ?: continue
                    val dir = V.unit(cam.unproject(c.first, c.second))
                    val alt = asin((dir[0] * up[0] + dir[1] * up[1] + dir[2] * up[2]).coerceIn(-1.0, 1.0))
                    val sigma = Math.toRadians(sqrt(grav.sigmaDeg * grav.sigmaDeg + 0.05 * 0.05))
                    obs.add(
                        JointSolver.AltObs(
                            utcMs = meta.utcMs,
                            body = if (isSun) JointSolver.Body.SUN else JointSolver.Body.MOON,
                            bodyName = if (isSun) "太阳" else "月亮",
                            apparentAltRad = alt,
                            sigmaRad = sigma,
                            session = file.name.removeSuffix(".zip"),
                        ),
                    )
                }
                fun med(v: List<Double>): Double = if (v.isEmpty()) Double.NaN else v.sorted()[v.size / 2]
                // HDR 月亮包：长曝光帧里可能同时拍到火星/木星；尝试三体 FixObs（实验性）。
                val planetFix = if (!isSun && !treatMirror) {
                    tryHdrPlanetFix(file, reader, frameMetas, intr, imu, orientation, extrinsic, truth)
                } else null
                val report = if (treatMirror) {
                    MirrorReport(
                        frames = mirrorFrames,
                        medianMirrorAltDeg = med(mirrorFrames.map { it.mirrorAltDeg }),
                        medianImuAltDeg = med(mirrorFrames.map { it.imuAltDeg }),
                        medianZenithDiffDeg = med(mirrorFrames.map { it.zenithDiffDeg }),
                        medianResidualDeg = med(mirrorFrames.map { it.residualDeg }),
                        medianEphemDiffDeg = mirrorFrames.mapNotNull { it.ephemDiffDeg }.takeIf { it.isNotEmpty() }?.let { med(it) },
                        note = if (mirrorFrames.isEmpty()) "未检测到成对直射/反射像（需同框、反射足够亮）" else "",
                    )
                } else null
                SessionData(
                    file, kind, reader.manifest.note ?: "",
                    truth?.first, truth?.second, truth?.third,
                    obs, planetFix, null, treatMirror, mirrorOn, mirrorH, report,
                )
            }
        }.getOrElse {
            SessionData(file, kind, "", null, null, null, emptyList(), null, "${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /**
     * HDR 月亮包实验性三体：在长曝光帧里找火星/木星，与月亮组成 TwoBody.
     *
     * 说明：当前旧包没有保存"对准辅助预测的像素位置"，候选天体用 **GNSS 真值 + 月亮中心 + 重力**
     * 做粗姿态定位来关联（只用真值找像素，不把它作为解算约束）；真正的解算只用天体方向 + 重力 up。
     * 若几何/检测不稳，返回 null，绝不把可疑解塞进位置。
     */
    private fun tryHdrPlanetFix(
        file: File,
        reader: BundleReader,
        metas: List<FrameMeta>,
        intr: IntrinsicsRecord,
        imu: List<ImuRow>,
        orientation: Int,
        extrinsic: ExtrinsicConfig?,
        truth: Triple<Double, Double, Double>?,
    ): JointSolver.FixObs? {
        if (truth == null || metas.isEmpty()) return null
        val minExp = metas.mapNotNull { it.exposureNs.takeIf { e -> e > 0 } }.minOrNull() ?: return null
        val longs = metas.filter { it.exposureNs > minExp * 3 }
        if (longs.isEmpty()) return null
        val site = Moon.Site(Math.toRadians(truth.first), Math.toRadians(truth.second))
        val results = ArrayList<Triple<Double, Double, Double>>()
        for (meta in longs) {
            val f = runCatching { reader.loadFrame(meta.index) }.getOrNull() ?: continue
            val cam = intr.toCameraIntrinsics(f.width, f.height)
            val fit = Moon.fitDisk(f.luminance, f.width, f.height, minAreaPx = 32, minRadiusPx = 2.5) ?: continue
            val grav = FieldAnalyzer.gravityAt(imu, meta, orientation, extrinsic = extrinsic)
            if (!grav.valid) continue
            val up = V.unit(grav.upCam)
            val uCam = V.unit(cam.unproject(fit.cx, fit.cy))
            val moon = EphemerisProvider.moonGeocentricTod(meta.utcMs)
            val gast = SkyContext.at(meta.utcMs).gast
            // 站心月亮方向：地心矢量减去观测者地心矢量（约 1° 视差，旧实现漏了）
            val rEarthKm = 6378.137
            val lst = gast + Math.toRadians(truth.second)
            val observer = V.scale(V.fromRaDec(lst, Math.toRadians(truth.first)), rEarthKm)
            val moonGeo = V.scale(V.fromRaDec(moon.raRad, moon.decRad), moon.distanceKm)
            val uIcr = V.unit(V.sub(moonGeo, observer))
            val upIcr = V.fromRaDec(lst, Math.toRadians(truth.first))
            val c1 = uCam
            val c2 = V.unit(V.sub(up, V.scale(c1, V.dot(up, c1))))
            val c3 = V.cross(c1, c2)
            val i1 = uIcr
            val i2 = V.unit(V.sub(upIcr, V.scale(i1, V.dot(upIcr, i1))))
            val i3 = V.cross(i1, i2)
            val C = arrayOf(doubleArrayOf(c1[0], c2[0], c3[0]), doubleArrayOf(c1[1], c2[1], c3[1]), doubleArrayOf(c1[2], c2[2], c3[2]))
            val I = arrayOf(doubleArrayOf(i1[0], i2[0], i3[0]), doubleArrayOf(i1[1], i2[1], i3[1]), doubleArrayOf(i1[2], i2[2], i3[2]))
            val invR = transpose(mul(I, transpose(C)))
            val det = FrameAnalyzer.analyze(
                f.luminance, f.width, f.height,
                thresholdSigma = FieldAnalyzer.REAL_THRESHOLD_SIGMA, medianPrefilter = false,
            )
            val obs = ArrayList<TwoBody.Obs>()
            obs.add(TwoBody.Obs(meta.utcMs, gast, moon.raRad, moon.decRad, moon.distanceKm, uCam, 0.05))
            for (body in listOf(Planets.Body.MARS, Planets.Body.JUPITER)) {
                val ep = com.dsh.starpos.astro.EphemerisProvider.planetGeocentricTod(body, meta.utcMs)
                val pix = cam.project(apply(invR, V.fromRaDec(ep.raRad, ep.decRad))) ?: continue
                val cand = det.detections.minByOrNull { d -> Math.hypot(d.x - pix[0], d.y - pix[1]) } ?: continue
                val dist = Math.hypot(cand.x - pix[0], cand.y - pix[1])
                if (dist < maxOf(60.0, f.width * 0.04) && cand.flux > 0.0) {
                    obs.add(TwoBody.Obs(meta.utcMs, gast, ep.raRad, ep.decRad, ep.distanceKm,
                        V.unit(cam.unproject(cand.x, cand.y)), 0.10))
                }
            }
            if (obs.size < 3) continue
            val fix = TwoBody.solve(obs, up) ?: continue
            if (fix.rmsDeg > 2.0) continue
            val err = haversineKm(fix.latDeg, fix.lonDeg, truth.first, truth.second)
            results.add(Triple(fix.latDeg, fix.lonDeg, err))
        }
        if (results.isEmpty()) return null
        val lat = results.map { it.first }.sorted()[results.size / 2]
        val lon = results.map { it.second }.sorted()[results.size / 2]
        return JointSolver.FixObs(
            latRad = Math.toRadians(lat), lonRad = Math.toRadians(lon),
            sigmaMajorM = 300_000.0, sigmaMinorM = 300_000.0, azimuthDeg = 0.0,
            session = file.name.removeSuffix(".zip") + "-planets",
        )
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val d1 = Math.toRadians(lat2 - lat1); val d2 = Math.toRadians(lon2 - lon1)
        val a = Math.sin(d1 / 2) * Math.sin(d1 / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(d2 / 2) * Math.sin(d2 / 2)
        return r * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
    }

    /**
     * 反射检测：优先用 MirrorPair.findPair（星点检测配对）；失败时退化为
     * "最亮盒均值=直射、屏蔽直射附近后次亮=反射"（水镜太阳常用）。
     */
    private fun detectMirrorPair(
        lum: FloatArray,
        w: Int,
        h: Int,
        cam: com.dsh.starpos.astro.CameraIntrinsics,
        up: DoubleArray,
    ): Pair<MirrorPair.Result, DoubleArray>? {
        MirrorPair.findPair(lum, w, h, cam, thresholdSigma = 5.0, upHint = up)?.let {
            return it.first to it.second
        }
        val r = 5
        val step = 2
        fun peak(mask: (Int, Int) -> Boolean): Triple<Int, Int, Double>? {
            var best = Double.NEGATIVE_INFINITY
            var bx = -1; var by = -1
            var y = r
            while (y < h - r) {
                var x = r
                while (x < w - r) {
                    if (mask(x, y)) {
                        var s = 0.0
                        var dy = -r
                        while (dy <= r) { var dx = -r; while (dx <= r) { s += lum[(y + dy) * w + (x + dx)]; dx++ }; dy++ }
                        val m = s / ((2 * r + 1) * (2 * r + 1))
                        if (m > best) { best = m; bx = x; by = y }
                    }
                    x += step
                }
                y += step
            }
            return if (bx < 0) null else Triple(bx, by, best)
        }
        val direct = peak { _, _ -> true } ?: return null
        val (dx, dy, dMean) = direct
        val maskR = (Math.min(w, h) * 0.05).coerceAtLeast(30.0).toInt()
        val refl = peak { x, y -> (x - dx) * (x - dx) + (y - dy) * (y - dy) > maskR * maskR } ?: return null
        val (rx, ry, rMean) = refl
        if (rMean < 0.02 * dMean) return null
        val uD = V.unit(cam.unproject(dx.toDouble(), dy.toDouble()))
        val uR = V.unit(cam.unproject(rx.toDouble(), ry.toDouble()))
        val pair = MirrorPair.solve(uD, uR, upHint = up) ?: return null
        if (pair.residualDeg > 8.0) return null
        return pair to doubleArrayOf(dx.toDouble(), dy.toDouble())
    }

    /** 5×5 盒均值最大点（太阳圆面中心；城市/滤镜太阳成像很小）。 */
    fun sunCenter(lum: FloatArray, w: Int, h: Int): Pair<Double, Double>? {
        val r = 5
        var best = -1.0
        var bx = -1
        var by = -1
        var y = r
        while (y < h - r) {
            var x = r
            while (x < w - r) {
                var s = 0.0
                var dy = -r
                while (dy <= r) {
                    var dx = -r
                    val row = (y + dy) * w
                    while (dx <= r) {
                        s += lum[row + (x + dx)]
                        dx++
                    }
                    dy++
                }
                if (s > best) { best = s; bx = x; by = y }
                x += 3
            }
            y += 3
        }
        return if (bx < 0) null else bx.toDouble() to by.toDouble()
    }

    /** mg（设备系）→ m/s²，与 FieldAnalyzer 的 manifest 零偏换算保持一致。 */
    private fun biasMps2(mg: DoubleArray): DoubleArray =
        doubleArrayOf(mg[0] * 9.80665e-3, mg[1] * 9.80665e-3, mg[2] * 9.80665e-3)
}
