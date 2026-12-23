// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.android

import android.content.Context
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 轻量诊断日志（现场排查"卡帧/闪退/采集中断"用）。
 *
 * 设计目标：
 * - **不依赖 adb**：写进 App 私有目录 `files/logs/diag.log`，现场可通过"分享日志"导出；
 * - 同时镜像到 logcat（tag=dsh-diag），有 USB 时直接 `adb logcat -s dsh-diag`；
 * - 内存保留最近 [MAX_MEMORY_LINES] 行，界面可查看；落盘按体积滚动（超过 1.5 MB 转 `diag.prev.log`）；
 * - 每次采集打出的 zip 里自动附带 `diag.log`（最后 1500 行），带回即可分析；
 * - 每条日志立即 flush（0.9.133 起）：之前每 20 条才刷盘、且生命周期不 flush，短会话/崩溃会丢最近日志。
 */
object DiagLog {
    private const val MAX_MEMORY_LINES = 3000
    private const val MAX_FILE_BYTES = 1_500_000L
    private const val LOG_TAG = "dsh-diag"

    private val ring = ArrayDeque<String>(MAX_MEMORY_LINES)
    private val lock = Any()
    private var file: File? = null
    private var writer: BufferedWriter? = null
    private val startNs = System.nanoTime()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** App 启动时调用一次（MainActivity.onCreate）。 */
    fun init(context: Context) {
        synchronized(lock) {
            if (writer != null) return
            val dir = File(context.filesDir, "logs").apply { mkdirs() }
            val f = File(dir, "diag.log")
            if (f.exists() && f.length() > MAX_FILE_BYTES) {
                runCatching { f.renameTo(File(dir, "diag.prev.log")) }
            }
            file = f
            writer = runCatching { BufferedWriter(FileWriter(f, true)) }.getOrNull()
        }
        i("App", "DiagLog start pid=${android.os.Process.myPid()} build=${com.dsh.starpos.BuildConfig.VERSION_NAME}")
    }

    fun i(tag: String, msg: String) = write("I", tag, msg)
    fun w(tag: String, msg: String) = write("W", tag, msg)
    fun e(tag: String, msg: String) = write("E", tag, msg)

    private fun write(level: String, tag: String, msg: String) {
        val line: String
        synchronized(lock) {
            val nowMs = System.nanoTime()
            val elapsed = (nowMs - startNs) / 1_000_000
            // SimpleDateFormat 不是线程安全的；格式化和写文件都在锁内完成。
            line = "${fmt.format(Date())} +${elapsed}ms $level/$tag: $msg"
            ring.addLast(line)
            while (ring.size > MAX_MEMORY_LINES) ring.removeFirst()
            val w = writer
            if (w != null) {
                runCatching {
                    w.write(line)
                    w.newLine()
                    // 每条立即 flush：短会话、进程被杀/崩溃时最近日志也不丢（日志量本身很小）。
                    w.flush()
                }
            }
        }
        when (level) {
            "E" -> Log.e(LOG_TAG, "$tag: $msg")
            "W" -> Log.w(LOG_TAG, "$tag: $msg")
            else -> Log.i(LOG_TAG, "$tag: $msg")
        }
    }

    /** 最近 n 行（仅当前进程内存）。 */
    fun tail(n: Int = 300): List<String> = synchronized(lock) { ring.toList().takeLast(n) }

    fun tailText(n: Int = 300): String = tail(n).joinToString("\n")

    /**
     * 最近 n 行（合并磁盘历史 + 当前进程内存），供日志浏览/分享/诊断弹窗使用。
     *
     * 旧实现直接比较"磁盘行数 >= 内存行数"后二选一：只要 diag.log 有更多历史行，当前进程里
     * 尚未刷盘的新日志就被整个丢掉，表现为"日志没生效/不更新"。0.9.133 起每条已立即 flush，
     * 这里仍做一次基于重叠后缀的合并，兼容写入失败或旧文件。
     */
    fun recent(n: Int = 2000): List<String> {
        flush()
        val mem = tail(n)
        val disk = runCatching { file?.takeIf { it.isFile }?.readLines()?.takeLast(n) }.getOrNull().orEmpty()
        return mergeLogLines(disk, mem, n)
    }

    fun recentText(n: Int = 2000): String = recent(n).joinToString("\n")

    /** 日志文件（App 私有目录）；分享时用 FileProvider 授权。 */
    fun file(): File? = file

    fun flush() {
        synchronized(lock) { runCatching { writer?.flush() } }
    }

    /** 把日志追加进采集包（zip 内 diag.log），便于离线排查。 */
    fun writeIntoBundle(dir: File) {
        val f = File(dir, "diag.log")
        runCatching { f.writeText(recentText(1500)) }
    }
}

/**
 * 合并磁盘日志与当前进程内存日志（纯函数，便于单测）：
 * - 磁盘历史在前，内存在当前进程后；二者可能有一整段相同后缀/前缀（内存日志已 flush 到磁盘），
 *   找到最大重叠并只追加未落盘部分，避免重复；
 * - 只保留最后 [n] 行。
 */
internal fun mergeLogLines(diskLines: List<String>, memLines: List<String>, n: Int): List<String> {
    val disk = diskLines.takeLast(n)
    val mem = memLines.takeLast(n)
    if (disk.isEmpty()) return mem
    if (mem.isEmpty()) return disk
    val maxOverlap = minOf(disk.size, mem.size)
    var overlap = 0
    for (k in maxOverlap downTo 0) {
        if (disk.subList(disk.size - k, disk.size) == mem.subList(0, k)) {
            overlap = k
            break
        }
    }
    val out = ArrayList<String>(disk.size + mem.size - overlap)
    out.addAll(disk)
    if (overlap < mem.size) out.addAll(mem.subList(overlap, mem.size))
    return out.takeLast(n)
}
