// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos.astro.ephemeris

import com.dsh.starpos.astro.Aberration
import com.dsh.starpos.astro.Moon
import com.dsh.starpos.astro.Planets
import com.dsh.starpos.astro.Precession
import com.dsh.starpos.astro.SkyContext
import com.dsh.starpos.astro.V
import com.dsh.starpos.astro.apply
import com.dsh.starpos.astro.transpose
import java.io.File
import kotlin.math.sqrt

/**
 * DE440s 生产接入（NASA/JPL SPK Type2；TDB 时间）。
 *
 * APK 启动时由 `EphemerisAvailability` 自动校验并安装内置 kernel，不再需要用户选择。
 *  - [geocentric]：ICRF/J2000 地心几何位置（与旧 Planets.geocentric 返回值约定一致）；
 *  - `*GeocentricTod`：ICRF 几何 → 岁差章动后的 TOD 地心方向，供星图/预览/解算统一使用；
 *  - [apparentTopocentric] / [moonApparentTopocentric] / [sunApparentTopocentric]：
 *    SSB 目标在减速时刻 − 观测时刻地球（含 WGS84 椭球站心）→ 周年光行差 → 岁差章动 TOD。
 * 上层太阳系查询统一走 `EphemerisProvider`；kernel 不可用时由 provider 回退旧模型。
 */
object JplEphemeris {
    private const val C_KM_S = 299792.458
    private const val LIGHT_TIME_ITERATIONS = 4

    @Volatile private var reader: SpkReader? = null
    @Volatile var installedFile: String? = null

    fun install(file: File): Boolean = runCatching {
        reader = SpkReader(file.readBytes()); installedFile = file.absolutePath; true
    }.getOrDefault(false)
    fun uninstall() { reader = null; installedFile = null }
    fun isInstalled(): Boolean = reader != null
    fun hasSun(): Boolean = reader?.has(0, 10) == true

    private fun r() = reader ?: error("DE440s 未安装")
    private fun add(a: DoubleArray, b: DoubleArray, sign: Double = 1.0) =
        doubleArrayOf(a[0] + sign * b[0], a[1] + sign * b[1], a[2] + sign * b[2])
    private fun vec(c: Int, t: Int, tdbSec: Double) = r().compute(c, t, tdbSec)
    /** 地球（不是地月质心）：SSB→EMB + EMB→Earth。 */
    private fun earth(tdbSec: Double) = add(vec(0, 3, tdbSec), vec(3, 399, tdbSec))
    private fun moonGeo(tdbSec: Double): DoubleArray = add(vec(3, 301, tdbSec), vec(3, 399, tdbSec), -1.0)
    private fun tdbSec(utcMs: Long): Double {
        val tt = utcMs / 1000.0 - 946728000.0 + 69.184
        val g = Math.toRadians(357.53 + 0.98560028 * (tt / 86400.0))
        return tt + 0.001657 * kotlin.math.sin(g)
    }

    private fun eph(v: DoubleArray, phaseAngleRad: Double = 0.0): Moon.Ephemeris {
        val d = sqrt(v[0]*v[0] + v[1]*v[1] + v[2]*v[2])
        val ra = Math.atan2(v[1], v[0]).let { if (it < 0) it + 2 * Math.PI else it }
        return Moon.Ephemeris(ra, Math.asin((v[2] / d).coerceIn(-1.0, 1.0)), d, phaseAngleRad)
    }

    private fun toTod(v: DoubleArray, utcMs: Long, phaseAngleRad: Double = 0.0): Moon.Ephemeris {
        val p = Precession.icrsToTod(SkyContext.at(utcMs).jdTt)
        return eph(apply(p, v), phaseAngleRad)
    }

    /**
     * 精确 WGS84 椭球观测者地心向量（TOD 轴；ENU 投影到 up/north），单位 km（与 SPK 一致）。
     * 返回在 ICRS 轴下的向量（与 SPK 地心位置同一参考系）。
     */
    private fun observerIcr(latDeg: Double, lonDeg: Double, ctx: SkyContext, p: Array<DoubleArray>): DoubleArray {
        val e2 = 6.69437999014e-3
        val lat = Math.toRadians(latDeg)
        val lst = ctx.gast + Math.toRadians(lonDeg)
        val up = V.fromRaDec(lst, lat)
        val north = doubleArrayOf(
            -kotlin.math.sin(lat) * kotlin.math.cos(lst),
            -kotlin.math.sin(lat) * kotlin.math.sin(lst),
            kotlin.math.cos(lat),
        )
        // SPK 段输出单位是 km；这里必须用 6378.137 km 而不是 6378137 m。
        val n = 6378.137 / sqrt(1 - e2 * kotlin.math.sin(lat) * kotlin.math.sin(lat))
        val upCoeff = (n * (1 - e2)) * kotlin.math.sin(lat) * kotlin.math.sin(lat) +
            n * kotlin.math.cos(lat) * kotlin.math.cos(lat)
        val northCoeff = -n * kotlin.math.cos(lat) * kotlin.math.sin(lat) +
            n * (1 - e2) * kotlin.math.sin(lat) * kotlin.math.cos(lat)
        val obsTod = doubleArrayOf(
            up[0] * upCoeff + north[0] * northCoeff,
            up[1] * upCoeff + north[1] * northCoeff,
            up[2] * upCoeff + north[2] * northCoeff,
        )
        return apply(transpose(p), obsTod)
    }

    /** 行星质心在 SSB 中的 ICRF 位置（km）。 */
    private fun planetSsb(body: Planets.Body, tdb: Double): DoubleArray = when (body) {
        Planets.Body.MERCURY -> add(vec(0, 1, tdb), vec(1, 199, tdb))
        Planets.Body.VENUS -> add(vec(0, 2, tdb), vec(2, 299, tdb))
        Planets.Body.MARS -> vec(0, 4, tdb)
        Planets.Body.JUPITER -> vec(0, 5, tdb)
        Planets.Body.SATURN -> vec(0, 6, tdb)
    }

    private fun geocentricVec(body: Planets.Body, utcMs: Long): DoubleArray {
        val tdb = tdbSec(utcMs)
        return add(planetSsb(body, tdb), earth(tdb), -1.0)
    }

    fun geocentric(body: Planets.Body, utcMs: Long): Moon.Ephemeris = eph(geocentricVec(body, utcMs))

    /** 行星星历：地球中心几何位置 → TOD 地心方向（仅岁差章动，不含光行时/视差）。 */
    fun geocentricTod(body: Planets.Body, utcMs: Long): Moon.Ephemeris = toTod(geocentricVec(body, utcMs), utcMs)

    fun sunGeocentricTod(utcMs: Long): Moon.Ephemeris {
        val tdb = tdbSec(utcMs)
        val v = add(vec(0, 10, tdb), earth(tdb), -1.0)
        return toTod(v, utcMs)
    }

    /**
     * 月相角（rad，0=满月，π=新月）：从月球看“地球方向”与“太阳方向”的夹角。
     * 旧实现所有天体一律返回 0，导致 DE440s 下月亮 illuminatedFraction 恒为 1；
     * 依赖亮部占比的质量门控会把不满月误判成亮部偏差过大而拒绝。
     */
    private fun moonPhaseAngleRad(tdb: Double, moonRelEarth: DoubleArray): Double {
        val sunRelEarth = add(vec(0, 10, tdb), earth(tdb), -1.0)
        val toEarth = doubleArrayOf(-moonRelEarth[0], -moonRelEarth[1], -moonRelEarth[2])
        val toSun = doubleArrayOf(
            sunRelEarth[0] - moonRelEarth[0],
            sunRelEarth[1] - moonRelEarth[1],
            sunRelEarth[2] - moonRelEarth[2],
        )
        val cosA = V.dot(V.unit(toEarth), V.unit(toSun)).coerceIn(-1.0, 1.0)
        return Math.acos(cosA)
    }

    fun moonGeocentricTod(utcMs: Long): Moon.Ephemeris {
        val tdb = tdbSec(utcMs)
        val geo = moonGeo(tdb)
        return toTod(geo, utcMs, moonPhaseAngleRad(tdb, geo))
    }

    /**
     * 站心视方向：输入为“目标在减速时刻相对观测时刻地球中心的 ICRF 向量（km）”。
     * 减去观测时刻 WGS84 椭球站心向量 → 一阶周年光行差 → ICRS→TOD（岁差+章动）。
     * 不含大气折射；太阳角半径请用 696340 km / distanceKm，不能用 Moon.Ephemeris.angularRadiusRad。
     */
    private fun topoApparent(
        geoRelEarth: DoubleArray,
        utcMs: Long,
        latDeg: Double,
        lonDeg: Double,
        phaseAngleRad: Double = 0.0,
    ): Moon.Ephemeris {
        val ctx = SkyContext.at(utcMs)
        val p = Precession.icrsToTod(ctx.jdTt)
        val obsIcr = observerIcr(latDeg, lonDeg, ctx, p)
        val topoIcr = V.sub(geoRelEarth, obsIcr)
        val len = V.norm(topoIcr)
        // 一阶年周光行差（~20″）在 ICRS 方向上加；再转 TOD。
        val aberrIcr = V.scale(Aberration.apply(V.unit(topoIcr), ctx.jdTt), len)
        return eph(apply(p, aberrIcr), phaseAngleRad)
    }

    /** 对给定“相对地球中心”的目标函数做光行时迭代，期间地球固定在观测时刻。 */
    private inline fun lightTimeGeocentric(
        baseTdb: Double,
        targetGeo: (Double) -> DoubleArray,
    ): DoubleArray {
        var ret = baseTdb
        var geo = targetGeo(ret)
        repeat(LIGHT_TIME_ITERATIONS) {
            ret = baseTdb - V.norm(geo) / C_KM_S
            geo = targetGeo(ret)
        }
        return geo
    }

    fun apparentTopocentric(body: Planets.Body, utcMs: Long, latDeg: Double, lonDeg: Double): Moon.Ephemeris {
        val baseTdb = tdbSec(utcMs)
        val earthAtBase = earth(baseTdb)
        val geo = lightTimeGeocentric(baseTdb) { t -> V.sub(planetSsb(body, t), earthAtBase) }
        return topoApparent(geo, utcMs, latDeg, lonDeg)
    }

    /**
     * 太阳站心视位置（TOD）：SSB 太阳在减速时刻 − 观测时刻地球 − WGS84 站心 → 光行差 → TOD。
     * 距离为站心距离（km），可为上层计算太阳视半径 696340 / distanceKm。
     */
    fun sunApparentTopocentric(utcMs: Long, latDeg: Double, lonDeg: Double): Moon.Ephemeris {
        val baseTdb = tdbSec(utcMs)
        val earthAtBase = earth(baseTdb)
        val geo = lightTimeGeocentric(baseTdb) { t -> V.sub(vec(0, 10, t), earthAtBase) }
        return topoApparent(geo, utcMs, latDeg, lonDeg)
    }

    /**
     * 月球站心视位置（TOD）：SSB 月球（0→3 + 3→301）在减速时刻 − 观测时刻地球 − WGS84 站心 → 光行差 → TOD。
     * 距离为站心距离（km）。
     */
    fun moonApparentTopocentric(utcMs: Long, latDeg: Double, lonDeg: Double): Moon.Ephemeris {
        val baseTdb = tdbSec(utcMs)
        val earthAtBase = earth(baseTdb)
        val geoPhase = moonGeo(baseTdb)
        val geo = lightTimeGeocentric(baseTdb) { t -> V.sub(add(vec(0, 3, t), vec(3, 301, t)), earthAtBase) }
        return topoApparent(geo, utcMs, latDeg, lonDeg, moonPhaseAngleRad(baseTdb, geoPhase))
    }
}
