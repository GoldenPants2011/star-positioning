// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos.astro

import com.dsh.starpos.astro.ephemeris.JplEphemeris

/**
 * 太阳系天体统一星历门面（生产分析/解算/预览均从这里取太阳、月亮、行星）。
 *
 * APK 启动时会自动安装内置 DE440s；只要 [JplEphemeris.isInstalled] 为真，下面各函数
 * 都返回 DE440s 结果并统一为 TOD 地心方向。仅当 kernel 缺失/损坏导致未安装时，
 * 才回退旧模型（太阳/月亮 Meeus 本身是 TOD；行星旧根数模型从 ICRF 正向岁差到 TOD）。
 * 站心视位置（光行时/椭球视差/周年光行差/TOD）由 [planetApparentTopocentric]、
 * [sunApparentTopocentric]、[moonApparentTopocentric] 提供；旧模型回退时只能返回
 * 地心 TOD（不额外叠站心视差），需要高精度站心方向的调用方应记录质量降低。
 */
object EphemerisProvider {
    fun planetGeocentricTod(body: Planets.Body, utcMs: Long): Moon.Ephemeris {
        if (JplEphemeris.isInstalled()) return JplEphemeris.geocentricTod(body, utcMs)
        val e = Planets.geocentric(body, utcMs)
        val p = Precession.icrsToTod(SkyContext.at(utcMs).jdTt)
        val w = apply(p, V.fromRaDec(e.raRad, e.decRad))
        return Moon.Ephemeris(
            Math.atan2(w[1], w[0]).let { if (it < 0) it + 2 * Math.PI else it },
            Math.asin(w[2].coerceIn(-1.0, 1.0)), e.distanceKm, 0.0,
        )
    }
    fun planetApparentTopocentric(body: Planets.Body, utcMs: Long, latDeg: Double, lonDeg: Double): Moon.Ephemeris {
        if (JplEphemeris.isInstalled()) return JplEphemeris.apparentTopocentric(body, utcMs, latDeg, lonDeg)
        // 旧模型无光行时/视差：回退地心TOD（上层应记录质量降低）
        return planetGeocentricTod(body, utcMs)
    }
    fun sunGeocentricTod(utcMs: Long): Moon.Ephemeris =
        if (JplEphemeris.isInstalled() && JplEphemeris.hasSun()) JplEphemeris.sunGeocentricTod(utcMs)
        else Moon.sunEphemerisAt(utcMs)
    fun moonGeocentricTod(utcMs: Long): Moon.Ephemeris =
        if (JplEphemeris.isInstalled()) JplEphemeris.moonGeocentricTod(utcMs)
        else Moon.ephemerisAt(utcMs)

    fun sunApparentTopocentric(utcMs: Long, latDeg: Double, lonDeg: Double): Moon.Ephemeris =
        if (JplEphemeris.isInstalled() && JplEphemeris.hasSun()) JplEphemeris.sunApparentTopocentric(utcMs, latDeg, lonDeg)
        else sunGeocentricTod(utcMs)

    fun moonApparentTopocentric(utcMs: Long, latDeg: Double, lonDeg: Double): Moon.Ephemeris =
        if (JplEphemeris.isInstalled()) JplEphemeris.moonApparentTopocentric(utcMs, latDeg, lonDeg)
        else moonGeocentricTod(utcMs)

    /** 当前进程是否在使用 DE440s（否 = 旧模型回退）。 */
    fun isDe440sActive(): Boolean = JplEphemeris.isInstalled()
}
