// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.astro.Moon
import com.dsh.starpos.astro.Planets
import java.io.File
import java.time.Instant
import org.junit.Test

/** 导出当前 Kotlin 星历供 DE440s 核验脚本比较。 */
class EphemerisCompareExportTest {
    @Test
    fun `export current moon sun planets`() {
        val root = File("..").absoluteFile
        val out = File(root, "docs/diagnostics/zenith-20261222"); out.mkdirs()
        val times = listOf(
            "2000-01-01T12:00:00Z", "2026-11-21T11:00:00Z", "2026-12-07T03:23:00Z",
            "2026-12-20T10:36:00Z", "2026-12-21T16:54:20Z", "2026-12-22T00:50:13Z",
            "2026-12-22T02:33:59Z", "2026-12-22T12:00:00Z", "2050-06-15T00:00:00Z", "2100-01-01T00:00:00Z",
            "2026-12-01T20:49:37Z",
        )
        val sb = StringBuilder("body,utcMillis,raDeg,decDeg,distanceKm\n")
        fun add(body: String, ms: Long, e: Moon.Ephemeris) {
            sb.append("%s,%d,%.10f,%.10f,%.3f\n".format(body, ms, Math.toDegrees(e.raRad), Math.toDegrees(e.decRad), e.distanceKm))
        }
        for (s in times) {
            val ms = Instant.parse(s).toEpochMilli()
            add("SUN", ms, Moon.sunEphemerisAt(ms))
            add("MOON", ms, Moon.ephemerisAt(ms))
            for (body in Planets.Body.values()) add(body.name, ms, Planets.geocentric(body, ms))
        }
        File(out, "ephemeris_kotlin.csv").writeText(sb.toString())
        println("EPHEM_EXPORT rows=${sb.lines().size - 1}")
    }
}
