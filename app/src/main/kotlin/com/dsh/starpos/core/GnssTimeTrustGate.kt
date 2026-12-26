// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.core

/**
 * GNSS 时间可信安全闸（0.9.139）。纯逻辑，便于单测。
 *
 * 只有同时满足以下条件才允许用 GNSS UTC 自动/键控对时：
 *  - 已授予定位权限；
 *  - 系统 GPS 开关开启；
 *  - 有实时 GPS 定位（provider 以 gps 开头，网络定位/最后已知位置不算）；
 *  - 定位新鲜（0 ≤ ageMs ≤ maxAgeMs）；
 *  - 精度可接受（0 ≤ accuracyM ≤ maxAccuracyM）；
 *  - 参与定位卫星数 ≥ minSatellites；
 *  - GNSS 完整性 level == "OK"（非弱信号/干扰/欺骗跳变/仅网络/无定位/拒止）；
 *  - UTC 时间有效（≥ 2020-01-01）。
 * 任一不满足返回 trusted=false 及原因；绝不把网络定位或旧/可疑定位当作可信 UTC。
 */
object GnssTimeTrustGate {
    const val MIN_VALID_UTC_MS = 1_577_836_800_000L // 2020-01-01T00:00:00Z
    const val DEFAULT_MAX_AGE_MS = 15_000L
    const val DEFAULT_MIN_SATELLITES = 4
    const val DEFAULT_MAX_ACCURACY_M = 50.0

    data class Result(val trusted: Boolean, val reason: String)

    fun evaluate(
        permissionGranted: Boolean,
        gpsSwitchEnabled: Boolean,
        provider: String?,
        ageMs: Long,
        accuracyM: Double,
        satellitesUsed: Int,
        integrityLevel: String,
        utcMs: Long,
        maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
        minSatellites: Int = DEFAULT_MIN_SATELLITES,
        maxAccuracyM: Double = DEFAULT_MAX_ACCURACY_M,
    ): Result {
        if (!permissionGranted) return Result(false, "定位权限未授予")
        if (!gpsSwitchEnabled) return Result(false, "系统GPS已关闭")
        if (provider.isNullOrBlank() || !provider.startsWith("gps") || provider.contains("last-known", ignoreCase = true)) {
            return Result(false, "没有GPS实时定位（网络定位/旧位置不算）")
        }
        if (ageMs < 0L || ageMs > maxAgeMs) {
            return Result(false, "GPS定位不新鲜（%.1f s > %.0f s）".format(ageMs / 1000.0, maxAgeMs / 1000.0))
        }
        if (integrityLevel != "OK") return Result(false, "GNSS完整性未通过：$integrityLevel")
        if (satellitesUsed < minSatellites) return Result(false, "参与定位卫星不足（$satellitesUsed < $minSatellites）")
        if (!accuracyM.isFinite() || accuracyM < 0.0 || accuracyM > maxAccuracyM) {
            return Result(false, "GPS精度不满足（±%.1f m > ±%.0f m）".format(accuracyM, maxAccuracyM))
        }
        if (utcMs < MIN_VALID_UTC_MS) return Result(false, "GPS UTC时间无效")
        return Result(true, "可信")
    }
}
