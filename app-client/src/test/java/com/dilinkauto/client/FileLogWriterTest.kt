package com.dilinkauto.client

import com.dilinkauto.protocol.LogLine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileWriter
import java.io.FilterWriter
import java.io.Writer
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile

/**
 * [FileLogWriter] 单测与性能回归：
 * - 构造阶段与未写日志时的 [FileLogWriter.flushBlocking] 不触发任何文件系统调用；
 * - 1,000 条 512B 突发非错误日志通过 16 KiB 缓冲合并写入，flush 次数较逐行刷盘下降 >95%；
 * - 错误级别 `E` 立即刷盘；非错误日志在空闲超时后自动刷盘；
 * - `rotate()` 在调用线程零磁盘 I/O 且立即返回，归档/裁剪/重开均在后台写线程串行完成；
 * - 有界日志队列打满时保留 audit A-05 丢最新语义，同时控制命令（Rotate / Flush）永不丢弃；
 * - `zipLogs()` 先执行刷盘屏障，确保分享压缩包包含刚刚写入缓冲区的最新日志。
 */
class FileLogWriterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val activeWriters = mutableListOf<FileLogWriter>()

    @After
    fun tearDown() {
        activeWriters.forEach { it.close() }
        activeWriters.clear()
    }

    private fun track(writer: FileLogWriter): FileLogWriter {
        activeWriters.add(writer)
        return writer
    }

    /** 统计底层 [Writer.write] 与 [Writer.flush] 调用次数及执行线程的包装器。 */
    private class CountingWriter(
        delegate: Writer,
        private val writeCalls: AtomicInteger,
        private val flushCalls: AtomicInteger,
        private val ioThreads: MutableSet<String>,
        private val onFlush: (() -> Unit)? = null,
    ) : FilterWriter(delegate) {

        override fun write(c: Int) {
            ioThreads.add(Thread.currentThread().name)
            writeCalls.incrementAndGet()
            super.write(c)
        }

        override fun write(cbuf: CharArray, off: Int, len: Int) {
            ioThreads.add(Thread.currentThread().name)
            writeCalls.incrementAndGet()
            super.write(cbuf, off, len)
        }

        override fun write(str: String, off: Int, len: Int) {
            ioThreads.add(Thread.currentThread().name)
            writeCalls.incrementAndGet()
            super.write(str, off, len)
        }

        override fun flush() {
            ioThreads.add(Thread.currentThread().name)
            flushCalls.incrementAndGet()
            super.flush()
            onFlush?.invoke()
        }

        override fun close() {
            ioThreads.add(Thread.currentThread().name)
            super.close()
        }
    }

    @Test
    fun `构造与空状态 flushBlocking 不触发任何文件系统调用`() {
        val logDir = File(tmp.root, "lazy-init-dir")
        val logFile = File(logDir, "client.log")
        val openCalls = AtomicInteger(0)

        val writer = track(
            FileLogWriter(
                logDir = logDir,
                logFile = logFile,
                writerFactory = { file, append ->
                    openCalls.incrementAndGet()
                    FileWriter(file, append)
                },
                errorLogger = { _, _ -> },
            ),
        )

        assertFalse("构造阶段不得提前创建日志目录", logDir.exists())
        assertFalse("构造阶段不得提前创建 client.log", logFile.exists())
        assertEquals("构造阶段不得打开 FileWriter", 0, openCalls.get())
        assertTrue("空状态 flushBlocking 应立即成功返回", writer.flushBlocking(500L))
        assertEquals("空状态 flushBlocking 也不得打开 FileWriter", 0, openCalls.get())
    }

    @Test
    fun `千条突发非错误日志通过 16KiB 缓冲合并写入并大幅减少 flush`() {
        val lineCount = 1_000
        val payload = "X".repeat(480)

        // 基线对照：模拟旧版无缓冲双写 + 逐行 flush
        val baselineFile = File(tmp.newFolder("baseline"), "client.log")
        val baselineWrites = AtomicInteger(0)
        val baselineFlushes = AtomicInteger(0)
        val baselineThreads = Collections.synchronizedSet(mutableSetOf<String>())
        CountingWriter(FileWriter(baselineFile, true), baselineWrites, baselineFlushes, baselineThreads).use { raw ->
            repeat(lineCount) { idx ->
                val formatted = LogLine.bracketedTagFirst("12:00:00.000", "I", "CAR_LOG", "$idx-$payload")
                raw.write(formatted)
                raw.write("\n")
                raw.flush()
            }
        }
        assertEquals("基线每行应产生 2 次未缓冲 write", 2_000, baselineWrites.get())
        assertEquals("基线每行应产生 1 次 flush", 1_000, baselineFlushes.get())

        // 修复后：FileLogWriter 16 KiB 缓冲 + 自适应刷盘
        val logDir = tmp.newFolder("buffered-burst")
        val logFile = File(logDir, "client.log")
        val writeCalls = AtomicInteger(0)
        val flushCalls = AtomicInteger(0)
        val ioThreads = Collections.synchronizedSet(mutableSetOf<String>())

        val writer = track(
            FileLogWriter(
                logDir = logDir,
                logFile = logFile,
                config = FileLogWriterConfig(idleFlushTimeoutMs = 5_000L),
                writerFactory = { file, append ->
                    ioThreads.add(Thread.currentThread().name)
                    CountingWriter(FileWriter(file, append), writeCalls, flushCalls, ioThreads)
                },
                errorLogger = { _, _ -> },
            ),
        )

        repeat(lineCount) { idx ->
            writer.enqueue("I", "CAR_LOG", "$idx-$payload")
        }
        assertTrue("flushBlocking 应在超时内完成", writer.flushBlocking(5_000L))

        val callerThread = Thread.currentThread().name
        assertFalse("文件 I/O 不得发生在调用线程：$ioThreads", ioThreads.contains(callerThread))
        assertEquals("所有底层 I/O 应严格在单一后台线程执行：$ioThreads", 1, ioThreads.size)
        assertTrue("后台线程名应以 FileLog 开头：$ioThreads", ioThreads.all { it.startsWith("FileLog") })
        assertTrue(
            "1000 条非错误日志的 flush 次数应 <= 5（实际 ${flushCalls.get()}，基线 ${baselineFlushes.get()}）",
            flushCalls.get() in 1..5,
        )
        assertTrue(
            "16 KiB 缓冲应将 2000 次写入合并到约 32~45 次底层 write（实际 ${writeCalls.get()}）",
            writeCalls.get() in 25..45,
        )

        val lines = logFile.readLines()
        assertTrue("首行应保留会话头：${lines.firstOrNull()}", lines.first().startsWith("=== DiLink Auto Client log started "))
        assertEquals("应写入 1 条会话头 + 1000 条日志", lineCount + 1, lines.size)
        assertTrue("首条日志格式应保持 LogLine.bracketedTagFirst", lines[1].contains("][I][CAR_LOG] 0-$payload"))
        assertTrue("末条日志格式应保持 LogLine.bracketedTagFirst", lines.last().contains("][I][CAR_LOG] 999-$payload"))
    }

    @Test
    fun `错误级别 E 日志立即刷盘而不等待空闲超时`() {
        val logDir = tmp.newFolder("error-flush")
        val logFile = File(logDir, "client.log")
        val writeCalls = AtomicInteger(0)
        val flushCalls = AtomicInteger(0)
        val ioThreads = Collections.synchronizedSet(mutableSetOf<String>())
        val flushedLatch = CountDownLatch(1)

        val writer = track(
            FileLogWriter(
                logDir = logDir,
                logFile = logFile,
                config = FileLogWriterConfig(idleFlushTimeoutMs = 10_000L),
                writerFactory = { file, append ->
                    CountingWriter(FileWriter(file, append), writeCalls, flushCalls, ioThreads) {
                        flushedLatch.countDown()
                    }
                },
                errorLogger = { _, _ -> },
            ),
        )

        writer.enqueue("I", "Conn", "buffered-info")
        writer.enqueue("E", "Conn", "fatal-error")

        assertTrue("级别 E 日志必须在 1 秒内立即触发 flush", flushedLatch.await(1_000L, TimeUnit.MILLISECONDS))
        val content = logFile.readText()
        assertTrue("刷盘后应包含普通日志", content.contains("[I][Conn] buffered-info"))
        assertTrue("刷盘后应包含错误日志", content.contains("[E][Conn] fatal-error"))
    }

    @Test
    fun `非错误日志在空闲超时后自动刷盘`() {
        val logDir = tmp.newFolder("idle-flush")
        val logFile = File(logDir, "client.log")
        val writeCalls = AtomicInteger(0)
        val flushCalls = AtomicInteger(0)
        val ioThreads = Collections.synchronizedSet(mutableSetOf<String>())
        val flushedLatch = CountDownLatch(1)

        val writer = track(
            FileLogWriter(
                logDir = logDir,
                logFile = logFile,
                config = FileLogWriterConfig(idleFlushTimeoutMs = 150L),
                writerFactory = { file, append ->
                    CountingWriter(FileWriter(file, append), writeCalls, flushCalls, ioThreads) {
                        flushedLatch.countDown()
                    }
                },
                errorLogger = { _, _ -> },
            ),
        )

        writer.enqueue("I", "Idle", "pending-line")

        assertTrue("非错误日志应在空闲超时后自动刷盘", flushedLatch.await(1_500L, TimeUnit.MILLISECONDS))
        assertTrue("磁盘文件应包含空闲刷盘后的日志", logFile.readText().contains("[I][Idle] pending-line"))
    }

    @Test
    fun `rotate 在调用线程零磁盘 IO 并异步完成归档裁剪与新会话写入`() {
        val logDir = tmp.newFolder("async-rotate")
        val logFile = File(logDir, "client.log").apply { writeText("previous-session\n") }
        // 预先放入 30 份历史归档，验证轮转后仍裁剪在 30 份以内
        repeat(30) { i ->
            val name = "client-20260101-0000%02d.log".format(i)
            File(logDir, name).writeText("archive-$i\n")
        }

        val writeCalls = AtomicInteger(0)
        val flushCalls = AtomicInteger(0)
        val ioThreads = Collections.synchronizedSet(mutableSetOf<String>())
        val callerThread = Thread.currentThread().name

        val writer = track(
            FileLogWriter(
                logDir = logDir,
                logFile = logFile,
                archiver = LogArchiver(logDir, keepArchives = 30),
                writerFactory = { file, append ->
                    ioThreads.add(Thread.currentThread().name)
                    CountingWriter(FileWriter(file, append), writeCalls, flushCalls, ioThreads)
                },
                errorLogger = { _, _ -> },
            ),
        )

        val startNs = System.nanoTime()
        writer.rotate()
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        writer.enqueue("I", "Session", "after-rotate-line")

        assertFalse("rotate() 调用线程不得执行任何文件打开/写入：$ioThreads", ioThreads.contains(callerThread))
        assertTrue("rotate() 在调用线程应快速返回（实测 ${"%.2f".format(elapsedMs)}ms）", elapsedMs < 50.0)
        assertTrue("等待轮转与后续写入刷盘", writer.flushBlocking(5_000L))

        assertEquals("全部文件 I/O 仅由单一后台线程执行：$ioThreads", 1, ioThreads.size)
        assertTrue("后台线程名应以 FileLog 开头：$ioThreads", ioThreads.all { it.startsWith("FileLog") })
        val archives = logDir.listFiles { f ->
            f.name.startsWith("client-") && f.name.endsWith(".log")
        }.orEmpty()
        assertEquals("归档总数应保持在 30 份以内", 30, archives.size)
        val currentContent = logFile.readText()
        assertTrue("轮转后的新 client.log 应含会话头", currentContent.startsWith("=== DiLink Auto Client log started "))
        assertTrue("轮转后的新 client.log 应保留 rotate 之后的日志", currentContent.contains("[I][Session] after-rotate-line"))
        assertFalse("轮转后的新 client.log 不应包含旧会话内容", currentContent.contains("previous-session"))
    }

    @Test
    fun `队列打满时保留丢最新语义且 Rotate 与 Flush 控制命令永不丢弃`() {
        val logDir = tmp.newFolder("overflow-control")
        val logFile = File(logDir, "client.log")
        val writerEnteredOpen = CountDownLatch(1)
        val allowOpenFinish = CountDownLatch(1)
        val openCount = AtomicInteger(0)

        val writer = track(
            FileLogWriter(
                logDir = logDir,
                logFile = logFile,
                config = FileLogWriterConfig(queueCapacity = 8, idleFlushTimeoutMs = 5_000L),
                writerFactory = { file, append ->
                    if (openCount.incrementAndGet() == 1) {
                        writerEnteredOpen.countDown()
                        allowOpenFinish.await(5, TimeUnit.SECONDS)
                    }
                    FileWriter(file, append)
                },
                errorLogger = { _, _ -> },
            ),
        )

        // 第一条触发懒打开并卡在 writerFactory，随后灌满 8 容量队列
        writer.enqueue("I", "Flood", "first-line")
        assertTrue("后台线程应进入首次打开", writerEnteredOpen.await(2, TimeUnit.SECONDS))
        repeat(100) { idx ->
            writer.enqueue("I", "Flood", "overflow-$idx")
        }

        // 在日志队列完全饱和的情况下发起 Rotate 与 Flush
        writer.rotate()
        writer.enqueue("I", "After", "post-rotate-survived")
        allowOpenFinish.countDown()

        assertTrue("即使日志队列曾饱和，flushBlocking 仍必须正常完成", writer.flushBlocking(5_000L))
        assertEquals("应经历了首次打开 + 轮转重开共 2 次打开", 2, openCount.get())
        val content = logFile.readText()
        assertTrue("轮转后的日志应完整落盘", content.contains("[I][After] post-rotate-survived"))
        assertFalse("旧代次溢出日志不得污染轮转后的新文件", content.contains("overflow-"))
    }

    @Test
    fun `zipLogs 在打包前先刷盘以包含缓冲区中的最新日志`() {
        val logDir = tmp.newFolder("zip-flush")
        val logFile = File(logDir, "client.log")

        val writer = track(
            FileLogWriter(
                logDir = logDir,
                logFile = logFile,
                config = FileLogWriterConfig(idleFlushTimeoutMs = 10_000L),
                errorLogger = { _, _ -> },
            ),
        )

        writer.enqueue("I", "Share", "line-right-before-zip")
        val zipFile = writer.zipLogs()
        assertNotNull("zipLogs 必须生成压缩包", zipFile)

        ZipFile(zipFile!!).use { zf ->
            val entry = zf.getEntry("client.log")
            assertNotNull("压缩包必须包含 client.log", entry)
            val content = zf.getInputStream(entry).bufferedReader().readText()
            assertTrue("压缩包中的 client.log 必须包含打包前刚入队的日志", content.contains("[I][Share] line-right-before-zip"))
        }
    }
}
