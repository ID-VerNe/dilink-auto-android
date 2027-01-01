package com.dilinkauto.client

import android.util.Log
import com.dilinkauto.protocol.LogLine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.io.IOException
import java.io.Writer
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * [FileLogWriter] 的缓冲与队列配置。
 *
 * @param queueCapacity 普通日志行的有界队列容量（满时丢弃最新行，保留 audit A-05 语义）。
 * @param bufferSizeBytes [BufferedWriter] 缓冲区大小（默认 16 KiB）。
 * @param idleFlushTimeoutMs 非错误日志在空闲或持续低频写入下的最长未刷盘窗口（默认 1000 ms）。
 */
internal data class FileLogWriterConfig(
    val queueCapacity: Int = FileLogWriter.DEFAULT_QUEUE_CAPACITY,
    val bufferSizeBytes: Int = FileLogWriter.DEFAULT_BUFFER_SIZE_BYTES,
    val idleFlushTimeoutMs: Long = FileLogWriter.DEFAULT_IDLE_FLUSH_TIMEOUT_MS,
)

private data class LogEntry(
    val seq: Long,
    val generation: Long,
    val level: String,
    val tag: String,
    val message: String,
)

private sealed interface ControlCommand {
    data class Rotate(val targetGeneration: Long) : ControlCommand
    data class Flush(val targetSeq: Long, val latch: CountDownLatch) : ControlCommand
    data class Close(val latch: CountDownLatch) : ControlCommand
}

private sealed interface LoopEvent {
    data class Control(val command: ControlCommand) : LoopEvent
    data class Log(val entry: LogEntry) : LoopEvent
    data object IdleTimeout : LoopEvent
    data object Closed : LoopEvent
}

/**
 * 单线程异步缓冲日志写入器，供 [FileLog] 持有并支持 JVM 单测注入自定义 [writerFactory]。
 *
 * 所有文件创建、打开、缓冲写入、刷盘、关闭与 [LogArchiver.rotate] 均严格在单一后台
 * 守护线程中串行执行，消除主线程外部存储阻塞以及并发 close/write 竞态。
 */
internal class FileLogWriter(
    private val logDir: File,
    private val logFile: File = File(logDir, DEFAULT_LOG_FILE_NAME),
    private val archiver: LogArchiver = LogArchiver(logDir),
    private val config: FileLogWriterConfig = FileLogWriterConfig(),
    private val writerFactory: (File, Boolean) -> Writer = { file, append -> FileWriter(file, append) },
    private val errorLogger: (String, Throwable?) -> Unit = { msg, e ->
        if (e != null) Log.e(TAG, msg, e) else Log.e(TAG, msg)
    },
) {

    /** 普通日志行走有界队列（满时 trySend 丢最新，满足 audit A-05）。 */
    private val logChannel = Channel<LogEntry>(capacity = config.queueCapacity)

    /** 控制命令（Rotate / Flush / Close）走无界通道，日志队列打满时也绝不丢弃。 */
    private val controlChannel = Channel<ControlCommand>(capacity = Channel.UNLIMITED)

    private val sequence = AtomicLong(0L)
    private val generation = AtomicLong(0L)
    private val startLock = Any()

    @Volatile private var started = false

    @Volatile private var closed = false

    /** 非阻塞入队一条日志；仅在首次调用时懒启动后台写线程，调用线程不做任何文件 I/O。 */
    fun enqueue(level: String, tag: String, message: String) {
        if (closed) return
        ensureStarted()
        val seq = sequence.incrementAndGet()
        val gen = generation.get()
        logChannel.trySend(LogEntry(seq, gen, level, tag, message))
    }

    /** 异步调度日志轮转并立即返回；实际关闭、归档与重开均在后台写线程执行。 */
    fun rotate() {
        if (closed) return
        ensureStarted()
        // 纯内存清空旧会话积压条目，释放有界队列槽位，避免轮转后的首批新日志被旧积压顶掉
        while (logChannel.tryReceive().isSuccess) {
            // discard stale pre-rotate entries
        }
        val newGen = generation.incrementAndGet()
        sequence.incrementAndGet()
        controlChannel.trySend(ControlCommand.Rotate(newGen))
    }

    /**
     * 同步刷盘屏障：等待截至调用时刻已入队的日志全部落盘。
     *
     * 若后台写线程尚未启动（从未写日志或轮转）或已关闭，则立即返回 `true`。
     */
    fun flushBlocking(timeoutMs: Long = DEFAULT_FLUSH_TIMEOUT_MS): Boolean {
        val latch = if (!started || closed) {
            null
        } else {
            CountDownLatch(1).takeIf {
                controlChannel.trySend(ControlCommand.Flush(sequence.get(), it)).isSuccess
            }
        }
        return if (latch == null) true else awaitLatch(latch, timeoutMs)
    }

    /** 先执行刷盘屏障，再打包日志目录与附加日志文件。 */
    fun zipLogs(
        extraFiles: List<File> = emptyList(),
        flushTimeoutMs: Long = DEFAULT_FLUSH_TIMEOUT_MS,
    ): File? {
        flushBlocking(flushTimeoutMs)
        return archiver.zip(extraFiles = extraFiles)
    }

    /** 刷新并关闭写入器与后台线程（主要供单测清理资源）。 */
    fun close(timeoutMs: Long = DEFAULT_FLUSH_TIMEOUT_MS): Boolean {
        val latch = synchronized(startLock) {
            if (closed) {
                null
            } else {
                closed = true
                if (!started) {
                    logChannel.close()
                    controlChannel.close()
                    null
                } else {
                    CountDownLatch(1).also {
                        controlChannel.trySend(ControlCommand.Close(it))
                    }
                }
            }
        }
        return if (latch == null) true else awaitLatch(latch, timeoutMs)
    }

    private fun ensureStarted() {
        if (started || closed) return
        synchronized(startLock) {
            if (started || closed) return
            started = true
            val sink = BufferedLogSink(logDir, logFile, archiver, config, writerFactory, errorLogger)
            val loop = WriterLoop(logChannel, controlChannel, sequence, sink)
            Thread({ loop.run() }, THREAD_NAME).apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun awaitLatch(latch: CountDownLatch, timeoutMs: Long): Boolean = try {
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    companion object {
        private const val TAG = "FileLog"
        private const val THREAD_NAME = "FileLog"
        private const val DEFAULT_LOG_FILE_NAME = "client.log"

        /** 有界日志队列容量（满时丢弃最新行，audit A-05）。 */
        const val DEFAULT_QUEUE_CAPACITY = 2048

        /** 16 KiB 写入缓冲区大小。 */
        const val DEFAULT_BUFFER_SIZE_BYTES = 16 * 1024

        /** 空闲/低频写入最长刷盘间隔（1 秒）。 */
        const val DEFAULT_IDLE_FLUSH_TIMEOUT_MS = 1_000L

        /** 同步刷盘屏障默认超时（5 秒）。 */
        const val DEFAULT_FLUSH_TIMEOUT_MS = 5_000L
    }
}

/** 单一后台写线程独占的缓冲文件写入与轮转状态机。 */
private class BufferedLogSink(
    private val logDir: File,
    private val logFile: File,
    private val archiver: LogArchiver,
    private val config: FileLogWriterConfig,
    private val writerFactory: (File, Boolean) -> Writer,
    private val errorLogger: (String, Throwable?) -> Unit,
) {
    private var bufferedWriter: BufferedWriter? = null
    private var hasUnflushedData = false
    private var firstUnflushedAtMs = 0L
    private var openFailedForGeneration = NO_FAILED_GENERATION

    fun remainingIdleFlushMs(): Long? {
        if (!hasUnflushedData || config.idleFlushTimeoutMs <= 0L) return null
        val elapsed = System.currentTimeMillis() - firstUnflushedAtMs
        return (config.idleFlushTimeoutMs - elapsed).coerceAtLeast(1L)
    }

    fun writeEntry(entry: LogEntry, currentGeneration: Long) {
        val writer = ensureWriterOpen(currentGeneration) ?: return
        val ts = LocalTime.now().format(LINE_TIME_FORMATTER)
        val formatted = LogLine.bracketedTagFirst(ts, entry.level, entry.tag, entry.message) + "\n"
        try {
            writer.write(formatted)
            val now = System.currentTimeMillis()
            if (!hasUnflushedData) {
                hasUnflushedData = true
                firstUnflushedAtMs = now
            }
            val idleElapsed = config.idleFlushTimeoutMs > 0L &&
                (now - firstUnflushedAtMs) >= config.idleFlushTimeoutMs
            if (entry.level == LEVEL_ERROR || idleElapsed) {
                flush()
            }
        } catch (e: IOException) {
            errorLogger("Failed to write log line: ${e.message}", e)
            closeQuietly()
        }
    }

    fun rotateFile(newGeneration: Long) {
        flushAndClose()
        openFailedForGeneration = NO_FAILED_GENERATION
        try {
            logDir.mkdirs()
        } catch (e: SecurityException) {
            errorLogger("Failed to create log directory: ${e.message}", e)
        }
        archiver.rotate(logFile)
        openWriter(append = false, flushHeader = true, generation = newGeneration)
    }

    fun flush() {
        val writer = bufferedWriter ?: return
        try {
            writer.flush()
        } catch (e: IOException) {
            errorLogger("Failed to flush log file: ${e.message}", e)
            closeQuietly()
        } finally {
            hasUnflushedData = false
            firstUnflushedAtMs = 0L
        }
    }

    fun flushAndClose() {
        flush()
        closeQuietly()
    }

    private fun ensureWriterOpen(generation: Long): BufferedWriter? {
        val existing = bufferedWriter
        return when {
            existing != null -> existing
            openFailedForGeneration == generation -> null
            else -> openWriter(append = true, flushHeader = false, generation = generation)
        }
    }

    private fun openWriter(
        append: Boolean,
        flushHeader: Boolean,
        generation: Long,
    ): BufferedWriter? = try {
        logDir.mkdirs()
        val buffered = BufferedWriter(writerFactory(logFile, append), config.bufferSizeBytes)
        val header = "=== DiLink Auto Client log started ${LocalDateTime.now().format(HEADER_DATE_FORMATTER)} ===\n"
        buffered.write(header)
        if (flushHeader) {
            buffered.flush()
            hasUnflushedData = false
            firstUnflushedAtMs = 0L
        } else {
            hasUnflushedData = true
            firstUnflushedAtMs = System.currentTimeMillis()
        }
        bufferedWriter = buffered
        openFailedForGeneration = NO_FAILED_GENERATION
        buffered
    } catch (e: IOException) {
        openFailedForGeneration = generation
        errorLogger("Failed to open log file: ${e.message}", e)
        null
    } catch (e: SecurityException) {
        openFailedForGeneration = generation
        errorLogger("Failed to open log file: ${e.message}", e)
        null
    }

    private fun closeQuietly() {
        val writer = bufferedWriter
        bufferedWriter = null
        hasUnflushedData = false
        firstUnflushedAtMs = 0L
        if (writer != null) {
            try {
                writer.close()
            } catch (e: IOException) {
                errorLogger("Failed to close log file: ${e.message}", e)
            }
        }
    }

    companion object {
        private const val LEVEL_ERROR = "E"
        private const val NO_FAILED_GENERATION = -1L
        private val LINE_TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)
        private val HEADER_DATE_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
    }
}

/** 单一后台写线程的事件循环：串行消费日志通道、控制通道与空闲刷盘定时器。 */
private class WriterLoop(
    private val logChannel: Channel<LogEntry>,
    private val controlChannel: Channel<ControlCommand>,
    private val sequence: AtomicLong,
    private val sink: BufferedLogSink,
) {
    private var currentGeneration = 0L
    private var stashedEntry: LogEntry? = null
    private var running = true

    fun run() {
        runBlocking {
            try {
                while (running) {
                    val control = controlChannel.tryReceive().getOrNull()
                    if (control != null) {
                        handleControl(control)
                    } else {
                        val entry = stashedEntry?.also { stashedEntry = null }
                            ?: logChannel.tryReceive().getOrNull()
                        if (entry != null) {
                            processEntry(entry)
                        } else {
                            awaitNextEvent()
                        }
                    }
                }
            } finally {
                sink.flushAndClose()
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun awaitNextEvent() {
        val idleMs = sink.remainingIdleFlushMs()
        val event = select<LoopEvent> {
            controlChannel.onReceiveCatching { result ->
                result.getOrNull()?.let { LoopEvent.Control(it) } ?: LoopEvent.Closed
            }
            logChannel.onReceiveCatching { result ->
                result.getOrNull()?.let { LoopEvent.Log(it) } ?: LoopEvent.Closed
            }
            if (idleMs != null) {
                onTimeout(idleMs) { LoopEvent.IdleTimeout }
            }
        }
        when (event) {
            is LoopEvent.Control -> handleControl(event.command)
            is LoopEvent.Log -> processEntry(event.entry)
            LoopEvent.IdleTimeout -> sink.flush()
            LoopEvent.Closed -> running = false
        }
    }

    private suspend fun handleControl(command: ControlCommand) {
        when (command) {
            is ControlCommand.Rotate -> handleRotate(command.targetGeneration)
            is ControlCommand.Flush -> handleFlush(command)
            is ControlCommand.Close -> handleClose(command)
        }
    }

    private suspend fun processEntry(entry: LogEntry) {
        if (entry.generation > currentGeneration) {
            drainControlUntilGeneration(entry.generation)
        }
        if (!running || entry.generation < currentGeneration) return
        sink.writeEntry(entry, currentGeneration)
    }

    private suspend fun drainControlUntilGeneration(targetGeneration: Long) {
        while (running && currentGeneration < targetGeneration) {
            val cmd = controlChannel.receiveCatching().getOrNull()
            if (cmd == null) {
                running = false
            } else {
                handleControl(cmd)
            }
        }
    }

    private fun handleRotate(targetGeneration: Long) {
        if (stashedEntry?.let { it.generation < targetGeneration } == true) {
            stashedEntry = null
        }
        if (stashedEntry == null) {
            var next = logChannel.tryReceive().getOrNull()
            while (next != null && next.generation < targetGeneration) {
                next = logChannel.tryReceive().getOrNull()
            }
            if (next != null) {
                stashedEntry = next
            }
        }
        currentGeneration = targetGeneration
        sink.rotateFile(targetGeneration)
    }

    private suspend fun handleFlush(command: ControlCommand.Flush) {
        try {
            drainUpToSequence(command.targetSeq)
            sink.flush()
        } finally {
            command.latch.countDown()
        }
    }

    private suspend fun handleClose(command: ControlCommand.Close) {
        try {
            drainUpToSequence(sequence.get())
            sink.flushAndClose()
            running = false
            logChannel.close()
            controlChannel.close()
        } finally {
            command.latch.countDown()
        }
    }

    private suspend fun drainUpToSequence(targetSeq: Long) {
        var entry = takeIfWithinSequence(targetSeq)
        while (running && entry != null) {
            processEntry(entry)
            entry = takeIfWithinSequence(targetSeq)
        }
    }

    private fun takeIfWithinSequence(targetSeq: Long): LogEntry? {
        val stashed = stashedEntry
        return if (stashed != null) {
            if (stashed.seq > targetSeq) null else stashed.also { stashedEntry = null }
        } else {
            val next = logChannel.tryReceive().getOrNull()
            if (next != null && next.seq > targetSeq) {
                stashedEntry = next
                null
            } else {
                next
            }
        }
    }
}
