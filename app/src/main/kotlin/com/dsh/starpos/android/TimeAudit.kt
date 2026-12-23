// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.android

import android.content.Context
import android.provider.Settings
import java.io.File

/** 启动周期标识：延迟对时只能用同一 boot_id 的单调时钟回推。 */
object TimeAudit {
    private const val PREFS = "starpos_time_audit"
    private const val PREFIX_PACKAGES = "packages."
    private const val PREFIX_INDEXED = "indexed."

    fun currentBootId(context: Context): String {
        runCatching {
            val f = File("/proc/sys/kernel/random/boot_id")
            if (f.isFile) {
                val s = f.readText().trim()
                if (s.isNotEmpty()) return "bootid:$s"
            }
        }
        runCatching {
            val n = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            if (n >= 0) return "bootcount:$n"
        }
        return "unknown"
    }

    /** 采集完成后登记 zip 文件名，供回网延迟对时快速定位，避免每次扫描全部历史包。 */
    fun recordPackage(context: Context, zipName: String, bootId: String = currentBootId(context)) {
        if (bootId.isBlank() || bootId == "unknown") return
        runCatching {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val key = PREFIX_PACKAGES + bootId
            val set = (prefs.getStringSet(key, emptySet()) ?: emptySet()).toMutableSet()
            set.add(zipName)
            prefs.edit()
                .putStringSet(key, set)
                .putBoolean(PREFIX_INDEXED + bootId, true)
                .apply()
        }
    }

    fun hasIndex(context: Context, bootId: String = currentBootId(context)): Boolean =
        if (bootId.isBlank() || bootId == "unknown") false else runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(PREFIX_INDEXED + bootId, false)
        }.getOrDefault(false)

    fun packagesForBoot(context: Context, bootId: String = currentBootId(context)): Set<String> =
        if (bootId.isBlank() || bootId == "unknown") emptySet() else runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getStringSet(PREFIX_PACKAGES + bootId, emptySet())?.toSet() ?: emptySet()
        }.getOrDefault(emptySet())
}
