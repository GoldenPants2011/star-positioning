// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.ExtrinsicEstimator
import java.io.File
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewExtDataProbeTest {
    @Test
    fun `probe 20261221 ext package`() {
        val zip = File("../field-inbox/ext-cam0-session-20261221-042336.zip")
        if (!zip.isFile) { println("missing $zip"); return }
        val cur = ExtrinsicConfig.load(File("../config/extrinsic.json"))
        val oldHandeye = ExtrinsicConfig(
            rx = -0.00709828928340311,
            ry = -0.018957166805805004,
            rz = 0.012798485075147843,
            source = "dec07-handeye",
        )
        BundleReader.open(zip).use { r ->
            val est = ExtrinsicEstimator.estimate(r, Fixtures.catalog)
            println("message=${est.message}")
            println("pairs=${est.pairsUsed} medRot=%.2f°".format(est.medianRotationDeg))
            assertNull("1s 长曝光标定包必须拒绝自动写入", est.config)
            assertTrue("应说明曝光过长", est.message.contains("曝光过长"))
            val c = est.config
            if (c != null) {
                println("config angle=%.3f° rx=%.6f ry=%.6f rz=%.6f".format(c.angleDeg, c.rx, c.ry, c.rz))
                cur?.let { println("diff current=%.3f°".format(c.maxMappingDiffDeg(it))) }
                println("diff dec07 handeye=%.3f°".format(c.maxMappingDiffDeg(oldHandeye)))
            }
        }
    }
}
