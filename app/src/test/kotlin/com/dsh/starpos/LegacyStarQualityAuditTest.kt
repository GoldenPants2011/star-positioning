// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.StarVertical
import java.io.File
import org.junit.Test

/** 比较旧 Nov 与新 Dec 星光包的姿态/重力稳定性、拖尾、星解质量。 */
class LegacyStarQualityAuditTest {
    @Test
    fun `compare legacy and dec frame quality`() {
        val inbox = File(File("..").absoluteFile, "field-inbox")
        val ext = ExtrinsicConfig(
            -0.00709828928340311, -0.018957166805805004, 0.012798485075147843,
            "dec07-handeye", "handeye",
        )
        val sv = StarVertical(doubleArrayOf(
            Math.toRadians(2.974), Math.toRadians(-0.034), Math.toRadians(-4.835),
        ))
        val names = listOf(
            "session-20261120-003438.zip", "session-20261120-034851.zip",
            "session-20261120-202453.zip", "session-20261122-000444.zip",
            "star-cam0-session-20261207-032316.zip",
        )
        for (name in names) {
            val z = File(inbox, name); if (!z.isFile) continue
            println("=== $name")
            BundleReader.open(z).use { r ->
                val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                    ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
                val a = FieldAnalyzer.analyze(r, Fixtures.catalog, ext, sv, accelBiasOverride = bias)
                for (f in a.frames) {
                    println("  f%2d det=%3d match=%2d rms=%5.1f\" attSig=%.3f gravSig=%.3f static=%s aspect=%.2f err=%s reason=%s warn=%s".format(
                        f.index, f.detections, f.matched, f.rmsArcsec, f.attitudeSigmaDeg,
                        f.gravitySigmaDeg, f.gravityStatic, f.maxPsfAspect,
                        f.truthErrorKm?.let { "%.0f".format(it) } ?: "-", f.reason ?: "-", f.warnings.joinToString("|"),
                    ))
                }
            }
        }
    }
}
