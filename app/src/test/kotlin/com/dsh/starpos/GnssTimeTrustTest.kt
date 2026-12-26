// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos

import com.dsh.starpos.core.ClockMonitor
import com.dsh.starpos.core.FakeTimeSource
import com.dsh.starpos.core.GnssTimeTrustGate
import com.dsh.starpos.core.MemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GnssTimeTrustTest {
    private fun eval(
        permission: Boolean = true, gpsOn: Boolean = true, provider: String? = "gps",
        ageMs: Long = 2_000L, accuracyM: Double = 8.0, sats: Int = 8,
        integrity: String = "OK", utc: Long = 1_798_000_000_000L,
    ) = GnssTimeTrustGate.evaluate(
        permissionGranted = permission, gpsSwitchEnabled = gpsOn, provider = provider,
        ageMs = ageMs, accuracyM = accuracyM, satellitesUsed = sats,
        integrityLevel = integrity, utcMs = utc,
    )

    @Test fun `healthy live gps is trusted for GNSS time`() {
        val r = eval()
        assertTrue(r.trusted); assertEquals("可信", r.reason)
    }

    @Test fun `network and last-known providers are never trusted`() {
        assertFalse(eval(provider = "network").trusted)
        assertFalse(eval(provider = "gps:last-known").trusted)
        assertTrue(eval(provider = "network").reason.contains("没有GPS实时定位"))
        assertFalse(eval(provider = null).trusted)
    }

    @Test fun `gps switch off or permission missing rejects`() {
        assertFalse(eval(gpsOn = false).trusted)
        assertTrue(eval(gpsOn = false).reason.contains("系统GPS已关闭"))
        assertFalse(eval(permission = false).trusted)
        assertTrue(eval(permission = false).reason.contains("权限"))
    }

    @Test fun `stale fix or low accuracy or too few satellites rejects`() {
        assertFalse(eval(ageMs = 16_000L).trusted)
        assertFalse(eval(ageMs = -1L).trusted)
        assertFalse(eval(accuracyM = 51.0).trusted)
        assertFalse(eval(sats = 3).trusted)
        assertTrue(eval(sats = 3).reason.contains("卫星不足"))
    }

    @Test fun `integrity must be OK and UTC must be plausible`() {
        for (level in listOf("DENIED", "NETWORK_ONLY", "JAMMING_SUSPECT", "SPOOFING_SUSPECT", "WEAK", "NO_FIX")) {
            assertFalse("$level must be rejected", eval(integrity = level).trusted)
        }
        assertFalse(eval(utc = 0L).trusted)
        assertFalse(eval(utc = 1_500_000_000_000L).trusted)
    }
}

class ClockSyncSourceTest {
    @Test fun `gnss sync records source and base uncertainty`() {
        val time = FakeTimeSource(wall = 1_700_000_000_000L, elapsed = 1_000_000L)
        val monitor = ClockMonitor(time, MemoryStore())
        monitor.recordSync(offsetMs = 250L, source = "gnss", baseUncertaintyMs = 180.0)
        time.advance(ms = 60_000L)
        val st = monitor.status()
        assertEquals("gnss", st.lastSyncSource)
        assertTrue("base uncertainty must be honored: ${st.clockUncertaintyMs}", st.clockUncertaintyMs >= 180.0)
        assertTrue(!st.stale)
        assertEquals(250L, st.utcOffsetMs)
    }

    @Test fun `manual sync records source and larger uncertainty`() {
        val time = FakeTimeSource(wall = 1_700_000_000_000L, elapsed = 1_000_000L)
        val monitor = ClockMonitor(time, MemoryStore())
        monitor.recordSync(offsetMs = -1200L, source = "manual", baseUncertaintyMs = 750.0)
        time.advance(ms = 3_600_000L)
        val st = monitor.status()
        assertEquals("manual", st.lastSyncSource)
        assertTrue(st.clockUncertaintyMs >= 750.0)
        assertTrue(!st.stale)
    }

    @Test fun `default NTP sync remains 5ms base and ntp source`() {
        val time = FakeTimeSource(wall = 1_700_000_000_000L, elapsed = 1_000_000L)
        val monitor = ClockMonitor(time, MemoryStore())
        monitor.recordSync(offsetMs = 30L)
        time.advance(ms = 1_000L)
        val st = monitor.status()
        assertEquals("ntp", st.lastSyncSource)
        assertTrue("NTP base should stay ~5ms: ${st.clockUncertaintyMs}", st.clockUncertaintyMs < 20.0)
        assertTrue(st.clockUncertaintyMs >= 5.0)
    }

    @Test fun `never synced has null source`() {
        val st = ClockMonitor(FakeTimeSource(wall = 1_700_000_000_000L, elapsed = 1L), MemoryStore()).status()
        assertNull(st.lastSyncSource)
    }
}
