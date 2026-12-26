// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos

import com.dsh.starpos.astro.EphemerisProvider
import com.dsh.starpos.astro.Moon
import com.dsh.starpos.astro.Planets
import com.dsh.starpos.astro.SkyContext
import com.dsh.starpos.astro.ephemeris.JplEphemeris
import com.dsh.starpos.astro.ephemeris.KernelInstaller
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EphemerisProviderTest {
    private val ms = 1_796_158_177_000L // 2026-12-02
    private val root = File("..").absoluteFile

    private fun deg(v: Double) = Math.toDegrees(v)

    @Test
    fun `provider uses DE440s automatically when installed and falls back without it`() {
        val kernel = File(root, "ephemeris/de440s/de440s.bsp")
        assertTrue("kernel missing", kernel.isFile)
        assertTrue(JplEphemeris.install(kernel))
        try {
            assertTrue(EphemerisProvider.isDe440sActive())
            for (b in Planets.Body.entries) {
                val viaProvider = EphemerisProvider.planetGeocentricTod(b, ms)
                val viaJpl = JplEphemeris.geocentricTod(b, ms)
                assertEquals(viaProvider.raRad, viaJpl.raRad, 1e-15)
                assertEquals(viaProvider.decRad, viaJpl.decRad, 1e-15)
                // DE440s 与旧根数模型在这个时刻应明确不同（否则说明没有真正走 DE）
                JplEphemeris.uninstall()
                val legacy = EphemerisProvider.planetGeocentricTod(b, ms)
                assertTrue("$b provider legacy did not differ from DE", kotlin.math.abs(viaProvider.raRad - legacy.raRad) > 1e-8)
                assertTrue(JplEphemeris.install(kernel))
            }
            val sun = EphemerisProvider.sunGeocentricTod(ms)
            val jplSun = JplEphemeris.sunGeocentricTod(ms)
            assertEquals(deg(sun.raRad), deg(jplSun.raRad), 1e-10)
            val moon = EphemerisProvider.moonGeocentricTod(ms)
            val jplMoon = JplEphemeris.moonGeocentricTod(ms)
            assertEquals(deg(moon.raRad), deg(jplMoon.raRad), 1e-10)
            assertTrue("moon DE distance unexpected", moon.distanceKm in 350_000.0..410_000.0)
            println("DE_PROVIDER sunRA=${deg(sun.raRad)} moonRA=${deg(moon.raRad)} moonDist=${moon.distanceKm}")
        } finally {
            JplEphemeris.uninstall()
        }
        assertFalse(EphemerisProvider.isDe440sActive())
        val legacyMoon = EphemerisProvider.moonGeocentricTod(ms)
        assertEquals(Moon.ephemerisAt(ms).raRad, legacyMoon.raRad, 1e-15)
        val legacySun = EphemerisProvider.sunGeocentricTod(ms)
        assertEquals(Moon.sunEphemerisAt(ms).raRad, legacySun.raRad, 1e-15)
    }

    @Test
    fun `planet apparent topocentric is close to geocentric TOD`() {
        val kernel = File(root, "ephemeris/de440s/de440s.bsp")
        assertTrue(JplEphemeris.install(kernel))
        try {
            for (b in Planets.Body.entries) {
                val geo = JplEphemeris.geocentricTod(b, ms)
                val topo = EphemerisProvider.planetApparentTopocentric(b, ms, 31.23, 121.47)
                val sepDeg = deg(com.dsh.starpos.astro.V.angle(
                    com.dsh.starpos.astro.V.fromRaDec(geo.raRad, geo.decRad),
                    com.dsh.starpos.astro.V.fromRaDec(topo.raRad, topo.decRad),
                ))
                println(
                    "APPARENT_TOPO $b sep=$sepDeg deg geoRA=${deg(geo.raRad)} geoDec=${deg(geo.decRad)} " +
                        "topoRA=${deg(topo.raRad)} topoDec=${deg(topo.decRad)} geoDist=${geo.distanceKm} topoDist=${topo.distanceKm}",
                )
                assertTrue("$b apparent/geocentric too far: $sepDeg deg", sepDeg < 0.12)
                assertTrue("$b apparent distance not close", kotlin.math.abs(topo.distanceKm - geo.distanceKm) < 3_000_000.0)
                assertTrue("$b apparent distance nonpositive", topo.distanceKm > 0.0)
            }
        } finally {
            JplEphemeris.uninstall()
        }
    }

    @Test
    fun `moon and sun topocentric TOD parallax has expected sign and magnitude`() {
        val kernel = File(root, "ephemeris/de440s/de440s.bsp")
        assertTrue(JplEphemeris.install(kernel))
        try {
            val lat = 30.81912
            val lon = 120.71303
            val geoMoon = EphemerisProvider.moonGeocentricTod(ms)
            val topoMoon = EphemerisProvider.moonApparentTopocentric(ms, lat, lon)
            val moonSep = deg(com.dsh.starpos.astro.V.angle(
                com.dsh.starpos.astro.V.fromRaDec(geoMoon.raRad, geoMoon.decRad),
                com.dsh.starpos.astro.V.fromRaDec(topoMoon.raRad, topoMoon.decRad),
            ))
            val geoAlt = deg(Moon.altitudeRad(Moon.Site(Math.toRadians(lat), Math.toRadians(lon)), geoMoon, ms, SkyContext.at(ms).gast))
            val topoAlt = deg(Math.asin(
                kotlin.math.sin(Math.toRadians(lat)) * kotlin.math.sin(topoMoon.decRad) +
                    kotlin.math.cos(Math.toRadians(lat)) * kotlin.math.cos(topoMoon.decRad) *
                    kotlin.math.cos(SkyContext.at(ms).gast + Math.toRadians(lon) - topoMoon.raRad),
            ))
            val geoAltTrue = deg(Math.asin(
                kotlin.math.sin(Math.toRadians(lat)) * kotlin.math.sin(geoMoon.decRad) +
                    kotlin.math.cos(Math.toRadians(lat)) * kotlin.math.cos(geoMoon.decRad) *
                    kotlin.math.cos(SkyContext.at(ms).gast + Math.toRadians(lon) - geoMoon.raRad),
            ))
            val legacyTopoModel = geoAlt - deg(Moon.refractionRad(Math.toRadians(topoAlt)))
            println("TOPO_MOON sep=$moonSep deg geoAltTrue=$geoAltTrue topoAltTrue=$topoAlt legacyTopoModel=$legacyTopoModel geoDist=${geoMoon.distanceKm} topoDist=${topoMoon.distanceKm}")
            assertTrue("moon parallax direction changed too little: $moonSep", moonSep > 0.3)
            assertTrue("moon parallax direction changed too much: $moonSep", moonSep < 1.1)
            assertTrue("moon topo distance not lower than geocentric", topoMoon.distanceKm < geoMoon.distanceKm)
            assertTrue("moon topo distance too different: ${geoMoon.distanceKm - topoMoon.distanceKm}", geoMoon.distanceKm - topoMoon.distanceKm < 7_000.0)
            assertTrue("moon topocentric altitude is not below geocentric", topoAlt < geoAltTrue - 0.2)
            assertTrue("moon topocentric altitude disagrees with parallax model: $topoAlt vs $legacyTopoModel", kotlin.math.abs(topoAlt - legacyTopoModel) < 0.05)

            val geoSun = EphemerisProvider.sunGeocentricTod(ms)
            val topoSun = EphemerisProvider.sunApparentTopocentric(ms, lat, lon)
            val sunSep = deg(com.dsh.starpos.astro.V.angle(
                com.dsh.starpos.astro.V.fromRaDec(geoSun.raRad, geoSun.decRad),
                com.dsh.starpos.astro.V.fromRaDec(topoSun.raRad, topoSun.decRad),
            ))
            println("TOPO_SUN sep=$sunSep deg geoDist=${geoSun.distanceKm} topoDist=${topoSun.distanceKm}")
            assertTrue("sun apparent/geocentric too far: $sunSep", sunSep < 0.01)
            assertTrue("sun topo distance unexpected", topoSun.distanceKm in 1.4e8..1.6e8)
        } finally {
            JplEphemeris.uninstall()
        }
    }

    @Test
    fun `geometric altitude uses topocentric TOD and does not add refraction`() {
        val kernel = File(root, "ephemeris/de440s/de440s.bsp")
        assertTrue("kernel missing", kernel.isFile)
        assertTrue(JplEphemeris.install(kernel))
        try {
            val lat = 30.8
            val lon = 120.7
            val site = Moon.Site(Math.toRadians(lat), Math.toRadians(lon))
            val gast = SkyContext.at(ms).gast
            val topo = EphemerisProvider.moonApparentTopocentric(ms, lat, lon)
            val geo = EphemerisProvider.moonGeocentricTod(ms)
            val geom = Moon.geometricAltitudeRad(site, topo, gast)
            val ha = gast + site.lonRad - topo.raRad
            val manual = Math.asin(
                kotlin.math.sin(site.latRad) * kotlin.math.sin(topo.decRad) +
                    kotlin.math.cos(site.latRad) * kotlin.math.cos(topo.decRad) * kotlin.math.cos(ha),
            )
            assertEquals("geometricAltitude must match the topocentric geometric formula", manual, geom, 1e-12)
            val legacyApparent = Moon.altitudeRad(site, geo, ms, gast) // geocentric + simplified parallax + refraction
            val refr = Moon.refractionRad(geom)
            val diffDeg = deg(legacyApparent - geom - refr)
            println("GEOM_ALT topoGeom=${deg(geom)} legacyApparent=${deg(legacyApparent)} refr=${deg(refr)} diffDeg=$diffDeg")
            // 去掉折射后，旧“地心+简化视差”与站心视位置几何高度应在 0.05° 内（月亮视差量级 ~1° 已由 topo 吸收）。
            assertTrue("legacy apparent altitude minus refraction should approximate topocentric geometric altitude, diff=$diffDeg", kotlin.math.abs(diffDeg) < 0.05)
        } finally {
            JplEphemeris.uninstall()
        }
    }

    @Test
    fun `DE440s moon phase angle carries a real illuminated fraction`() {
        val kernel = File(root, "ephemeris/de440s/de440s.bsp")
        assertTrue("kernel missing", kernel.isFile)
        assertTrue(JplEphemeris.install(kernel))
        try {
            val lat = 30.8
            val lon = 120.7
            val geo = EphemerisProvider.moonGeocentricTod(ms)
            val topo = EphemerisProvider.moonApparentTopocentric(ms, lat, lon)
            val legacy = Moon.ephemerisAtLegacy(ms)
            println("MOON_PHASE ms=$ms geoLit=${geo.illuminatedFraction} topoLit=${topo.illuminatedFraction} legacyLit=${legacy.illuminatedFraction} geoPhase=${geo.phaseAngleRad}")
            // 2026-12-02 不是满月：旧实现 phaseAngle=0 使 lit=1.0，亮部质量门控会拒绝所有非满月包。
            assertTrue("DE440s moon illuminatedFraction should not be hard-coded full moon", geo.illuminatedFraction < 0.95)
            assertTrue("topocentric moon phase should stay close to geocentric", kotlin.math.abs(topo.illuminatedFraction - geo.illuminatedFraction) < 0.05)
            assertTrue("DE440s moon phase should agree coarsely with legacy Meeus phase", kotlin.math.abs(geo.illuminatedFraction - legacy.illuminatedFraction) < 0.12)
        } finally {
            JplEphemeris.uninstall()
        }
    }
}
