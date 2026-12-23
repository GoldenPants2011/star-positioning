// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos.astro.ephemeris

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * DE440s 内置 kernel 的校验与原子落盘（不依赖 Android，可在 JVM 单测中直接验证）。
 *
 * 原始文件来自 NASA/JPL：32,726,016 bytes，SHA-256 固定在 [KERNEL_SHA256]。
 * 只有长度和 SHA-256 同时匹配的字节才允许替换本地可读副本。
 */
object KernelInstaller {
    const val KERNEL_FILE = "de440s.bsp"
    const val KERNEL_BYTES = 32_726_016L
    const val KERNEL_SHA256 = "c1c7feeab882263fc493a9d5a5b2ddd71b54826cdf65d8d17a76126b260a49f2"

    fun sha256(file: File): String? = runCatching {
        file.inputStream().use { input ->
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
            hex(md.digest())
        }
    }.getOrNull()

    /** 本地文件是否是完整且未被篡改的 DE440s kernel。 */
    fun isValid(file: File?): Boolean =
        file != null && file.isFile && file.length() == KERNEL_BYTES && sha256(file) == KERNEL_SHA256

    /**
     * 从 [input] 流式复制到 [dest]；边写盘边算 SHA-256，先写 `.tmp`，校验通过后原子替换。
     * 任何长度/哈希/IO 错误都会删除临时文件并抛出 [IOException]，原目标文件保持不变。
     */
    @Throws(IOException::class)
    fun installFrom(
        input: InputStream,
        dest: File,
        expectedBytes: Long = KERNEL_BYTES,
        expectedSha256: String = KERNEL_SHA256,
    ): File {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        val md = MessageDigest.getInstance("SHA-256")
        try {
            var total = 0L
            FileOutputStream(tmp).use { out ->
                input.use { ins ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > expectedBytes) {
                            throw IOException("kernel 长度超过预期：> $expectedBytes bytes")
                        }
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                    }
                }
                out.fd.sync()
            }
            if (total != expectedBytes) {
                throw IOException("kernel 长度不符：$total != $expectedBytes bytes")
            }
            val actual = hex(md.digest())
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                throw IOException("kernel SHA-256 不符：$actual")
            }
            try {
                Files.move(
                    tmp.toPath(), dest.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                // 某些文件系统不支持原子替换；退回归一目录内的普通替换。
                Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return dest
        } catch (e: Throwable) {
            tmp.delete()
            throw if (e is IOException) e else IOException(e.message, e)
        }
    }

    private fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append("%02x".format(b.toInt() and 0xff))
        return sb.toString()
    }
}
