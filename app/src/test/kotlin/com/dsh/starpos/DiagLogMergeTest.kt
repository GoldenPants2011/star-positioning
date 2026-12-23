// SPDX-License-Identifier: GPL-3.0-or-later
package com.dsh.starpos

import com.dsh.starpos.android.mergeLogLines
import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.9.133 日志浏览修复：当前进程新日志必须出现在历史磁盘日志之后，且重复读取不重复。 */
class DiagLogMergeTest {
    @Test
    fun `memory lines appended after larger old disk history`() {
        val disk = (1..2500).map { "old-$it" }
        val mem = listOf("current-start", "current-fit")
        val merged = mergeLogLines(disk, mem, 2000)
        assertEquals(2000, merged.size)
        // 磁盘最近2000行 + 内存2行后取最后2000行：最旧两行被截掉。
        assertEquals("old-503", merged.first())
        assertEquals(mem, merged.takeLast(2))
    }

    @Test
    fun `already flushed memory tail is not duplicated`() {
        val disk = (1..100).map { "line-$it" }
        val mem = disk.takeLast(3)
        val merged = mergeLogLines(disk, mem, 2000)
        assertEquals(disk, merged)
    }

    @Test
    fun `partial overlap appends only unflushed suffix`() {
        val disk = listOf("a", "b", "c", "d")
        val mem = listOf("c", "d", "e", "f")
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), mergeLogLines(disk, mem, 2000))
    }

    @Test
    fun `empty disk returns memory and empty memory returns disk`() {
        assertEquals(listOf("m1", "m2"), mergeLogLines(emptyList(), listOf("m1", "m2"), 2000))
        assertEquals(listOf("d1", "d2"), mergeLogLines(listOf("d1", "d2"), emptyList(), 2000))
    }

    @Test
    fun `result truncated to last n lines`() {
        val disk = (1..10).map { "d$it" }
        val mem = listOf("d10", "m1", "m2")
        val merged = mergeLogLines(disk, mem, 4)
        assertEquals(listOf("d9", "d10", "m1", "m2"), merged)
    }
}
