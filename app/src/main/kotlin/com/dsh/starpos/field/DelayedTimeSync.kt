// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.field

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 飞机模式/无网采集后的“延迟对时”。
 *
 * 采集时只保存墙钟与 REALTIME 单调锚点；回网后，同一启动周期（boot_id 相同）的
 * NTP 真 UTC 可沿 elapsedRealtime 回推到每一帧。原始像素/IMU/GNSS 不改，
 * 只更新 session.json 中的帧 UTC 和 time_audit。
 *
 * 重启后 boot_id 不同：明确拒绝自动回推，避免把不可靠墙钟当真。
 */
object DelayedTimeSync {
    const val DRIFT_PPM = 30.0

    data class FileResult(
        val file: File,
        val applied: Boolean,
        val message: String,
        val frames: Int = 0,
    )

    data class Summary(
        val scanned: Int,
        val updated: Int,
        val skipped: Int,
        val failed: Int,
        val details: List<String>,
    ) {
        val text: String
            get() = "扫描 $scanned 个包：更新 $updated，跳过 $skipped，失败 $failed" +
                if (details.isEmpty()) "" else "\n" + details.take(6).joinToString("\n")
    }

    data class FrameTime(val startMs: Long, val midMs: Long, val uncertaintyMs: Double)

    data class TimeStatus(
        val bootId: String,
        val captureQuality: String,
        val delayedApplied: Boolean,
        val frameSources: List<String>,
        val oldPackage: Boolean,
        val sameBoot: Boolean,
        val canDelay: Boolean,
    )

    /** 纯计算：NTP 时刻（syncElapsedNs / syncUtcMs）与帧曝光开始单调时间戳。 */
    fun frameTime(
        sensorTimestampNs: Long,
        exposureNs: Long,
        syncElapsedNs: Long,
        syncUtcMs: Long,
        baseUncertaintyMs: Double,
    ): FrameTime {
        val elapsedMs = (syncElapsedNs - sensorTimestampNs).coerceAtLeast(0L) / 1_000_000.0
        val start = syncUtcMs - elapsedMs.toLong()
        val mid = start + exposureNs / 2_000_000L
        // 30 ppm 晶振漂移不确定度 + NTP 基础不确定度；只做保守估计，不冒充精确。
        val uncertainty = baseUncertaintyMs + elapsedMs * DRIFT_PPM * 1e-6
        return FrameTime(start, mid, uncertainty)
    }

    /** 结果页/设置页的轻量时间检查：只读 session.json，不读帧/IMU/GNSS 大文件。 */
    fun inspect(file: File, currentBootId: String? = null): TimeStatus {
        val root = readManifestMap(file) ?: return TimeStatus("", "", false, emptyList(), true, false, false)
        val capture = root["capture"].asMap()
        val audit = root["time_audit"].asMap()
        val boot = (audit["capture_boot_id"] ?: capture["boot_id"])?.toString().orEmpty()
        val quality = (audit["capture_time_quality"] ?: capture["time_quality"])?.toString().orEmpty()
        val delayed = audit["delayed_applied"] == true
        val sources = (root["frames"] as? List<*>)?.mapNotNull { f ->
            f.asMap()["time_source"]?.toString()?.takeIf { it.isNotBlank() }
        }?.distinct().orEmpty()
        val old = boot.isBlank() || boot == "unknown"
        val sameBoot = if (old || currentBootId.isNullOrBlank()) !old else boot == currentBootId
        val verified = quality == "verified_ntp"
        return TimeStatus(
            bootId = boot,
            captureQuality = quality,
            delayedApplied = delayed,
            frameSources = sources,
            oldPackage = old,
            sameBoot = sameBoot,
            canDelay = !old && sameBoot && !delayed && !verified,
        )
    }

    /**
     * 对单个 zip 应用延迟对时。要求 capture_boot_id == syncBootId。
     */
    fun applyToFile(
        file: File,
        captureBootId: String,
        syncBootId: String,
        syncElapsedNs: Long,
        syncUtcMs: Long,
        syncOffsetMs: Long,
        baseUncertaintyMs: Double,
        ntpRttMs: Long,
        nowUtcMs: Long,
        alreadyAppliedSkip: Boolean = true,
    ): FileResult {
        if (!file.isFile || !file.name.endsWith(".zip", ignoreCase = true)) {
            return FileResult(file, false, "不是 zip 包")
        }
        val root: Map<String, Any?>
        try {
            ZipFile(file).use { zf ->
                val e = zf.getEntry(SessionManifest.FILE) ?: return FileResult(file, false, "zip 缺少 session.json")
                val text = zf.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) }
                root = JsonText.parse(text).asMap()
            }
        } catch (e: Exception) {
            return FileResult(file, false, "读取失败：${e.message ?: e.javaClass.simpleName}")
        }
        val capture = root["capture"].asMap()
        val audit = root["time_audit"].asMap()
        val capBoot = capture["boot_id"]?.toString().orEmpty()
        if (capBoot.isBlank() || capBoot == "unknown") {
            return FileResult(file, false, "旧包/无 boot_id，无法验证单调时钟连续性")
        }
        if (syncBootId.isBlank() || capBoot != syncBootId) {
            return FileResult(file, false, "重启过（采集 ${capBoot.take(20)}… ≠ 当前 ${syncBootId.take(20)}…），拒绝自动回推")
        }
        if (audit["delayed_applied"] == true && alreadyAppliedSkip) {
            return FileResult(file, false, "已经延迟对时过")
        }
        if (audit["capture_time_quality"]?.toString() == "verified_ntp" && alreadyAppliedSkip) {
            return FileResult(file, false, "采集时已是核实 NTP，无需延迟对时")
        }
        val rawFrames = root["frames"] as? List<*> ?: return FileResult(file, false, "manifest 无 frames")
        val newFrames = ArrayList<Map<String, Any?>>(rawFrames.size)
        var updated = 0
        for (item in rawFrames) {
            val f = LinkedHashMap(item.asMap())
            val sensor = (f["sensor_timestamp_ns"] as? Number)?.toLong() ?: 0L
            val exposure = (f["exposure_ns"] as? Number)?.toLong() ?: 0L
            if (sensor <= 0L || exposure <= 0L) {
                newFrames.add(f)
                continue
            }
            val ft = frameTime(sensor, exposure, syncElapsedNs, syncUtcMs, baseUncertaintyMs)
            f["utc_exposure_start_ms"] = ft.startMs
            f["utc_exposure_mid_ms"] = ft.midMs
            f["utc_offset_ms"] = syncOffsetMs
            f["utc_uncertainty_ms"] = ft.uncertaintyMs
            f["time_source"] = "delayed"
            newFrames.add(f)
            updated++
        }
        if (updated == 0) return FileResult(file, false, "没有有效帧时间")
        val newAudit = LinkedHashMap<String, Any?>()
        for ((k, v) in audit) newAudit[k] = v
        newAudit["delayed_applied"] = true
        newAudit["post_sync"] = linkedMapOf(
            "boot_id" to syncBootId,
            "sync_elapsed_ns" to syncElapsedNs,
            "sync_utc_ms" to syncUtcMs,
            "ntp_offset_ms" to syncOffsetMs,
            "ntp_rtt_ms" to ntpRttMs,
            "uncertainty_base_ms" to baseUncertaintyMs,
            "drift_ppm_bound" to DRIFT_PPM,
            "applied_at_utc_ms" to nowUtcMs,
        )
        val newRoot = LinkedHashMap<String, Any?>()
        for ((k, v) in root) newRoot[k] = v
        newRoot["frames"] = newFrames
        newRoot["time_audit"] = newAudit
        val json = JsonText.write(newRoot)
        val tmp = File(file.parentFile, file.name + ".delayed.tmp")
        val bak = File(file.parentFile, file.name + ".time.bak")
        try {
            ZipInputStream(file.inputStream().buffered()).use { zin ->
                ZipOutputStream(FileOutputStream(tmp).buffered()).use { zout ->
                    while (true) {
                        val e = zin.nextEntry ?: break
                        zout.putNextEntry(ZipEntry(e.name))
                        if (e.name == SessionManifest.FILE) {
                            zout.write(json.toByteArray(Charsets.UTF_8))
                        } else {
                            zin.copyTo(zout)
                        }
                        zout.closeEntry()
                        zin.closeEntry()
                    }
                }
            }
            if (bak.exists()) bak.delete()
            file.copyTo(bak, overwrite = true)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            return FileResult(file, true, "已延迟对时 $updated 帧（boot_id 一致）", updated)
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            return FileResult(file, false, "写入失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun applyToRecent(
        sessionsDir: File,
        syncBootId: String,
        syncElapsedNs: Long,
        syncUtcMs: Long,
        syncOffsetMs: Long,
        baseUncertaintyMs: Double,
        ntpRttMs: Long,
        nowUtcMs: Long,
        candidateNames: Set<String>? = null,
    ): Summary {
        val all = sessionsDir.listFiles { f -> f.isFile && f.name.endsWith(".zip", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
        // candidateNames != null：只检查本次启动周期内采集并登记过的包；null 才回退全量扫描（旧版本/无索引）。
        val zips = if (candidateNames == null) all else all.filter { it.name in candidateNames }
        var updated = 0
        var skipped = 0
        var failed = 0
        val details = ArrayList<String>()
        for (zip in zips) {
            // 先快速读取 capture.boot_id；旧包直接跳过。
            val capBoot = runCatching {
                ZipFile(zip).use { zf ->
                    val e = zf.getEntry(SessionManifest.FILE) ?: return@use ""
                    val text = zf.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) }
                    JsonText.parse(text).asMap().sub("capture")["boot_id"]?.toString().orEmpty()
                }
            }.getOrNull().orEmpty()
            if (capBoot.isBlank()) { skipped++; continue }
            val r = applyToFile(
                zip, capBoot, syncBootId, syncElapsedNs, syncUtcMs, syncOffsetMs,
                baseUncertaintyMs, ntpRttMs, nowUtcMs,
            )
            if (r.applied) updated++ else if (r.message.contains("失败") || r.message.contains("拒绝")) failed++ else skipped++
            if (r.message.isNotBlank() && !r.message.contains("无需") && !r.message.contains("已经")) {
                details.add(zip.name.removeSuffix(".zip") + "：" + r.message)
            }
        }
        return Summary(zips.size, updated, skipped, failed, details)
    }

    private fun readManifestMap(file: File): Map<String, Any?>? {
        if (!file.isFile || !file.name.endsWith(".zip", ignoreCase = true)) return null
        return runCatching {
            ZipFile(file).use { zf ->
                val e = zf.getEntry(SessionManifest.FILE) ?: return@use null
                val text = zf.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) }
                JsonText.parse(text).asMap()
            }
        }.getOrNull()
    }
}
