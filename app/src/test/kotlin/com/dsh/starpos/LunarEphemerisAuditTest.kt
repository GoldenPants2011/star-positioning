// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.Moon
import com.dsh.starpos.astro.SkyContext
import com.dsh.starpos.astro.V
import java.io.File
import org.junit.Test

/** 检查今晚月亮高度验证实际使用的是完整 Meeus 47，而不是旧截断星历。 */
class LunarEphemerisAuditTest {
    @Test
    fun `compare full and legacy lunar ephemeris on tonight moon frames`() {
        val site = Moon.Site(Math.toRadians(30.8191), Math.toRadians(120.7129))
        // 00:54:20、00:54:38、00:55:56、00:58:46、00:59:06、00:59:26 本地 CST 的大致 UTC
        val stamps = listOf(
            "2026-12-21T16:54:20Z", "2026-12-21T16:54:38Z", "2026-12-21T16:55:56Z",
            "2026-12-21T16:58:46Z", "2026-12-21T16:59:06Z", "2026-12-21T16:59:26Z",
        )
        for (s in stamps) {
            val t = java.time.Instant.parse(s).toEpochMilli()
            val full = Moon.ephemerisAt(t)
            val legacy = Moon.ephemerisAtLegacy(t)
            val ctx = SkyContext.at(t)
            val aFull = Math.toDegrees(Moon.altitudeRad(site, full, t, ctx.gast))
            val aLegacy = Math.toDegrees(Moon.altitudeRad(site, legacy, t, ctx.gast))
            val ang = Math.toDegrees(V.angle(V.fromRaDec(full.raRad, full.decRad), V.fromRaDec(legacy.raRad, legacy.decRad)))
            println("%s fullAlt=%.3f legacyAlt=%.3f dAlt=%.4f° dDir=%.4f° dist=%.1f/%.1f km".format(
                s, aFull, aLegacy, aFull - aLegacy, ang, full.distanceKm, legacy.distanceKm,
            ))
        }
    }
}
