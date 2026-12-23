// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos

import com.dsh.starpos.field.BundleReader
import com.dsh.starpos.field.ExtrinsicConfig
import com.dsh.starpos.field.FieldAnalyzer
import com.dsh.starpos.field.PlumbCalibrationSolver
import com.dsh.starpos.field.PlumbCalibrationSolver.Tap
import com.dsh.starpos.field.PlumbCalibrationSolver.TapPair
import java.io.File
import org.junit.Test

/**
 * 用 12/21 实际室内双铅垂线包（144209）验证方案B选线拟合。
 * 点击坐标是离线从图上读的粗端点，仅用于回归；App 中由用户逐帧点。
 */
class PlumbActualPackageTest {
    @Test
    fun `fit actual plumb package frames with rough taps`() {
        val root = File("..").absoluteFile
        val zip = File(root, "field-inbox/cal-cam0-session-20261221-144209.zip")
        if (!zip.isFile) return
        // 每帧两根线：p1 -> p2（完整2048×1536像素的粗端点）
        val allTaps: Map<Int, List<TapPair>> = mapOf(
            0 to listOf(TapPair(Tap(950.0, 120.0), Tap(720.0, 1500.0)), TapPair(Tap(1200.0, 120.0), Tap(1570.0, 1500.0))),
            1 to listOf(TapPair(Tap(800.0, 300.0), Tap(875.0, 1500.0)), TapPair(Tap(1100.0, 200.0), Tap(2000.0, 1130.0))),
            2 to listOf(TapPair(Tap(500.0, 180.0), Tap(930.0, 1500.0)), TapPair(Tap(860.0, 200.0), Tap(2000.0, 1260.0))),
            3 to listOf(TapPair(Tap(680.0, 150.0), Tap(730.0, 1500.0)), TapPair(Tap(1200.0, 120.0), Tap(2000.0, 1400.0))),
            4 to listOf(TapPair(Tap(810.0, 150.0), Tap(400.0, 1400.0)), TapPair(Tap(1270.0, 150.0), Tap(1660.0, 1500.0))),
            5 to listOf(TapPair(Tap(800.0, 250.0), Tap(1110.0, 1500.0)), TapPair(Tap(1200.0, 100.0), Tap(2000.0, 740.0))),
        )
        val results = ArrayList<PlumbCalibrationSolver.FrameResult>()
        BundleReader.open(zip).use { r ->
            val intr0 = r.manifest.intrinsics ?: return@use
            val imu = r.readImu()
            val bias = r.manifest.accelBiasMg?.map { it * 9.80665e-3 }?.toDoubleArray()
                ?: doubleArrayOf(26.3e-3 * 9.80665, -20.0e-3 * 9.80665, 1.4e-3 * 9.80665)
            val metas = r.frameMetas()
            for (idx in 0..5) {
                val meta = metas.firstOrNull { it.index == idx } ?: continue
                val lf = r.loadFrame(idx)
                val intr = intr0.toCameraIntrinsics(lf.width, lf.height)
                val so = r.manifest.camera?.sensorOrientation ?: 90
                val g = FieldAnalyzer.gravityAt(imu, meta, so, extrinsic = null, accelBias = bias, accelMap = r.manifest.accelMap)
                val raw = if (g.valid) com.dsh.starpos.astro.V.unit(g.upCam) else null
                val taps = allTaps[idx] ?: continue
                val fr = PlumbCalibrationSolver.fitFrame(idx, lf.luminance, lf.width, lf.height, intr, raw, taps[0], taps[1])
                results.add(fr)
                println("PLUMB_REAL f%d ok=%s l1=%s l2=%s imuDiff=%.2f note=%s".format(
                    idx, fr.ok, fr.line1?.let { "rms%.2f c%.3f" .format(it.rmsPx, it.contrast) } ?: "null",
                    fr.line2?.let { "rms%.2f c%.3f".format(it.rmsPx, it.contrast) } ?: "null", fr.imuDiffDeg, fr.note))
            }
        }
        val sol = PlumbCalibrationSolver.solve(results, "plumb-144209 manual taps regression")
        if (sol != null) {
            println("PLUMB_REAL solution frames=%d/%d angle=%.3f° rx=%.3f° ry=%.3f° rz=%.3f° rms=%.3f° max=%.3f° safe=%s reasons=%s".format(
                sol.framesUsed, sol.framesTotal, sol.config.angleDeg,
                Math.toDegrees(sol.config.rx), Math.toDegrees(sol.config.ry), Math.toDegrees(sol.config.rz),
                sol.rmsDeg, sol.maxDeg, sol.safe, sol.reasons.joinToString("; ")))
            val current = ExtrinsicConfig.load(File(root, "config/extrinsic.json"))
            if (current != null) println("PLUMB_REAL current config angle=%.3f° relDiff=%.3f°".format(
                current.angleDeg, sol.config.relativeRotationDeg(current)))
            // 回归产物只写 build 目录，不覆盖 docs 中与手机 active profile 对应的候选/生产配置。
            val outDir = File(root, "app/build/diagnostics-test").apply { mkdirs() }
            File(outDir, "plumb-144209-candidate.json").writeText(sol.config.toJson())
        }
    }
}
