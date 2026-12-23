// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.android.CalibrationProfiles
import com.dsh.starpos.android.DeviceParams
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.StarVertical
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationProfilesTest {
    @Test
    fun `paired profile switch freeze and migration`() {
        val dir = kotlin.io.path.createTempDirectory("profiles-test").toFile()
        val oldExt = ExtrinsicConfig(0.0, -0.0989, 0.0, "old", "test-old", doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))
        val oldSv = StarVertical(doubleArrayOf(0.0, 0.099, 0.0), "old sv", "test-old", oldExt.fingerprint())
        File(dir, ExtrinsicConfig.FILE).writeText(oldExt.toJson())
        File(dir, DeviceParams.STAR_VERTICAL_FILE).writeText(oldSv.toJson())
        CalibrationProfiles.ensureInitialized(dir)
        val first = CalibrationProfiles.list(dir)
        assertEquals(1, first.size)
        assertTrue(first[0].active)
        assertEquals(oldExt.fingerprint(), first[0].starVertical.extrinsicFingerprint)

        val newExt = ExtrinsicConfig(0.0001, -0.0203, -0.0017, "plumb", "plumb-manual", null)
        val newId = CalibrationProfiles.createProfile(dir, "垂线候选", newExt, StarVertical.DEFAULT, "待拟合星垂")
        assertEquals(2, CalibrationProfiles.list(dir).size)
        val newInfo = CalibrationProfiles.list(dir).first { it.id == newId }
        assertEquals(0.0, newInfo.starVertical.magnitudeDeg, 1e-9)
        assertEquals(newExt.fingerprint(), newInfo.starVertical.extrinsicFingerprint)
        assertFalse(newInfo.active)

        // 未激活的 profile 可写星垂，且不会改变 active
        val fitted = StarVertical(doubleArrayOf(0.001, -0.004, 0.002), "new sv", "test-fit")
        assertTrue(CalibrationProfiles.saveStarVertical(dir, newId, fitted))
        assertEquals(oldExt.fingerprint(), ExtrinsicConfig.load(File(dir, ExtrinsicConfig.FILE))!!.fingerprint())

        // 成对切换
        assertTrue(CalibrationProfiles.switchTo(dir, newId))
        val activeExt = ExtrinsicConfig.load(File(dir, ExtrinsicConfig.FILE))!!
        val activeSv = StarVertical.load(File(dir, DeviceParams.STAR_VERTICAL_FILE))!!
        assertEquals(newExt.fingerprint(), activeExt.fingerprint())
        assertEquals(newExt.fingerprint(), activeSv.extrinsicFingerprint)
        assertEquals(Math.toDegrees(kotlin.math.sqrt(0.001 * 0.001 + 0.004 * 0.004 + 0.002 * 0.002)), activeSv.magnitudeDeg, 0.001)
        assertTrue(CalibrationProfiles.list(dir).first { it.id == newId }.active)
        // 旧 profile 仍有旧星垂
        val oldAgain = CalibrationProfiles.list(dir).first { it.id != newId }
        assertEquals(oldSv.magnitudeDeg, oldAgain.starVertical.magnitudeDeg, 1e-9)

        // 冻结禁止写入/同步
        assertTrue(CalibrationProfiles.setFrozen(dir, newId, true))
        assertFalse(CalibrationProfiles.saveStarVertical(dir, newId, StarVertical.DEFAULT))
        File(dir, DeviceParams.STAR_VERTICAL_FILE).writeText(StarVertical.DEFAULT.toJson())
        assertFalse(CalibrationProfiles.syncActiveFromFiles(dir))
        // 冻结的 profile 仍可切回另一套未冻结旧 profile
        val oldId = first[0].id
        assertTrue(CalibrationProfiles.switchTo(dir, oldId))
        assertEquals(oldSv.magnitudeDeg, StarVertical.load(File(dir, DeviceParams.STAR_VERTICAL_FILE))!!.magnitudeDeg, 1e-9)
    }
}
