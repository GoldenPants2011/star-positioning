// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.dsh.starpos.core.GnssTimeTrustGate
import com.dsh.starpos.field.GnssRow
import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArrayList

/**
 * GNSS 记录（需求：GNSS 仅作真值校验，不参与融合）。
 *
 * 2026-11-15 重写要点：
 *  - 权限同时接受 FINE / COARSE（Android 12+ 只申请 FINE 会被系统忽略）；
 *  - **实时定位与"最后已知位置"严格分开**：只有本次会话的实时定位才能当真值，
 *    最后已知位置单独保存、只作参考，绝不写进 gnss.csv / gnss_truth；
 *  - 用 `elapsedRealtime` 计算定位新鲜度（墙钟可能不准）；
 *  - 记录卫星数与定位级别，供预检与采集包诊断。
 */
class GnssRecorder(private val context: Context) {

    /** GNSS 时间样本：UTC 与对应单调时钟，用于跨时延外推当前真实 UTC。 */
    data class TimeSample(
        val utcMs: Long,
        val elapsedRealtimeMs: Long,
        val ageSec: Double,
        val satellitesUsed: Int,
        val accuracyM: Double,
    )

    data class TimeTrust(
        val trusted: Boolean,
        val reason: String,
        val sample: TimeSample? = null,
    )

    enum class Permission { FINE, COARSE, NONE }

    /** 使用时的 GNSS 完整性判断；只做提示，不直接改变定位算法。 */
    data class Integrity(
        val level: String,
        val label: String,
        val detail: String,
        val satellitesUsed: Int,
        val satellitesVisible: Int,
        val meanCn0DbHz: Double,
        val fixAgeSec: Double,
        val accuracyM: Double,
        val jumpM: Double,
    ) {
        val isHealthy: Boolean get() = level == "OK"
        val isSuspect: Boolean get() = level == "JAMMING_SUSPECT" || level == "SPOOFING_SUSPECT"
    }

    private class Fix(val row: GnssRow, val elapsedMs: Long)

    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val liveFixes = CopyOnWriteArrayList<Fix>()
    @Volatile private var listening = false

    /** 系统"最后已知位置"，仅作参考，永远不参与解算/真值。 */
    @Volatile var lastKnown: GnssRow? = null
        private set

    @Volatile var satellitesUsed: Int = 0
        private set
    @Volatile var satellitesVisible: Int = 0
        private set
    @Volatile private var lastFixElapsedMs: Long = -1L
    @Volatile private var lastJumpM: Double = 0.0
    @Volatile private var lastJumpElapsedMs: Long = -1L
    @Volatile private var meanCn0DbHz: Double = 0.0
    private val cn0History = ArrayDeque<Double>()
    private val cn0Lock = Any()

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (liveFixes.size > 5000) return
            val now = SystemClock.elapsedRealtime()
            val row = toRow(location)
            // 欺骗/跳变：同一 GPS 连续点的速度远超合理值（静止使用时应接近 0）。
            if (row.provider.startsWith("gps")) {
                val prev = liveFixes.lastOrNull { it.row.provider.startsWith("gps") }
                if (prev != null) {
                    val dt = (now - prev.elapsedMs) / 1000.0
                    if (dt in 0.2..30.0) {
                        val distM = haversineM(prev.row.lat, prev.row.lon, row.lat, row.lon)
                        if (distM > maxOf(30.0, dt * 50.0)) {
                            lastJumpM = distM
                            lastJumpElapsedMs = now
                        }
                    }
                }
            }
            liveFixes.add(Fix(row, now))
            lastFixElapsedMs = now
        }

        @Deprecated("兼容旧 API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    private val statusCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            satellitesVisible = status.satelliteCount
            var used = 0
            var cn0Sum = 0.0
            var cn0N = 0
            for (i in 0 until status.satelliteCount) {
                if (!status.usedInFix(i)) continue
                used++
                val cn0 = status.getCn0DbHz(i)
                if (cn0.isFinite() && cn0 > 0f) {
                    cn0Sum += cn0
                    cn0N++
                }
            }
            satellitesUsed = used
            val mean = if (cn0N > 0) cn0Sum / cn0N else 0.0
            meanCn0DbHz = mean
            if (mean > 0) {
                synchronized(cn0Lock) {
                    cn0History.addLast(mean)
                    while (cn0History.size > 30) cn0History.removeFirst()
                }
            }
        }
    }

    val permission: Permission
        get() = when {
            granted(Manifest.permission.ACCESS_FINE_LOCATION) -> Permission.FINE
            granted(Manifest.permission.ACCESS_COARSE_LOCATION) -> Permission.COARSE
            else -> Permission.NONE
        }

    val permissionLabel: String
        get() = when (permission) {
            Permission.FINE -> "精确"
            Permission.COARSE -> "大致（精度受限）"
            Permission.NONE -> "未授予"
        }

    val providerEnabled: Boolean
        get() = manager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true

    val hasRecentFix: Boolean
        get() = lastFixElapsedMs >= 0 && SystemClock.elapsedRealtime() - lastFixElapsedMs < 120_000L

    val liveFixCount: Int get() = liveFixes.size

    /** 距离最近一次实时定位的秒数；没有定位返回 -1。 */
    fun secondsSinceLastFix(): Double {
        if (lastFixElapsedMs < 0) return -1.0
        return (SystemClock.elapsedRealtime() - lastFixElapsedMs) / 1000.0
    }

    fun start(): Boolean {
        val m = manager ?: return false
        if (permission == Permission.NONE) return false
        if (listening) return true
        listening = true
        val gpsOk = runCatching {
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener)
            true
        }.getOrDefault(false)
        runCatching { m.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5_000L, 0f, listener) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { m.registerGnssStatusCallback(statusCallback, null) }
        }
        if (!gpsOk) {
            // GPS provider 不可用时至少保留网络定位，但要在 status 里体现
            listening = true
        }
        return true
    }

    fun stop() {
        if (!listening) return
        listening = false
        runCatching { manager?.removeUpdates(listener) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { manager?.unregisterGnssStatusCallback(statusCallback) }
        }
    }

    /** 清空本次会话的实时定位（每次采集开始时调用，保证真值只来自本次）。 */
    fun clearLive() {
        liveFixes.clear()
        lastFixElapsedMs = -1L
    }

    /** 只读最后已知位置（不写入实时列表）。 */
    fun probeLastKnown() {
        val m = manager ?: return
        if (permission == Permission.NONE) return
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            runCatching {
                m.getLastKnownLocation(provider)?.let { loc ->
                    val row = toRow(loc).copy(provider = "${loc.provider}:last-known")
                    if (lastKnown == null || row.utcMillis > lastKnown!!.utcMillis) lastKnown = row
                }
            }
        }
    }

    /** 基于卫星数、C/N0、定位新鲜度、位置跳变的 GNSS 完整性判断。 */
    fun integrity(): Integrity {
        val now = SystemClock.elapsedRealtime()
        val used = satellitesUsed
        val visible = satellitesVisible
        val age = if (lastFixElapsedMs < 0) -1.0 else (now - lastFixElapsedMs) / 1000.0
        val best = bestLive(15_000L)
        val accuracy = best?.accuracyM ?: -1.0
        val gpsOnly = best?.provider?.startsWith("gps") == true
        val recentJump = lastJumpElapsedMs > 0 && now - lastJumpElapsedMs < 30_000L
        val jump = if (recentJump) lastJumpM else 0.0
        val cn0Drop = synchronized(cn0Lock) {
            if (cn0History.size < 5 || meanCn0DbHz <= 0.0) 0.0
            else {
                val sorted = cn0History.toList().sorted()
                val med = sorted[sorted.size / 2]
                (med - meanCn0DbHz).coerceAtLeast(0.0)
            }
        }
        fun result(level: String, label: String, detail: String) = Integrity(
            level, label, detail, used, visible, meanCn0DbHz, age, accuracy, jump,
        )
        when {
            permission == Permission.NONE ->
                return result("DENIED", "GNSS 被拒止", "未授予定位权限")
            !providerEnabled ->
                return result("DENIED", "GNSS 被关闭", "系统 GPS 开关关闭")
            age < 0.0 || age > 15.0 -> {
                val why = when {
                    visible <= 0 -> "看不到卫星（遮挡/室内/天线异常）"
                    used <= 0 -> "有卫星但未参与定位（可见 $visible 颗）"
                    else -> "有 $used 颗在用卫星但已 %.0f s 无定位".format(age)
                }
                return if (visible > 0 || used > 0) {
                    result("JAMMING_SUSPECT", "疑似 GNSS 干扰/拒止", why)
                } else {
                    result("NO_FIX", "无 GNSS 定位", why)
                }
            }
            !gpsOnly ->
                return result("NETWORK_ONLY", "仅网络定位", "不是 GPS/GNSS 真实定位，不能当真值")
            recentJump ->
                return result("SPOOFING_SUSPECT", "疑似 GNSS 欺骗/跳变", "位置在短时间内跳变 %.0f m".format(jump))
            used in 1..3 ->
                return result("WEAK", "GNSS 信号弱", "仅 $used 颗卫星参与定位，精度 ±%.0f m".format(accuracy))
            accuracy > 50.0 ->
                return result("WEAK", "GNSS 精度差", "±%.0f m，卫星 $used 颗".format(accuracy))
            meanCn0DbHz in 0.1..19.9 ->
                return result("JAMMING_SUSPECT", "疑似 GNSS 干扰", "C/N0 均值仅 %.1f dB-Hz（$used 颗）".format(meanCn0DbHz))
            cn0Drop > 8.0 ->
                return result("JAMMING_SUSPECT", "疑似 GNSS 干扰", "C/N0 比近期中位低 %.1f dB（当前 %.1f dB-Hz）".format(cn0Drop, meanCn0DbHz))
            else -> return result(
                "OK", "GNSS 正常",
                "GPS · %d 颗 · C/N0 %.1f dB-Hz · ±%.0f m · %.1f s 前".format(
                    used, meanCn0DbHz, accuracy, age,
                ),
            )
        }
    }

    /** 本次会话的实时定位（按新鲜度/来源/精度挑最好的一条），没有则 null。 */
    fun bestLive(maxAgeMs: Long = 180_000L): GnssRow? {
        val now = SystemClock.elapsedRealtime()
        val candidates = liveFixes.filter { now - it.elapsedMs <= maxAgeMs && it.row.accuracyM >= 0.0 }
        if (candidates.isEmpty()) return null
        return candidates.sortedWith(
            compareByDescending<Fix> { it.row.provider.startsWith("gps") }
                .thenBy { it.row.accuracyM },
        ).first().row
    }

    /**
     * 0.9.139：GNSS 时间可信安全闸 + 采样。
     * 只使用实时 GPS provider 的定位（网络定位、lastKnown、过期定位一律拒绝）；
     * 同时检查系统GPS开关、权限、新鲜度、精度、卫星数与 GNSS 完整性 level=="OK"。
     */
    fun trustedTimeSample(maxAgeMs: Long = GnssTimeTrustGate.DEFAULT_MAX_AGE_MS): TimeTrust {
        val nowElapsed = SystemClock.elapsedRealtime()
        val gps = liveFixes.lastOrNull { it.row.provider.startsWith("gps") }
        val ageMs = if (gps != null) nowElapsed - gps.elapsedMs else Long.MAX_VALUE
        val integ = integrity()
        val gate = GnssTimeTrustGate.evaluate(
            permissionGranted = permission != Permission.NONE,
            gpsSwitchEnabled = providerEnabled,
            provider = gps?.row?.provider,
            ageMs = ageMs,
            accuracyM = gps?.row?.accuracyM ?: Double.NaN,
            satellitesUsed = satellitesUsed,
            integrityLevel = integ.level,
            utcMs = gps?.row?.utcMillis ?: 0L,
            maxAgeMs = maxAgeMs,
        )
        if (!gate.trusted || gps == null) return TimeTrust(false, gate.reason)
        return TimeTrust(
            trusted = true,
            reason = "可信",
            sample = TimeSample(
                utcMs = gps.row.utcMillis,
                elapsedRealtimeMs = gps.elapsedMs,
                ageSec = ageMs / 1000.0,
                satellitesUsed = satellitesUsed,
                accuracyM = gps.row.accuracyM,
            ),
        )
    }

    /** 实时定位（只含本次会话），用于写 gnss.csv。 */
    fun rows(): List<GnssRow> = liveFixes.map { it.row }

    private fun haversineM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_008.8
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
            kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
            kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
        return r * 2 * kotlin.math.asin(kotlin.math.sqrt(a).coerceAtMost(1.0))
    }

    private fun toRow(location: Location): GnssRow = GnssRow(
        utcMillis = location.time,
        lat = location.latitude,
        lon = location.longitude,
        altM = if (location.hasAltitude()) location.altitude else 0.0,
        accuracyM = if (location.hasAccuracy()) location.accuracy.toDouble() else -1.0,
        provider = location.provider ?: "unknown",
    )

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
