// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos

import com.dsh.starpos.astro.ephemeris.KernelInstaller
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class KernelInstallerTest {
    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    @Test
    fun `bundled asset exists with pinned size and sha256 and installs atomically`() {
        val asset = File("src/main/assets/de440s.bsp")
        assertTrue("asset missing: ${asset.absolutePath}", asset.isFile)
        assertEquals(KernelInstaller.KERNEL_BYTES, asset.length())
        assertEquals(KernelInstaller.KERNEL_SHA256, KernelInstaller.sha256(asset))
        val dir = Files.createTempDirectory("starpos-kernel-ok").toFile()
        val dest = File(dir, "nested/de440s.bsp")
        try {
            KernelInstaller.installFrom(asset.inputStream(), dest)
            assertTrue(KernelInstaller.isValid(dest))
            assertEquals(KernelInstaller.KERNEL_SHA256, KernelInstaller.sha256(dest))
            assertEquals(KernelInstaller.KERNEL_BYTES, dest.length())
            assertFalse(File(dest.parentFile, dest.name + ".tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `bad sha is rejected and leaves previous target untouched`() {
        val dir = Files.createTempDirectory("starpos-kernel-bad").toFile()
        val dest = File(dir, "de440s.bsp")
        dest.writeBytes("previous-good".toByteArray())
        val expectedSha = sha("good".toByteArray())
        try {
            try {
                KernelInstaller.installFrom(
                    ByteArrayInputStream("evil".toByteArray()), dest,
                    expectedBytes = 4, expectedSha256 = expectedSha,
                )
                fail("bad hash was accepted")
            } catch (_: IOException) {
                // expected
            }
            assertEquals("previous-good", dest.readText())
            assertFalse(File(dir, "de440s.bsp.tmp").exists())
            assertFalse(KernelInstaller.isValid(dest))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `short or oversized streams are rejected`() {
        val dir = Files.createTempDirectory("starpos-kernel-short").toFile()
        val dest = File(dir, "de440s.bsp")
        try {
            for (payload in listOf("abc", "abcde")) {
                try {
                    KernelInstaller.installFrom(
                        ByteArrayInputStream(payload.toByteArray()), dest,
                        expectedBytes = 4, expectedSha256 = sha("abcd".toByteArray()),
                    )
                    fail("bad length accepted: $payload")
                } catch (_: IOException) {
                    // expected
                }
                assertFalse(dest.exists())
                assertFalse(File(dir, "de440s.bsp.tmp").exists())
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
