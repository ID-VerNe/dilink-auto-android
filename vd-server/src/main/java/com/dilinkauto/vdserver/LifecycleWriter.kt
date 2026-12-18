package com.dilinkauto.vdserver

import com.dilinkauto.protocol.FrameCodec
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel

/**
 * Single-writer queue for the lifecycle channel (audit R3-SRP-10).
 *
 * The lifecycle Channel is registered for OP_READ by [NioReader]; toggling its
 * blocking mode to write synchronously throws `IllegalBlockingModeException`,
 * which the old try/catch silently swallowed — so every MSG_STACK_EMPTY was
 * dropped. Dedicated writer thread sends responses asynchronously using [FrameCodec.writeAll]
 * without touching the channel's blocking mode or spin sleeping with Thread.sleep(1).
 *
 * Extracted from [PipelineServer], which keeps only the wiring.
 *
 * @param running polled when enqueuing; when it flips false new buffers are rejected.
 */
internal class LifecycleWriter(
    private val running: () -> Boolean = { true },
    capacity: Int = DEFAULT_CAPACITY,
    private val writeBuffer: ((ByteBuffer) -> Unit)? = null,
    private val log: (String) -> Unit = {}
) : AutoCloseable {

    /** Set once the phone-side lifecycle channel is accepted. */
    @Volatile var channel: SocketChannel? = null

    private val sender = AsyncSocketSender<ByteBuffer>(
        capacity = capacity,
        threadName = "LifeWriter",
        writeItem = { buf ->
            if (writeBuffer != null) {
                writeBuffer.invoke(buf)
            } else {
                val ch = channel
                if (ch != null && ch.isOpen) {
                    try {
                        synchronized(ch) {
                            FrameCodec.writeAll(ch, buf)
                        }
                    } catch (e: Exception) {
                        // 不崩 pipeline：生命周期响应是建议性的；但写入失败必须留痕，
                        // 否则文本状态/文本中继整条链路静默丢帧无法定位（issue #337 真机）。
                        log("Lifecycle write failed: ${e.javaClass.simpleName}: ${e.message}")
                    }
                } else {
                    log("Lifecycle channel unavailable (channel=${ch != null})")
                }
            }
        },
        closeChannel = {},
        onWriteFailed = {}
    )

    fun start() = sender.start()

    /**
     * Enqueue a response. Layout: bare `msgType` byte when the payload is empty,
     * otherwise `msgType` + int length + payload. Drops silently if the queue is full.
     */
    fun enqueue(msgType: Byte, payload: ByteArray) {
        if (!running()) {
            log("Lifecycle enqueue dropped: not running (msg=0x${msgType.toString(16)})")
            return
        }
        try {
            val len = if (payload.isEmpty()) 1 else 5 + payload.size
            val buf = ByteBuffer.allocate(len)
            buf.put(msgType)
            if (payload.isNotEmpty()) { buf.putInt(payload.size); buf.put(payload) }
            buf.flip()
            val accepted = sender.enqueue(buf) {
                // Advisory message: drop if queue is full
                false
            }
            if (!accepted) log("Lifecycle enqueue dropped: queue full/unavailable (msg=0x${msgType.toString(16)})")
        } catch (e: Exception) {
            log("Lifecycle enqueue failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Interrupt the writer so it leaves await() before the shell/VD teardown. */
    fun stop() = close()

    override fun close() {
        sender.close()
    }

    val queued: Int get() = sender.queued

    companion object {
        const val DEFAULT_CAPACITY = 16
    }
}
