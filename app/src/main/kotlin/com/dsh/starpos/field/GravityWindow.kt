// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.field

import com.dsh.starpos.astro.DeviceFrame
import com.dsh.starpos.astro.GravityEstimate
import com.dsh.starpos.astro.GravityEstimator
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 曝光中点窗口重力估计 + 陀螺姿态补偿（P1，候选默认路径）：
 *  - 窗口中心 = SensorTimestamp(曝光开始) + exposureNs/2；
 *  - 每帧加速度计样本按其时间到窗口中心的陀螺积分旋转向量转到中心姿态，再平均；
 *  - 若中点附近样本不足，返回 null，由调用方回退旧的“曝光开始窗口/不补偿”。
 * 不修改 bias/map 约定：先扣 bias，再乘 accelMap。
 */
object GravityWindow {
    private const val WINDOW_NS = 750_000_000L

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0]*b[0] + a[1]*b[1] + a[2]*b[2]
    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[1]*b[2] - a[2]*b[1], a[2]*b[0] - a[0]*b[2], a[0]*b[1] - a[1]*b[0],
    )
    private fun rotate(v: DoubleArray, rv: DoubleArray): DoubleArray {
        val th = sqrt(dot(rv, rv))
        if (th < 1e-10) return v
        val k = doubleArrayOf(rv[0]/th, rv[1]/th, rv[2]/th)
        val c = kotlin.math.cos(th); val s = kotlin.math.sin(th)
        val kv = cross(k, v); val kd = dot(k, v) * (1 - c)
        return doubleArrayOf(
            v[0]*c + kv[0]*s + k[0]*kd,
            v[1]*c + kv[1]*s + k[1]*kd,
            v[2]*c + kv[2]*s + k[2]*kd,
        )
    }

    /** 返回补偿后的 GravityEstimate（尚未乘 extrinsic）；数据不足时 null。 */
    fun estimate(
        imu: List<ImuRow>,
        meta: FrameMeta,
        sensorOrientation: Int,
        accelBias: DoubleArray?,
        accelMap: DoubleArray?,
        anchorNs: Long = 0L,
    ): GravityEstimate? {
        val startAnchor = if (meta.sensorTimestampNs > 0L) meta.sensorTimestampNs else meta.elapsedRealtimeNs
        val mid = startAnchor + meta.exposureNs / 2
        val center = if (anchorNs > 0L) anchorNs else mid
        val near = imu.filter { abs(it.tNs - center) <= WINDOW_NS }.sortedBy { it.tNs }
        if (near.size < 5) return null
        // 找离窗口中心最近的样本
        var mi = 0
        for (i in near.indices) if (abs(near[i].tNs - center) < abs(near[mi].tNs - center)) mi = i
        val rv = Array(near.size) { DoubleArray(3) }
        for (i in mi - 1 downTo 0) {
            val dt = (near[i].tNs - near[i + 1].tNs) * 1e-9
            val gx = 0.5 * (near[i].gx + near[i + 1].gx)
            val gy = 0.5 * (near[i].gy + near[i + 1].gy)
            val gz = 0.5 * (near[i].gz + near[i + 1].gz)
            // d[i] = ∫_{t_i}^{t_m} ω dt = d[i+1] - ω_avg*(t_i - t_{i+1})
            // 注意 t_i - t_{i+1} 为负；这样才是向前的正积分。
            rv[i] = doubleArrayOf(
                rv[i + 1][0] - gx * dt,
                rv[i + 1][1] - gy * dt,
                rv[i + 1][2] - gz * dt,
            )
        }
        for (i in mi + 1 until near.size) {
            val dt = (near[i].tNs - near[i - 1].tNs) * 1e-9
            val gx = 0.5 * (near[i].gx + near[i - 1].gx)
            val gy = 0.5 * (near[i].gy + near[i - 1].gy)
            val gz = 0.5 * (near[i].gz + near[i - 1].gz)
            rv[i] = doubleArrayOf(
                rv[i - 1][0] - gx * dt,
                rv[i - 1][1] - gy * dt,
                rv[i - 1][2] - gz * dt,
            )
        }
        val accel = near.mapIndexed { i, row ->
            var x = row.ax; var y = row.ay; var z = row.az
            if (accelBias != null) { x -= accelBias[0]; y -= accelBias[1]; z -= accelBias[2] }
            if (accelMap != null) {
                val nx = accelMap[0]*x + accelMap[1]*y + accelMap[2]*z
                val ny = accelMap[3]*x + accelMap[4]*y + accelMap[5]*z
                val nz = accelMap[6]*x + accelMap[7]*y + accelMap[8]*z
                x = nx; y = ny; z = nz
            }
            // rv 是 body(t_i)→body(center) 的陀螺积分；测量向量需反向旋转到中心姿态
            rotate(doubleArrayOf(x, y, z), doubleArrayOf(-rv[i][0], -rv[i][1], -rv[i][2]))
        }
        val gyroMag = near.map { sqrt(it.gx*it.gx + it.gy*it.gy + it.gz*it.gz) }
        return GravityEstimator.estimate(accel, gyroMag, DeviceFrame.deviceToCameraRear(sensorOrientation))
    }
}
