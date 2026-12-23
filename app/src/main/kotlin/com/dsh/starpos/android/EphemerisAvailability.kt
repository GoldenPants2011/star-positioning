// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.android

import android.content.Context
import com.dsh.starpos.astro.ephemeris.JplEphemeris
import com.dsh.starpos.astro.ephemeris.KernelInstaller
import java.io.File

/**
 * DE440s 随 APK 内置：启动时自动就绪，不再有 legacy/de440s 用户开关。
 *
 * 流程：优先复用已校验的外部/内部 kernel → 否则从 assets 原子复制并校验 SHA-256 →
 * `JplEphemeris.install`。全部失败时卸载 reader，计算层自动回退到旧模型，并在首页显示原因。
 */
object EphemerisAvailability {
    const val KERNEL_FILE = KernelInstaller.KERNEL_FILE
    const val KERNEL_BYTES = KernelInstaller.KERNEL_BYTES
    const val KERNEL_SHA256 = KernelInstaller.KERNEL_SHA256

    @Volatile var source: String? = null
        private set
    @Volatile var lastError: String? = null
        private set

    private fun internalFile(context: Context): File = File(context.filesDir, KERNEL_FILE)
    private fun externalFile(context: Context): File? =
        context.getExternalFilesDir(null)?.let { File(it, KERNEL_FILE) }

    /**
     * 每次进程启动调用一次（MainActivity.onCreate），同步完成安装，保证首屏与后续计算一致。
     * 首页只展示状态，不提供切换。重复调用时若 reader 已就绪直接返回。
     */
    @Synchronized
    fun ensureInstalled(context: Context): Boolean {
        if (JplEphemeris.isInstalled()) return true
        val internal = internalFile(context)
        val external = externalFile(context)
        var failure: String? = null
        for ((label, file) in listOf("外部已有 kernel" to external, "应用目录已有 kernel" to internal)) {
            if (!KernelInstaller.isValid(file)) continue
            if (JplEphemeris.install(file!!)) {
                source = "$label（SHA-256 校验通过）"
                lastError = null
                DiagLog.i("Ephemeris", "DE440s ready source=$source file=${file.absolutePath} bytes=${file.length()}")
                return true
            }
            failure = "$label 解析失败"
        }
        try {
            val installed = KernelInstaller.installFrom(context.assets.open(KERNEL_FILE), internal)
            if (JplEphemeris.install(installed)) {
                source = "APK 内置资源（已复制并校验 SHA-256）"
                lastError = null
                DiagLog.i("Ephemeris", "DE440s ready source=$source file=${installed.absolutePath} bytes=${installed.length()}")
                return true
            }
            failure = "APK 内置 kernel 解析失败"
        } catch (t: Throwable) {
            failure = "APK 内置 kernel 安装失败：${t.message ?: t.javaClass.simpleName}"
        }
        JplEphemeris.uninstall()
        source = null
        lastError = failure ?: "DE440s 不可用"
        DiagLog.w("Ephemeris", "DE440s unavailable, fallback to legacy: $lastError")
        return false
    }

    fun statusText(context: Context): String =
        if (JplEphemeris.isInstalled()) {
            "DE440s 自动启用 · ${source ?: "已加载"} · 32.7 MB"
        } else {
            "旧星历回退 · ${lastError ?: "DE440s 未初始化"}"
        }

    /** 仅用于诊断/测试：有效 kernel 文件位置（不安装）。 */
    fun validKernelFile(context: Context): File? =
        listOfNotNull(externalFile(context), internalFile(context)).firstOrNull { KernelInstaller.isValid(it) }
}
