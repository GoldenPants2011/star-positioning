// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos

import com.dsh.starpos.astro.Planets
import com.dsh.starpos.astro.ephemeris.JplEphemeris
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class JplEphemerisTest {
    @Test
    fun `DE440s kotlin reader matches reference positions`() {
        val root = File("..").absoluteFile
        val f = File(root, "ephemeris/de440s/de440s.bsp")
        if (!f.isFile) { println("no kernel, skip"); return }
        assertTrue("install", JplEphemeris.install(f))
        val ms = 1796158177000L
        val checks = mapOf(
            Planets.Body.MARS to doubleArrayOf(154.73471065, 12.98639278, 175024198.4),
            Planets.Body.JUPITER to doubleArrayOf(148.95801063, 13.45811100, 750945093.4),
            Planets.Body.SATURN to doubleArrayOf(8.02430143, 0.65235542, 1332664368.5),
            Planets.Body.VENUS to doubleArrayOf(206.68240327, -9.34099906, 64684271.7),
        )
        for ((b, e) in checks) {
            val p = Planets.geocentric(b, ms)
            val ra = Math.toDegrees(p.raRad); val dec = Math.toDegrees(p.decRad)
            println("JPL_KOTLIN $b ra=$ra dec=$dec dist=${p.distanceKm}")
            assertTrue("$b RA mismatch $ra vs ${e[0]}", kotlin.math.abs(ra - e[0]) < 0.01)
            assertTrue("$b Dec mismatch $dec vs ${e[1]}", kotlin.math.abs(dec - e[1]) < 0.01)
            assertTrue("$b dist mismatch", kotlin.math.abs(p.distanceKm - e[2]) < 2000)
        }
        JplEphemeris.uninstall()
    }
}
