// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.StarVertical
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtrinsicRepresentationTest {

    private val current = ExtrinsicConfig(
        rx = -0.00174, ry = 0.02681, rz = -0.09471,
        m = doubleArrayOf(
            0.9960206420637016, 0.09406802450023957, 0.026658446736853858,
            -0.09512199617683142, 0.9959788511588159, 1.7395982749753014E-4,
            -0.026899561824433225, -0.0033098052794361503, 1.0007228372309471,
        ),
    )

    private val handeye = ExtrinsicConfig(
        rx = -0.00709828928340311,
        ry = -0.018957166805805004,
        rz = 0.012798485075147843,
    )

    @Test
    fun `matrix angle is real rotation not trace over three`() {
        // 统一口径：矩阵作用到相机方向上的最大夹角约 5.67°；
        // 旧界面 trace/3 给的是 3.99°，会低估实际修正。
        assertEquals(5.67, current.angleDeg, 0.05)
    }

    @Test
    fun `matrix mapping difference is the gate metric`() {
        val maxDiff = current.maxMappingDiffDeg(handeye)
        assertTrue("mapping diff=$maxDiff", maxDiff > 6.0)
        assertTrue(current.maxMappingDiffDeg(handeye) > 3.0)
    }

    @Test
    fun `star vertical carries extrinsic fingerprint`() {
        val sv = StarVertical(doubleArrayOf(0.01, 0.02, 0.03), "t", "test", current.fingerprint())
        val f = File.createTempFile("star-vertical", ".json")
        try {
            f.writeText(sv.toJson())
            val back = StarVertical.load(f)!!
            assertEquals(sv.extrinsicFingerprint, back.extrinsicFingerprint)
        } finally {
            f.delete()
        }
    }
}
