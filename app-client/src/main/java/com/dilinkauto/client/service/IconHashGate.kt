package com.dilinkauto.client.service

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Icon send gate (audit R3-SRP-18): the car only needs each icon once per
 * session — [iconFor] returns an empty array while the package's hash is
 * unchanged since the last send, and the car falls back to its persisted
 * `AppIconCache`.
 *
 * Extracted from `AppListBuilder` so the "what changed since last send" policy
 * is separate from list assembly.
 */
internal class IconHashGate {

    // Tracks the last icon hash sent per package — survives across reconnections
    // within the same service lifetime to avoid re-sending unchanged icons.
    //
    // Concurrent (audit A-M11): reset() runs on the Main thread when a session
    // is torn down while iconFor() runs on the IO thread that builds the app
    // list — a plain LinkedHashMap shared that way can lose entries or, on
    // structural modification during a concurrent read, corrupt itself.
    private val lastSent = ConcurrentHashMap<String, String>()
    private val resetGeneration = AtomicLong(0L)
    private val resetLock = Any()

    /** 返回当前单调递增的重置代数，用于校验发送成功后提交是否已被 [reset] 作废。 */
    fun currentGeneration(): Long = resetGeneration.get()

    /**
     * Returns the PNG to put on the wire for [pkg] with the current [hash]:
     * an empty array when the car already has this icon, otherwise the
     * output of [load] (and the hash is remembered as sent).
     */
    fun iconFor(pkg: String, hash: String, load: () -> ByteArray): ByteArray {
        if (hash.isNotEmpty() && hash == lastSent[pkg]) return ByteArray(0)
        lastSent[pkg] = hash
        return load()
    }

    /**
     * 暂存模式：仅当 [hash] 与已发送记录不同时加载图标，并将候选哈希写入 [staged]，
     * 待网络发送成功后再通过 [commitIfGeneration] 提交，避免取消或发送失败时误记已发送。
     */
    fun iconForStaged(
        pkg: String,
        hash: String,
        staged: MutableMap<String, String>,
        load: () -> ByteArray,
    ): ByteArray {
        if (hash.isNotEmpty() && hash == lastSent[pkg]) return ByteArray(0)
        val bytes = load()
        if (hash.isNotEmpty()) {
            staged[pkg] = hash
        }
        return bytes
    }

    /**
     * 仅当重置代数仍等于 [expectedGeneration] 时提交 [staged] 中的图标哈希。
     * 若期间发生过 [reset]，丢弃过期的候选哈希并返回 `false`。
     */
    fun commitIfGeneration(expectedGeneration: Long, staged: Map<String, String>): Boolean {
        synchronized(resetLock) {
            if (resetGeneration.get() != expectedGeneration) return false
            lastSent.putAll(staged)
            return true
        }
    }

    /** Clear the cache so the next list build re-sends every icon. */
    fun reset() {
        synchronized(resetLock) {
            resetGeneration.incrementAndGet()
            lastSent.clear()
        }
    }
}
