package com.dilinkauto.protocol.adb

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.PrivateKey

/**
 * Persistent ADB connection over TCP that reuses a single socket for all commands.
 * Unlike Dadb (which opens a new connection per command), this keeps one socket open
 * and sends all shell commands through it.
 *
 * Shares ADB protocol constants and encoding with AdbProtocol/UsbAdbConnection.
 * The AUTH handshake, Android public-key encoding, and fingerprint hash live in
 * [AdbCrypto] so they cannot silently diverge from [UsbAdbConnection].
 *
 * Key *storage* policy is TCP-specific: keys are written as PEM so they remain
 * readable by Dadb (which the car's dev-mode installer uses). UsbAdbConnection
 * has its own storage rules; the two intentionally do not share that logic.
 *
 * `open` is a deliberate test seam: `RemoteAdbControllerTransportFailureTest`
 * substitutes a scripted fake to pin the transport-failure contract (a `-1`
 * from [shell]/[shellBackground] must mark the connection dead) without a
 * live adbd. Production always uses this class directly.
 */
open class TcpAdbConnection(
    private val host: String,
    private val port: Int,
    private val keyDir: File,
) : Closeable {
    private var socket: Socket? = null
    private var maxPayload = AdbProtocol.MAX_PAYLOAD
    private var authSignatureSent = false
    private val streamData = java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.BlockingQueue<ByteArray>>()
    private val streamPeerIds = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    private val streamOpened = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
    private val streamClosed = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
    private val streamOpenLatch = java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.CountDownLatch>()

    /**
     * 每个流的 A_OKAY 流控信号（issue #470）。
     *
     * 向 shell 流写 stdin（`A_WRTE`）时，对端每消费一个包回一个 `A_OKAY`；只有拿到许可才能发下一包，
     * 否则会把 adbd 的接收缓冲打满。普通 `shell()` 不注册信号量，`A_OKAY` 分支的 `?.release()` 为 no-op。
     */
    private val streamOkays = java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.Semaphore>()
    private val writeLock = Any()

    @Volatile private var readerRunning = false
    private var readerThread: Thread? = null

    val isConnected: Boolean get() = socket?.isConnected == true && !socket!!.isClosed

    open fun connect(): Boolean {
        try {
            val sock = Socket()
            sock.connect(InetSocketAddress(host, port), 5000)
            sock.tcpNoDelay = true
            sock.keepAlive = true
            sock.soTimeout = 30000
            socket = sock
            val keyPair = getOrCreateKeyPair()
            // Send CNXN
            writeRaw(AdbProtocol.encodeConnect())
            // Handle AUTH + CNXN response
            while (true) {
                val msg = readMessage()
                when (msg.command) {
                    AdbProtocol.A_CNXN -> {
                        maxPayload = negotiateMaxPayload(msg.data)
                        startReaderThread()
                        return true
                    }
                    AdbProtocol.A_AUTH -> {
                        handleAuth(msg.arg0, msg.data ?: ByteArray(0), keyPair)
                    }
                    else -> {
                        android.util.Log.w("TcpAdb", "Unexpected cmd: ${msg.command}")
                        close()
                        return false
                    }
                }
            }
        } catch (e: Exception) {
            close()
            return false
        }
    }

    private fun startReaderThread() {
        readerRunning = true
        readerThread =
            Thread({
                try {
                    while (readerRunning && isConnected) {
                        val msg = readMessage()
                        handleIncomingMessage(msg)
                    }
                } catch (_: Exception) {
                } finally {
                    readerRunning = false
                    cleanupStreams()
                }
            }, "TcpAdb-Reader").apply {
                isDaemon = true
                start()
            }
    }

    private fun handleIncomingMessage(msg: AdbMessage) {
        val localId = msg.arg1
        val peerRemoteId = msg.arg0
        when (msg.command) {
            AdbProtocol.A_OKAY -> {
                streamPeerIds[localId] = peerRemoteId
                streamOpened[localId] = true
                streamOpenLatch[localId]?.countDown()
                streamOkays[localId]?.release()
            }
            AdbProtocol.A_WRTE -> {
                streamPeerIds[localId] = peerRemoteId
                val queue = streamData[localId]
                msg.data?.let { queue?.offer(it) }
                writeRaw(AdbProtocol.encode(AdbProtocol.A_OKAY, localId, peerRemoteId, null))
            }
            AdbProtocol.A_CLSE -> {
                streamClosed[localId] = true
                streamPeerIds[localId] = peerRemoteId
                streamOpenLatch[localId]?.countDown()
                streamData[localId]?.offer(ByteArray(0))
                // 唤醒可能正在等 A_OKAY 的 stdin 写入方，避免对端提前关流时白等到超时
                streamOkays[localId]?.release()
            }
        }
    }

    /** Execute a shell command synchronously. Returns exit code (0 = stream closed, -1 = error). */
    @JvmOverloads
    open fun shell(
        command: String,
        outputSink: StringBuilder? = null,
    ): Int {
        if (!isConnected) return -1
        val localId = nextLocalId()
        val queue = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        val openLatch = java.util.concurrent.CountDownLatch(1)
        streamData[localId] = queue
        streamOpened[localId] = false
        streamClosed[localId] = false
        streamOpenLatch[localId] = openLatch

        return try {
            val openBytes = "shell:$command".toByteArray(Charsets.UTF_8)
            writeRaw(AdbProtocol.encode(AdbProtocol.A_OPEN, localId, 0, openBytes))

            // 短命令可能在调用线程从 openLatch 唤醒前就完成 A_OKAY -> A_WRTE -> A_CLSE，
            // 因此只用 streamOpened 判断是否建流成功，再用循环把队列中已到达的数据排空。
            if (!openLatch.await(10, java.util.concurrent.TimeUnit.SECONDS) || streamOpened[localId] != true) {
                return -1
            }

            val deadline = System.currentTimeMillis() + 30000L
            val output = outputSink ?: StringBuilder()
            while (System.currentTimeMillis() < deadline) {
                val closedBeforePoll = streamClosed[localId] == true
                val disconnected = !isConnected || !readerRunning
                val chunk =
                    if (closedBeforePoll || disconnected) {
                        queue.poll()
                    } else {
                        queue.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                    }
                if (chunk == null) {
                    if (closedBeforePoll || disconnected) break
                    continue
                }
                if (chunk.isNotEmpty()) {
                    output.append(String(chunk, Charsets.UTF_8))
                } else if ((streamClosed[localId] == true || !isConnected || !readerRunning) && queue.isEmpty()) {
                    break
                }
            }
            if (streamClosed[localId] == true) 0 else -1
        } catch (e: Exception) {
            -1
        } finally {
            streamData.remove(localId)
            streamPeerIds.remove(localId)
            streamOpened.remove(localId)
            streamClosed.remove(localId)
            streamOpenLatch.remove(localId)
        }
    }

    /**
     * 执行 shell 命令并把 [input] 写入其 stdin，同步等待命令结束并收集输出（issue #470）。
     *
     * 用途：车机经 TCP ADB 把内嵌 `vd-server.jar` 流式写入手机 shell 私有目录（命令侧
     * `head -c N > tmp` / `cat > tmp`）。实现要点：
     *  - 按协商的 `maxPayload` 分块发送 `A_WRTE`，每块等一个 `A_OKAY` 许可再发下一块（流控）；
     *  - 建流 `A_OKAY` 也会 release 一次许可，发送前先排空；
     *  - 任一等待超时、对端提前 `A_CLSE` 或传输异常均返回 -1（fail-closed，调用方据此判失败）；
     *  - 返回值与 [shell] 同语义：0 = 流正常关闭，-1 = 传输/超时失败（ADB v1 shell 不回传退出码，
     *    调用方必须校验输出里的 marker）。
     */
    @JvmOverloads
    open fun shellWithInput(
        command: String,
        input: ByteArray,
        outputSink: StringBuilder? = null,
        timeoutMs: Long = DEFAULT_INPUT_TIMEOUT_MS,
    ): Int {
        if (!isConnected) return -1
        val localId = nextLocalId()
        val openLatch = java.util.concurrent.CountDownLatch(1)
        streamData[localId] = java.util.concurrent.LinkedBlockingQueue()
        streamOpened[localId] = false
        streamClosed[localId] = false
        streamOpenLatch[localId] = openLatch
        streamOkays[localId] = java.util.concurrent.Semaphore(0)

        return try {
            val openBytes = "shell:$command".toByteArray(Charsets.UTF_8)
            writeRaw(AdbProtocol.encode(AdbProtocol.A_OPEN, localId, 0, openBytes))
            val opened =
                openLatch.await(OPEN_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) &&
                    streamOpened[localId] == true
            if (!opened || !sendInputChunks(localId, input)) {
                -1
            } else {
                val output = outputSink ?: StringBuilder()
                pumpStreamOutput(localId, streamData.getValue(localId), output, System.currentTimeMillis() + timeoutMs)
                if (streamClosed[localId] == true) 0 else -1
            }
        } catch (e: Exception) {
            -1
        } finally {
            cleanupInputShell(localId)
        }
    }

    /** 按协商的 `maxPayload` 分块写 stdin，每块等一个 `A_OKAY` 许可；对端提前关流或超时返回 false。 */
    private fun sendInputChunks(localId: Int, input: ByteArray): Boolean {
        val peerId = streamPeerIds[localId]
        val okSignals = streamOkays[localId]
        if (peerId == null || okSignals == null) return false
        // 建流 A_OKAY 的许可与数据包无关，先排空
        while (okSignals.tryAcquire()) {
            // drain
        }
        var offset = 0
        var ok = streamClosed[localId] != true
        while (ok && offset < input.size) {
            val chunkSize = minOf(maxPayload, input.size - offset)
            val chunk = input.copyOfRange(offset, offset + chunkSize)
            writeRaw(AdbProtocol.encodeWrite(localId, peerId, chunk))
            offset += chunkSize
            ok =
                okSignals.tryAcquire(OKAY_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) &&
                streamClosed[localId] != true
        }
        return ok
    }

    /** 轮询收集 shell 输出直到流关闭、连接断开或超时。 */
    private fun pumpStreamOutput(
        localId: Int,
        queue: java.util.concurrent.BlockingQueue<ByteArray>,
        output: StringBuilder,
        deadline: Long,
    ) {
        while (System.currentTimeMillis() < deadline) {
            val closedBeforePoll = streamClosed[localId] == true
            val disconnected = !isConnected || !readerRunning
            val chunk = pollChunk(queue, closedBeforePoll || disconnected)
            if (chunk == null) {
                if (closedBeforePoll || disconnected) break
            } else if (chunk.isNotEmpty()) {
                output.append(String(chunk, Charsets.UTF_8))
            } else if ((streamClosed[localId] == true || !isConnected || !readerRunning) && queue.isEmpty()) {
                break
            }
        }
    }

    private fun pollChunk(
        queue: java.util.concurrent.BlockingQueue<ByteArray>,
        immediate: Boolean,
    ): ByteArray? =
        if (immediate) {
            queue.poll()
        } else {
            queue.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        }

    private fun cleanupInputShell(localId: Int) {
        streamData.remove(localId)
        streamPeerIds.remove(localId)
        streamOpened.remove(localId)
        streamClosed.remove(localId)
        streamOpenLatch.remove(localId)
        streamOkays.remove(localId)
    }

    /** Start a long-running shell command. Keeps the stream open so the process survives.
     *  Returns the local stream ID if successful, -1 on failure. */
    open fun shellBackground(command: String): Int {
        if (!isConnected) return -1
        val localId = nextLocalId()
        val queue = java.util.concurrent.ArrayBlockingQueue<ByteArray>(64)
        val openLatch = java.util.concurrent.CountDownLatch(1)
        streamData[localId] = queue
        streamOpened[localId] = false
        streamClosed[localId] = false
        streamOpenLatch[localId] = openLatch

        return try {
            val openBytes = "shell:$command".toByteArray(Charsets.UTF_8)
            writeRaw(AdbProtocol.encode(AdbProtocol.A_OPEN, localId, 0, openBytes))

            if (!openLatch.await(10, java.util.concurrent.TimeUnit.SECONDS) || streamOpened[localId] != true) {
                streamData.remove(localId)
                streamPeerIds.remove(localId)
                streamOpened.remove(localId)
                streamClosed.remove(localId)
                streamOpenLatch.remove(localId)
                -1
            } else {
                localId
            }
        } catch (e: Exception) {
            streamData.remove(localId)
            streamPeerIds.remove(localId)
            streamOpened.remove(localId)
            streamClosed.remove(localId)
            streamOpenLatch.remove(localId)
            -1
        }
    }

    /** Fire-and-forget shell command. Returns true if OPEN+OKAY succeeded. */
    open fun shellNoWait(command: String): Boolean = shellBackground(command) >= 0

    override fun close() {
        readerRunning = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        cleanupStreams()
        try {
            readerThread?.interrupt()
        } catch (_: Exception) {
        }
        readerThread = null
    }

    private fun cleanupStreams() {
        for (latch in streamOpenLatch.values) {
            latch.countDown()
        }
        for (key in streamClosed.keys) {
            streamClosed[key] = true
        }
        for (queue in streamData.values) {
            queue.offer(ByteArray(0))
        }
        streamData.clear()
        streamPeerIds.clear()
        streamOpened.clear()
        streamClosed.clear()
        streamOpenLatch.clear()
        streamOkays.clear()
    }

    // -- Message I/O --

    data class AdbMessage(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val data: ByteArray?,
    )

    private fun readMessage(): AdbMessage {
        val inp = socket?.getInputStream() ?: throw IllegalStateException("Not connected")
        return readMessageFrom(inp)
    }

    private val nextLocalId =
        java.util.concurrent.atomic
            .AtomicInteger(1)

    private fun nextLocalId(): Int = nextLocalId.getAndIncrement()

    // -- AUTH (delegated to AdbCrypto; shared with UsbAdbConnection) --

    private fun handleAuth(
        type: Int,
        data: ByteArray,
        keyPair: KeyPair,
    ) {
        // Reply sequencing (sign token first, public key on the second challenge)
        // is shared with UsbAdbConnection via AdbCrypto.buildAuthReply.
        val reply = AdbCrypto.buildAuthReply(type, data, keyPair, authSignatureSent) ?: return
        writeRaw(AdbProtocol.encodeAuth(reply.authType, reply.payload))
        authSignatureSent = true
    }

    private fun writeRaw(data: ByteArray) {
        synchronized(writeLock) {
            val sock = socket ?: return
            val out = sock.getOutputStream()
            out.write(data)
            out.flush()
        }
    }

    // -- Key management (Tcp-specific: PEM storage for Dadb compatibility) --

    companion object {
        // Use same key file name as Dadb and UsbAdbConnection for compatibility
        private const val KEY_FILE = "adbkey"

        /** 建流（A_OPEN → A_OKAY）等待上限，与 [shell] 保持一致。 */
        private const val OPEN_TIMEOUT_MS = 10_000L

        /** 单个 A_WRTE 的 A_OKAY 流控等待上限（对端卡死时 fail-closed）。 */
        private const val OKAY_TIMEOUT_MS = 10_000L

        /** stdin 写完后等命令结束（读满 → sha256sum → mv）的整体预算。 */
        private const val DEFAULT_INPUT_TIMEOUT_MS = 60_000L

        /** SHA-1 fingerprint of a DER-encoded public key (delegates to AdbCrypto). */
        fun fingerprint(der: ByteArray): String = AdbCrypto.fingerprint(der)

        /**
         * Negotiate the max payload from a peer's CNXN banner (pure, injectable).
         * Behavior-identical to the previously inline connect() logic, lifted so
         * it can be unit-tested without a socket.
         */
        internal fun negotiateMaxPayload(cnxnData: ByteArray?): Int {
            var m = AdbProtocol.MAX_PAYLOAD
            if (cnxnData != null && cnxnData.size >= 8) {
                val peerMax = ByteBuffer.wrap(cnxnData).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
                m = minOf(peerMax, AdbProtocol.MAX_PAYLOAD)
            }
            return if (m < 1) AdbProtocol.MAX_PAYLOAD else m
        }

        /**
         * Read + parse one ADB message from [inp] (pure over an InputStream, no
         * socket). Fails fast on bad magic / oversized data_len (parseHeader) and
         * on a payload CRC mismatch. Behavior-identical to the instance
         * readMessage(), which now delegates here.
         */
        internal fun readMessageFrom(inp: java.io.InputStream): AdbMessage {
            val header = readFullyFrom(inp, ByteArray(AdbProtocol.HEADER_SIZE))
            val parsed =
                AdbProtocol.parseHeader(header)
                    ?: throw IOException("Malformed ADB header (bad magic or oversized data_len)")
            val dataLen = parsed[3]
            val dataCrc = parsed[4]
            val data =
                if (dataLen > 0) {
                    val d = readFullyFrom(inp, ByteArray(dataLen))
                    if (AdbProtocol.checksum(d) != dataCrc) {
                        throw IOException("ADB payload CRC mismatch (len=$dataLen)")
                    }
                    d
                } else {
                    null
                }
            return AdbMessage(parsed[0], parsed[1], parsed[2], data)
        }

        private fun readFullyFrom(
            inp: java.io.InputStream,
            buf: ByteArray,
        ): ByteArray {
            var off = 0
            while (off < buf.size) {
                val n = inp.read(buf, off, buf.size - off)
                if (n < 0) throw java.io.EOFException("ADB connection closed")
                off += n
            }
            return buf
        }
    }

    private fun getOrCreateKeyPair(): KeyPair {
        keyDir.mkdirs()
        val privFile = File(keyDir, KEY_FILE)
        val pubFile = File(keyDir, KEY_FILE + ".pub")

        if (privFile.exists() && pubFile.exists()) {
            return try {
                // Keypair load/generate primitives live in AdbCrypto (shared with
                // UsbAdbConnection); only the PEM/DER storage format differs here.
                AdbCrypto.loadKeyPair(readKeyBytes(privFile), readKeyBytes(pubFile))
            } catch (e: Exception) {
                generateAndStore(privFile, pubFile)
            }
        }
        return generateAndStore(privFile, pubFile)
    }

    /** Read key bytes, handling both PEM and DER formats */
    private fun readKeyBytes(file: File): ByteArray {
        val text = file.readText()
        return if (text.startsWith("-----BEGIN")) {
            // PEM format (used by Dadb)
            val b64 =
                text
                    .lines()
                    .filter { !it.startsWith("-----") }
                    .joinToString("")
            android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
        } else {
            file.readBytes()
        }
    }

    private fun generateAndStore(
        privFile: File,
        pubFile: File,
    ): KeyPair {
        val kp = AdbCrypto.generateKeyPair()
        // Save in PEM format (compatible with both PEM-aware and direct readers).
        // Dadb reads PEM; the AdbCrypto auth path only ever uses the in-memory
        // KeyPair, so the on-disk format is chosen for Dadb compatibility.
        saveKey(privFile, kp.private)
        saveKey(pubFile, kp.public)
        return kp
    }

    private fun saveKey(
        file: File,
        key: java.security.Key,
    ) {
        val encoded = key.encoded
        val b64 = android.util.Base64.encodeToString(encoded, android.util.Base64.DEFAULT)
        val pem =
            "-----BEGIN ${if (key is PrivateKey) "RSA PRIVATE" else "PUBLIC"} KEY-----\n" +
                b64 +
                "-----END ${if (key is PrivateKey) "RSA PRIVATE" else "PUBLIC"} KEY-----\n"
        file.writeText(pem)
    }
}
