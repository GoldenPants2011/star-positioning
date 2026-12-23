// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.field.CalibrationSnapshot
import com.dsh.starpos.field.DelayedTimeSync
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.JsonText
import com.dsh.starpos.field.StarVertical
import com.dsh.starpos.field.asMap
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossTerminalTimeTest {

    private fun tempDir(): File = File.createTempFile("starpos-portable-", "").apply {
        delete(); mkdirs()
    }

    @Test
    fun `calibration snapshot roundtrips full matrices and star vertical`() {
        val m = doubleArrayOf(
            0.996, 0.094, 0.026,
            -0.095, 0.996, 0.0002,
            -0.027, -0.003, 1.0007,
        )
        val ext = ExtrinsicConfig(-0.001, 0.026, -0.094, "note", "two-body", m)
        val sv = StarVertical(
            doubleArrayOf(Math.toRadians(2.9), Math.toRadians(-0.03), Math.toRadians(-4.8)),
            "sv", "fit", ext.fingerprint(),
        )
        val snap = CalibrationSnapshot(
            123456789L, ext, sv,
            accelBiasMg = doubleArrayOf(25.0, -19.0, 1.0),
            accelMap = DoubleArray(9) { if (it % 4 == 0) 1.0 else 0.0 },
            catalogLabel = "HYG v41 · J2000",
        )
        val back = CalibrationSnapshot.fromMap(snap.toMap())!!
        assertEquals(123456789L, back.capturedAtUtcMs)
        assertNotNull(back.extrinsic)
        assertEquals(ext.fingerprint(), back.extrinsic!!.fingerprint())
        assertEquals(ext.source, back.extrinsic!!.source)
        assertNotNull(back.starVertical)
        assertEquals(sv.extrinsicFingerprint, back.starVertical!!.extrinsicFingerprint)
        assertEquals(sv.dtRad[0], back.starVertical!!.dtRad[0], 1e-12)
        assertEquals(25.0, back.accelBiasMg!![0], 1e-12)
        assertEquals("HYG v41 · J2000", back.catalogLabel)
    }

    @Test
    fun `delayed time rewrites only session json and preserves raw entries`() {
        val dir = tempDir()
        val zip = File(dir, "offline.zip")
        val manifest = linkedMapOf(
            "schema" to 1,
            "session_id" to "offline",
            "created_at_utc_ms" to 1000L,
            "app_version" to "test",
            "device" to emptyMap<String, Any?>(),
            "capture" to linkedMapOf("boot_id" to "boot:same", "time_quality" to "offline_unverified"),
            "clock" to emptyMap<String, Any?>(),
            "frames" to listOf(
                linkedMapOf(
                    "index" to 0,
                    "sensor_timestamp_ns" to 8_000_000_000L,
                    "elapsed_realtime_ns" to 8_000_000_000L,
                    "wall_clock_utc_ms" to 1_699_999_000_000L,
                    "exposure_ns" to 500_000_000L,
                    "time_source" to "offline",
                ),
            ),
            "time_audit" to linkedMapOf(
                "capture_boot_id" to "boot:same",
                "capture_time_quality" to "offline_unverified",
                "delayed_applied" to false,
            ),
        )
        ZipOutputStream(FileOutputStream(zip)).use { z ->
            z.putNextEntry(ZipEntry("session.json"))
            z.write(JsonText.write(manifest).toByteArray(Charsets.UTF_8))
            z.closeEntry()
            z.putNextEntry(ZipEntry("frames/frame_000.bin"))
            z.write(byteArrayOf(1, 2, 3, 4))
            z.closeEntry()
        }
        val syncElapsed = 10_000_000_000L
        val syncUtc = 1_700_000_000_000L
        val before = DelayedTimeSync.inspect(zip, "boot:same")
        assertTrue(before.canDelay)
        assertEquals("boot:same", before.bootId)
        val r = DelayedTimeSync.applyToFile(
            zip, "boot:same", "boot:same", syncElapsed, syncUtc,
            syncOffsetMs = 0L, baseUncertaintyMs = 5.0, ntpRttMs = 10L,
            nowUtcMs = syncUtc,
        )
        println("delayed result: ${r.message}")
        assertTrue(r.applied)
        assertEquals(1, r.frames)
        val after = DelayedTimeSync.inspect(zip, "boot:same")
        assertTrue(after.delayedApplied)
        assertFalse(after.canDelay)
        assertFalse(DelayedTimeSync.inspect(zip, "boot:other").canDelay)
        ZipFile(zip).use { z ->
            val root = JsonText.parse(z.getInputStream(z.getEntry("session.json")).use { it.readBytes().toString(Charsets.UTF_8) }).asMap()
            val f = (root["frames"] as List<*>)[0].asMap()
            assertEquals(1_699_999_998_000L, (f["utc_exposure_start_ms"] as Number).toLong())
            assertEquals(1_699_999_998_250L, (f["utc_exposure_mid_ms"] as Number).toLong())
            assertEquals("delayed", f["time_source"])
            assertEquals(8_000_000_000L, (f["sensor_timestamp_ns"] as Number).toLong())
            assertTrue((f["utc_uncertainty_ms"] as Number).toDouble() > 5.0)
            val audit = root["time_audit"].asMap()
            assertEquals(true, audit["delayed_applied"])
            assertEquals("boot:same", audit["capture_boot_id"])
            assertEquals("boot:same", audit["post_sync"].asMap()["boot_id"])
            assertEquals(byteArrayOf(1, 2, 3, 4).toList(), z.getInputStream(z.getEntry("frames/frame_000.bin")).readBytes().toList())
        }
        // 重复执行不再改；boot 不同明确拒绝。
        assertFalse(DelayedTimeSync.applyToFile(zip, "boot:same", "boot:same", syncElapsed, syncUtc, 0, 5.0, 10, syncUtc).applied)
        assertFalse(DelayedTimeSync.applyToFile(zip, "boot:same", "boot:other", syncElapsed, syncUtc, 0, 5.0, 10, syncUtc).applied)
    }

    @Test
    fun `delayed time frame formula and uncertainty`() {
        val ft = DelayedTimeSync.frameTime(
            sensorTimestampNs = 8_000_000_000L,
            exposureNs = 500_000_000L,
            syncElapsedNs = 10_000_000_000L,
            syncUtcMs = 1_700_000_000_000L,
            baseUncertaintyMs = 5.0,
        )
        assertEquals(1_699_999_998_000L, ft.startMs)
        assertEquals(1_699_999_998_250L, ft.midMs)
        assertEquals(5.06, ft.uncertaintyMs, 0.01)
    }
}
