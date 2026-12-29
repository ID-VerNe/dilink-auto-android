package com.dilinkauto.client

import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import com.dilinkauto.client.ui.ShizukuNav
import com.dilinkauto.protocol.VdProbeResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Manages Shizuku lifecycle and provides shell-level command execution.
 *
 * Uses the Shizuku AIDL interface ([IShizukuService.newProcess])
 * to create processes with shell (UID 2000) privileges.
 */
object ShizukuManager {

    private const val TAG = "ShizukuManager"
    private const val REQUEST_CODE = 0

    /** Shizuku 安装与授权状态的不可变快照，供 Compose 响应式订阅。 */
    data class Status(
        val isInstalled: Boolean = false,
        val isAvailable: Boolean = false,
    )

    private val statusLock = Any()
    private val _status = MutableStateFlow(Status())

    /** 响应式 Shizuku 状态流，由安装检查、权限查询及 Binder/权限监听统一驱动。 */
    val status: StateFlow<Status> = _status.asStateFlow()

    @Volatile
    var isAvailable: Boolean = false
        private set

    @Volatile
    var isInstalled: Boolean = false
        private set

    private var listenersRegistered = false

    @androidx.annotation.VisibleForTesting
    internal var permissionStatusProvider: () -> Boolean = {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }

    /**
     * issue #537 第三代：真实 binder 存活探针接缝。
     * Shizuku 13.x 的 `checkSelfPermission()` 缓存了静态 `permissionGranted`，binder 死亡后仍可能返回已授权，
     * 因此部署就绪判定必须同时探 binder 是否可 ping，不能只看权限缓存。
     */
    @androidx.annotation.VisibleForTesting
    internal var binderAliveProvider: () -> Boolean = {
        probeBinderAlive()
    }

    fun init(context: Context) {
        if (listenersRegistered) return
        listenersRegistered = true

        try {
            Shizuku.addBinderReceivedListener {
                onBinderReceived()
            }

            Shizuku.addBinderDeadListener {
                onBinderDead()
            }

            Shizuku.addRequestPermissionResultListener { code, result ->
                onRequestPermissionResult(code, result)
            }

            refreshInstallStatus(context)
        } catch (e: Exception) {
            Log.w(TAG, "Shizuku init failed: ${e.message}")
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun onBinderReceived() {
        FileLog.i(TAG, "Shizuku binder received")
        checkPermission()
    }

    @androidx.annotation.VisibleForTesting
    internal fun onBinderDead() {
        updateStatus(available = false)
        FileLog.i(TAG, "Shizuku binder dead")
    }

    @androidx.annotation.VisibleForTesting
    internal fun onRequestPermissionResult(code: Int, result: Int) {
        if (code == REQUEST_CODE) {
            val granted = result == PackageManager.PERMISSION_GRANTED
            updateStatus(available = granted)
            FileLog.i(TAG, "Shizuku permission: ${if (granted) "granted" else "denied"}")
        }
    }

    /**
     * Re-query [PackageManager] for [ShizukuNav.SHIZUKU_PACKAGE], update [isInstalled],
     * and refresh permission status when installed without registering duplicate listeners.
     */
    fun refreshInstallStatus(context: Context): Boolean {
        val installed = try {
            context.packageManager.getPackageInfo(ShizukuNav.SHIZUKU_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (e: Exception) {
            Log.w(TAG, "Shizuku install check failed: ${e.message}")
            false
        }
        val available = if (installed) queryPermissionSafely() else false
        updateStatus(installed = installed, available = available)
        return installed
    }

    /** 仅查询授权标志（不探 binder 存活），保留给握手 `useShizuku` 快照与 binder received 回调使用。 */
    fun checkPermission(): Boolean {
        val available = queryPermissionSafely()
        updateStatus(available = available)
        return available
    }

    /** 查询 Shizuku binder 当前是否存在且可 ping；探针异常一律按不可用处理。 */
    fun isBinderAlive(): Boolean = try {
        binderAliveProvider()
    } catch (_: Exception) {
        false
    }

    /**
     * issue #537 第三代：部署链路专用的 Shizuku 就绪判定（binder 存活且已授权）。
     * 结果同步回 [isAvailable]/[status]，避免 `onBinderDead()` 置 false 后又被缓存权限刷回 true。
     */
    fun isDeployReady(): Boolean {
        val ready = isBinderAlive() && queryPermissionSafely()
        updateStatus(available = ready)
        return ready
    }

    private fun probeBinderAlive(): Boolean {
        return try {
            val binder: IBinder = Shizuku.getBinder() ?: return false
            binder.pingBinder()
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Request Shizuku permission. Only call from an Activity context.
     */
    fun requestPermission() {
        if (!isInstalled) return
        if (isAvailable) return
        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                updateStatus(available = true)
                return
            }
            Shizuku.requestPermission(REQUEST_CODE)
        } catch (e: Exception) {
            Log.w(TAG, "Shizuku permission request failed: ${e.message}")
        }
    }

    private fun queryPermissionSafely(): Boolean = try {
        permissionStatusProvider()
    } catch (_: Exception) {
        false
    }

    private fun updateStatus(
        installed: Boolean? = null,
        available: Boolean? = null,
    ) {
        synchronized(statusLock) {
            val nextInstalled = installed ?: isInstalled
            val nextAvailable = available ?: isAvailable
            isInstalled = nextInstalled
            isAvailable = nextAvailable
            _status.value = Status(isInstalled = nextInstalled, isAvailable = nextAvailable)
        }
    }

    private fun getService(): IShizukuService? {
        return try {
            val binder: IBinder = Shizuku.getBinder()
                ?: return null
            if (!binder.pingBinder()) return null
            IShizukuService.Stub.asInterface(binder)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * stdout and stderr of one executed command, kept separate (audit A-M6).
     *
     * The previous single merged string made [probeVdServer] decide
     * ALIVE/GONE from text that could equally well have come from stderr —
     * a failed probe that merely printed something read as "alive".
     */
    data class ExecResult(val stdout: String, val stderr: String)

    /**
     * Execute a shell command and return stdout + stderr as an [ExecResult].
     * Blocks until the command completes (or the 30s deadline expires).
     * Returns null when Shizuku is unavailable, the binder is dead, or the
     * call itself fails.
     */
    fun execAndWait(command: String): ExecResult? {
        if (!isAvailable) return null
        var stdoutFd: android.os.ParcelFileDescriptor? = null
        var stderrFd: android.os.ParcelFileDescriptor? = null
        var process: IRemoteProcess? = null
        var completed = false
        return try {
            val service = getService() ?: return null
            process = service.newProcess(arrayOf("sh", "-c", command), null, null)

            // Duplicate FDs — ParcelFileDescriptors from binder transactions
            // can become invalid (EBADF) when the original is garbage collected.
            // IRemoteProcess.getInputStream/getErrorStream return fresh PFDs each
            // call, so dup+close is unnecessary; just hold the references and close
            // them in finally.
            stdoutFd = process.inputStream
            stderrFd = process.errorStream
            // Local non-null aliases for the drain threads: the nullable
            // vars exist only so the finally block can close whatever was
            // actually obtained before an exception.
            val outFd = stdoutFd!!
            val errFd = stderrFd!!

            // Drain stderr on a helper thread so a process that writes more
            // than the pipe buffer to stderr (64KB) can't deadlock on a full pipe
            // while we are still blocked reading stdout.
            //
            // On exit the thread offers its *fully collected* text as a
            // sentinel to this queue (audit A-M6): the caller reads the
            // buffer only after the sentinel arrives, so it can never observe
            // a half-appended StringBuilder, and the FDs are closed only
            // after the drain had its chance to finish — closing earlier
            // could EBADF the reader mid-append.
            val stderrDone = LinkedBlockingQueue<String>()
            val drainThread = Thread({
                val buf = StringBuilder()
                try {
                    FileInputStream(errFd.fileDescriptor).bufferedReader().use { reader ->
                        val c = CharArray(4096)
                        while (true) {
                            val n = reader.read(c)
                            if (n < 0) break
                            buf.append(c, 0, n)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    stderrDone.offer(buf.toString())
                }
            }, "ShizukuStderr").apply { isDaemon = true }
            drainThread.start()

            val stdout = try {
                FileInputStream(outFd.fileDescriptor).bufferedReader().use { it.readText() }
            } catch (_: Exception) {
                ""
            }

            // Cap waitFor so a hung command can't block the caller indefinitely.
            // IRemoteProcess.waitForTimeout returns true if the process exited
            // within the timeout; fall back to destroy() if it did not.
            completed = waitForWithDeadline(process, 30_000L)
            // Bounded wait for the drain sentinel: a reader wedged in a native
            // read (EBADF on a GC'd PFD) must not block the caller forever.
            // On timeout the collected text stays empty rather than torn.
            val stderr = stderrDone.poll(2_000, TimeUnit.MILLISECONDS) ?: ""

            if (!completed) {
                FileLog.w(TAG, "Shizuku exec timed out: $command")
            }
            ExecResult(stdout, stderr)
        } catch (e: Exception) {
            FileLog.w(TAG, "Shizuku exec failed: ${e.message}")
            null
        } finally {
            // FD close happens here — after the drain sentinel was waited for
            // (A-M6) — so the stderr reader can never lose its descriptor
            // mid-append. Each close is best-effort: a dead PFD must not mask
            // the command's real result.
            try {
                stdoutFd?.close()
            } catch (_: Exception) {}
            try {
                stderrFd?.close()
            } catch (_: Exception) {}
            if (!completed) {
                process?.let { p ->
                    try {
                        p.destroy()
                    } catch (_: Exception) {}
                }
            }
        }
    }

    /** Wait for the remote process with a deadline. Returns true if it exited. */
    private fun waitForWithDeadline(process: IRemoteProcess, deadlineMs: Long): Boolean = try {
        process.waitForTimeout(deadlineMs, java.util.concurrent.TimeUnit.MILLISECONDS.name)
    } catch (_: Exception) {
        false
    }

    /** 后台线程排空子进程 stdout，结束后把全文 offer 给调用方（避免 stdout 满管道阻塞子进程）。 */
    private fun drainStdoutAsync(outFd: android.os.ParcelFileDescriptor): LinkedBlockingQueue<String> {
        val stdoutDone = LinkedBlockingQueue<String>()
        Thread({
            val text = try {
                FileInputStream(outFd.fileDescriptor).bufferedReader().use { it.readText() }
            } catch (_: Exception) {
                ""
            }
            stdoutDone.offer(text)
        }, "ShizukuStageStdout").apply {
            isDaemon = true
            start()
        }
        return stdoutDone
    }

    /**
     * Copy a local file to a destination path using Shizuku shell STDIN pipe.
     *
     * Restored for phone self-update (issue #391): the app's own filesDir is
     * not readable by the shell UID, so staging `update.apk` into
     * `/data/local/tmp` for `pm install` needs the shell process to write
     * what the app streams into its stdin. Mirrors [execAndWait]'s deadline
     * and FD-handling discipline: hold the ParcelFileDescriptor reference,
     * close it before waiting for exit (idempotently again in `finally`), and
     * cap the wait at 30s so a stalled `head` cannot block the caller forever.
     *
     * issue #523：写入端改用 `head -c <len>` 而不是 `cat`，且在等待进程退出前显式关闭
     * stdin 的 ParcelFileDescriptor —— `FileOutputStream(fd.fileDescriptor).use {}` 在
     * Android 上不拥有 fd（`isFdOwner=false`），不会关闭管道写端；旧实现把 PFD 关闭推迟到
     * `finally`，`cat` 等不到 EOF 只能等满 30s 超时并被误判失败。
     */
    fun copyToFile(source: File, destinationPath: String): Boolean {
        if (!isAvailable) return false
        val exactBytes = source.length()
        if (exactBytes <= 0L) {
            FileLog.w(TAG, "copyToFile rejected invalid source size: $exactBytes")
            return false
        }
        val command = try {
            com.dilinkauto.protocol.VdDeploy.writeFileFromStdinCommand(destinationPath, exactBytes)
        } catch (e: Exception) {
            FileLog.w(TAG, "copyToFile rejected invalid arguments: ${e.message}")
            return false
        }
        return try {
            val service = getService() ?: return false
            val process = service.newProcess(arrayOf("sh", "-c", command), null, null)
            val stdinFd = process.outputStream
            var completed = false
            try {
                FileOutputStream(stdinFd.fileDescriptor).use { out ->
                    source.inputStream().use { it.copyTo(out) }
                }
                // issue #523：必须在等待进程退出之前显式关闭 PFD，让 head 读到 EOF；
                // `use {}` 只关包装流，不关底层的 ParcelFileDescriptor。
                try {
                    stdinFd.close()
                } catch (_: Exception) {}
                completed = waitForWithDeadline(process, 30_000L)
            } finally {
                try {
                    stdinFd.close()
                } catch (_: Exception) {}
                if (!completed) {
                    try {
                        process.destroy()
                    } catch (_: Exception) {}
                }
            }
            completed
        } catch (e: Exception) {
            FileLog.w(TAG, "copyToFile via Shizuku failed: ${e.message}")
            false
        }
    }

    /**
     * 通过 Shizuku shell 的 STDIN 管道将本地可信 JAR 原子暂存到 shell 私有目录
     * （0700 目录 / 0600 文件 / 临时文件校验 SHA-256 后原子 `mv`）。
     *
     * 仅在进程按时退出且 stdout 明确输出 [com.dilinkauto.protocol.VdDeploy.STAGE_OK_MARKER]
     * 时返回 true，任意异常/超时/摘要不匹配均 fail-closed 返回 false。
     *
     * issue #523：必须按 [source] 字节数生成 `head -c N` 并在等待进程退出前显式关闭
     * stdin 的 ParcelFileDescriptor；旧的 `cat` + `finally` 才关 PFD 会永远等不到 EOF，
     * 握手后 30s 超时必失败。
     */
    fun stageJarFile(
        source: File,
        expectedSha256: String,
        destinationPath: String = com.dilinkauto.protocol.VdDeploy.JAR_PATH,
    ): Boolean {
        if (!isAvailable) return false
        val exactBytes = source.length()
        if (exactBytes <= 0L || exactBytes > Int.MAX_VALUE) {
            FileLog.e(TAG, "stageJarFile rejected invalid source size: $exactBytes")
            return false
        }
        val command = try {
            com.dilinkauto.protocol.VdDeploy.stageJarFromStdinCommand(
                expectedSha256,
                destinationPath,
                exactBytes = exactBytes.toInt(),
            )
        } catch (e: Exception) {
            FileLog.e(TAG, "stageJarFile rejected invalid staging arguments: ${e.message}")
            return false
        }
        var stdinFd: android.os.ParcelFileDescriptor? = null
        var stdoutFd: android.os.ParcelFileDescriptor? = null
        var process: IRemoteProcess? = null
        var completed = false
        return try {
            val service = getService() ?: return false
            process = service.newProcess(arrayOf("sh", "-c", command), null, null)
            stdinFd = process.outputStream
            stdoutFd = process.inputStream
            val stdoutDone = drainStdoutAsync(stdoutFd!!)

            FileOutputStream(stdinFd!!.fileDescriptor).use { out ->
                source.inputStream().use { it.copyTo(out) }
            }
            // issue #523：Android 的 FileOutputStream(FileDescriptor) 不拥有 fd
            // （isFdOwner=false），上面的 use{} 不会关闭 Shizuku 的管道写端；必须在这里
            // 显式关闭 PFD 释放写端，而不是拖到 30s 超时后的 finally。
            stdinFd?.close()
            stdinFd = null
            completed = waitForWithDeadline(process, 30_000L)
            val stdout = stdoutDone.poll(2_000, TimeUnit.MILLISECONDS) ?: ""
            completed && stdout.trim().endsWith(com.dilinkauto.protocol.VdDeploy.STAGE_OK_MARKER)
        } catch (e: Exception) {
            FileLog.w(TAG, "stageJarFile via Shizuku failed: ${e.message}")
            false
        } finally {
            try {
                stdinFd?.close()
            } catch (_: Exception) {}
            try {
                stdoutFd?.close()
            } catch (_: Exception) {}
            if (!completed) {
                try {
                    process?.destroy()
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * 在 Shizuku 特权 shell 内校验目标 JAR 的 SHA-256 摘要，不匹配或不可读时返回 false。
     */
    fun verifyJarSha256(
        expectedSha256: String,
        jarPath: String = com.dilinkauto.protocol.VdDeploy.JAR_PATH,
    ): Boolean {
        if (!isAvailable) return false
        val command = try {
            com.dilinkauto.protocol.VdDeploy.verifyJarSha256Command(expectedSha256, jarPath)
        } catch (e: Exception) {
            FileLog.e(TAG, "verifyJarSha256 rejected invalid arguments: ${e.message}")
            return false
        }
        val result = execAndWait(command) ?: return false
        return result.stdout.trim().endsWith(com.dilinkauto.protocol.VdDeploy.VERIFY_OK_MARKER)
    }

    /**
     * Execute a shell command in the background (fire and forget).
     *
     * The command is wrapped as `sh -c "<cmd>"` and the caller is expected to
     * include its own `&` (the vd-server deploy path builds `setsid ...
     * >>log 2>&1 &` via [com.dilinkauto.protocol.VdDeploy.commandLine] with
     * background=true). We do NOT strip a trailing `&` and re-add one: that
     * earlier form turned `setsid app_process ... &` into `setsid app_process
     * ... & &`, a syntax error in some shells, and stripped a `&` the
     * caller deliberately placed. Passing the command through verbatim lets
     * the caller control backgrounding semantics (setsid, nohup, etc.).
     *
     * @return true when the process was handed to Shizuku, false when Shizuku
     *   is unavailable, the binder is dead, or newProcess threw. Callers must
     *   treat false as "the engine never launched" (audit A-M7: this used to
     *   be Unit, so every caller — including
     *   [com.dilinkauto.client.service.ConnectionService]'s
     *   `VdDeployExecutor.launch` — reported an unconditional success and the
     *   operator only learned of the failure from the 60s accept timeout).
     */
    fun execBackground(command: String): Boolean {
        if (!isAvailable) return false
        return try {
            val service = getService() ?: return false
            service.newProcess(arrayOf("sh", "-c", command.trim()), null, null)
            true
        } catch (e: Exception) {
            FileLog.w(TAG, "Shizuku execBackground failed: ${e.message}")
            false
        }
    }

    /**
     * One liveness probe of the vd-server engine, in the output form
     * ([com.dilinkauto.protocol.VdDeploy.PROBE_COMMAND]) — Shizuku's
     * `execAndWait` exposes stdout but not the exit code, so this is the
     * Shizuku-side counterpart of the car/desktop exit-code probe.
     *
     * Returns [VdProbeResult.UNKNOWN] when Shizuku is unavailable or the probe
     * itself fails; the deploy sequence treats that as "accept the exit" so a
     * dead transport never stalls deployment. The convergence rules (two
     * consecutive GONE) live in [com.dilinkauto.protocol.vdAwaitExit] — this
     * class intentionally does not implement its own wait loop anymore.
     */
    fun probeVdServer(): VdProbeResult {
        if (!isAvailable) return VdProbeResult.UNKNOWN
        val result = try {
            execAndWait(com.dilinkauto.protocol.VdDeploy.PROBE_COMMAND)
        } catch (_: Exception) {
            null
        } ?: return VdProbeResult.UNKNOWN
        // stdout only: the probe echoes Y/N to stdout and redirects pkill's
        // own stderr inside the command, so deciding from stderr text would
        // report ALIVE for a probe that merely failed loudly (audit A-M6).
        return if (result.stdout.trim().endsWith("Y")) VdProbeResult.ALIVE else VdProbeResult.GONE
    }
}
