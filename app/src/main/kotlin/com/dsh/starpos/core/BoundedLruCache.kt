// SPDX-License-Identifier: GPL-3.0-or-later

package com.dsh.starpos.core

/**
 * 极简线程安全的 LRU 缓存（按访问顺序淘汰），用于限制天顶示意图/分析结果的内存占用。
 * 不主动 recycle 被淘汰的 Bitmap：可能仍被当前 UI 短暂引用，交由 GC 安全回收。
 */
class BoundedLruCache<K : Any, V : Any>(val maxEntries: Int) {
    init {
        require(maxEntries > 0) { "maxEntries 必须 > 0" }
    }

    private val map = object : LinkedHashMap<K, V>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxEntries
    }

    @Synchronized
    fun get(key: K): V? = map[key]

    /** 返回被替换的旧值（如果有）；同一 key 不会重复占容量。 */
    @Synchronized
    fun put(key: K, value: V): V? {
        val old = map.put(key, value)
        // LinkedHashMap 的 removeEldestEntry 会在 put 时按 accessOrder 淘汰最旧项。
        return old
    }

    @Synchronized
    fun remove(key: K): V? = map.remove(key)

    @Synchronized
    fun clear() = map.clear()

    @Synchronized
    fun size(): Int = map.size

    @Synchronized
    fun keys(): List<K> = map.keys.toList()
}
