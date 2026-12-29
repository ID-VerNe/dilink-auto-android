package com.dilinkauto.vdserver

/**
 * 统一收尾任务搬迁结果：包含全部任务是否完成搬迁/resize，以及最新一份 `dumpsys activity activities` 快照
 * （供 `DISPLAY_SNAPSHOT` 直接复用，避免重复 fork 子进程）。
 */
internal data class TeardownRelocationResult(
    val completed: Boolean,
    val latestActivitiesDump: String?,
)

/**
 * 收尾期统一任务搬迁与诊断辅助器，由 [CarCommandRouter] 调用。
 */
internal object TeardownTaskRelocator {

    private const val MIN_MOVE_STACK_API = 29
    private const val NANOS_PER_MS = 1_000_000L

    private data class MovableTeardownTasks(
        val topTaskId: Int?,
        val topComponent: String?,
        val otherTasks: List<Int>,
    ) {
        val allTasks: List<Int> = buildList {
            if (topTaskId != null) add(topTaskId)
            addAll(otherTasks)
        }
    }

    internal data class Hooks(
        val selfPackage: String,
        val settleDelayMs: Long,
        val exec: (String) -> Unit,
        val execOut: (String) -> String?,
        val sdkInt: () -> Int,
        val sleepMs: (Long) -> Unit,
        val nanoTime: () -> Long,
        val shouldSkipTopApp: (String?, String?, Boolean) -> Boolean,
        val fillTask: (Int, Int, Pair<Int, Int>?) -> Unit,
        val logTaskConfig: (String?, Int, Int) -> Unit,
    )

    private class Session(
        val fromDisplay: Int,
        val toDisplay: Int,
        val budgetMs: Long,
        val onPending: (List<Int>) -> Unit,
        val hooks: Hooks,
    ) {
        private val startedAt = hooks.nanoTime()
        fun elapsedMs(): Long = (hooks.nanoTime() - startedAt) / NANOS_PER_MS
    }

    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    fun relocate(
        fromDisplay: Int,
        toDisplay: Int,
        budgetMs: Long,
        onPending: (List<Int>) -> Unit,
        hooks: Hooks,
    ): TeardownRelocationResult {
        if (fromDisplay < 0 || toDisplay < 0 || fromDisplay == toDisplay) {
            onPending(emptyList())
            return TeardownRelocationResult(completed = true, latestActivitiesDump = null)
        }
        val session = Session(fromDisplay, toDisplay, budgetMs, onPending, hooks)
        val api = hooks.sdkInt()
        if (api < MIN_MOVE_STACK_API) {
            PipeLog.log("relocateVirtualDisplayTasks: skipping, am display move-stack requires API 29 (current $api)")
            onPending(emptyList())
            return TeardownRelocationResult(completed = true, latestActivitiesDump = null)
        }
        return try {
            val dump = hooks.execOut("dumpsys activity activities 2>/dev/null")
                ?: return TeardownRelocationResult(completed = false, latestActivitiesDump = null)
            relocateFromDump(session, dump)
        } catch (e: Exception) {
            PipeLog.err("[teardown-move-all] failed: ${e.message}")
            onPending(emptyList())
            TeardownRelocationResult(completed = false, latestActivitiesDump = null)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun logTaskConfig(dump: String?, taskId: Int, toDisplay: Int) {
        try {
            val block = findTargetTaskBlock(dump, taskId, toDisplay)
            val display = if (block != null) toDisplay.toString() else "<unknown>"
            val bounds = block?.let { ActivityDumpParser.extractBounds(it) } ?: "<unknown>"
            val compat = block?.let { ActivityDumpParser.extractCompat(it) } ?: "<unknown>"
            val windowMode = block?.let { ActivityDumpParser.extractWindowMode(it) } ?: "<unknown>"
            val density = block?.let { ActivityDumpParser.extractDensity(it) } ?: "<unknown>"
            PipeLog.log(
                "[teardown-move] task=$taskId moved-to=$toDisplay displayId=$display " +
                    "bounds=$bounds compat=$compat windowMode=$windowMode densityDpi=$density",
            )
        } catch (e: Exception) {
            PipeLog.err("[teardown-move] task=$taskId probe failed: ${e.message}")
        }
    }

    private fun findTargetTaskBlock(dump: String?, taskId: Int, toDisplay: Int): String? =
        dump?.let { text ->
            val located = ActivityDumpParser.findTaskSection(text, taskId)
            when {
                located == null -> null
                located.first == toDisplay -> ActivityDumpParser.taskBlock(located.second, taskId)
                else -> ActivityDumpParser.displaySection(text, toDisplay)
                    ?.let { ActivityDumpParser.taskBlock(it, taskId) }
            }
        }

    @Suppress("TooGenericExceptionCaught")
    fun logDisplaySnapshot(
        vdDisplayId: Int,
        activitiesDump: String?,
        execOut: (String) -> String?,
    ) {
        try {
            val windowDump = execOut("dumpsys window displays 2>/dev/null")
            val zero = ActivityDumpParser.displayZeroConfig(windowDump)
            val resolvedActivitiesDump = activitiesDump ?: execOut("dumpsys activity activities 2>/dev/null")
            val residual = if (vdDisplayId >= 0) {
                ActivityDumpParser.tasksInDisplay(resolvedActivitiesDump, vdDisplayId)
            } else {
                emptyList()
            }
            PipeLog.log(
                "[teardown-display] display#0 init=${zero?.first ?: "<unknown>"} cur=${zero?.second ?: "<unknown>"} " +
                    "vd=$vdDisplayId residualTasks=${residual.joinToString(prefix = "[", postfix = "]")}",
            )
        } catch (e: Exception) {
            PipeLog.err("[teardown-display] probe failed: ${e.message}")
        }
    }

    @Suppress("ReturnCount")
    private fun relocateFromDump(session: Session, dump: String): TeardownRelocationResult {
        val plan = collectMovableTasks(session, dump)
        val tasks = plan.allTasks
        if (tasks.isEmpty()) {
            PipeLog.log("[teardown-move-all] display=${session.fromDisplay} has no movable tasks, nothing to move")
            session.onPending(emptyList())
            return TeardownRelocationResult(completed = true, latestActivitiesDump = dump)
        }
        issueMoves(session, plan)
        if (session.elapsedMs() > session.budgetMs) {
            return bail(session, "move", tasks, dump)
        }
        session.hooks.sleepMs(session.hooks.settleDelayMs)
        if (session.elapsedMs() > session.budgetMs) {
            return bail(session, "settle", tasks, dump)
        }
        val dims = ActivityDumpParser.parseWmSize(session.hooks.execOut("wm size -d ${session.toDisplay} 2>/dev/null"))
        val resized = mutableListOf<Int>()
        for (taskId in tasks) {
            if (session.elapsedMs() > session.budgetMs) {
                val pending = tasks.filterNot { it in resized }
                return bail(session, "resize", pending, dump)
            }
            session.hooks.fillTask(taskId, session.toDisplay, dims)
            resized += taskId
        }
        val after = session.hooks.execOut("dumpsys activity activities 2>/dev/null")
        for (taskId in tasks) session.hooks.logTaskConfig(after, taskId, session.toDisplay)
        session.onPending(emptyList())
        return TeardownRelocationResult(completed = true, latestActivitiesDump = after ?: dump)
    }

    private fun collectMovableTasks(session: Session, dump: String): MovableTeardownTasks {
        val section = ActivityDumpParser.displaySection(dump, session.fromDisplay)
        val homeIds = section?.let { ActivityDumpParser.homeTaskIds(it) }.orEmpty()
        val candidates = section?.let { ActivityDumpParser.rootTaskIds(it) }.orEmpty()
        val displayOf = ActivityDumpParser.taskDisplays(dump)

        val match = section?.let { ActivityDumpParser.TOP_ACTIVITY_RE.find(it) }
        val topComponent = match?.groupValues?.get(1)
        val rawTopTaskId = match?.groupValues?.get(2)
        val isSelf = topComponent != null && topComponent.startsWith("${session.hooks.selfPackage}/")
        val parsedTopId = if (!session.hooks.shouldSkipTopApp(topComponent, rawTopTaskId, isSelf)) {
            rawTopTaskId?.toIntOrNull()?.takeIf { it !in homeIds && displayOf[it] != session.toDisplay }
        } else {
            PipeLog.log(
                "moveTopApp: nothing to move (top=${topComponent ?: "<none>"}, " +
                    "task=${rawTopTaskId ?: "-"}, self=$isSelf)",
            )
            null
        }

        val otherTasks = candidates.filterNot {
            it in homeIds || it == parsedTopId || displayOf[it] == session.toDisplay
        }
        val movableSet = buildSet {
            if (parsedTopId != null) add(parsedTopId)
            addAll(otherTasks)
        }
        val skipped = candidates.filter { it !in movableSet }
        if (skipped.isNotEmpty()) {
            PipeLog.log(
                "[teardown-move-all] skipping tasks=${skipped.joinToString(prefix = "[", postfix = "]")} " +
                    "home=${homeIds.joinToString(prefix = "[", postfix = "]")} " +
                    "alreadyMoved=${setOfNotNull(parsedTopId).joinToString(prefix = "[", postfix = "]")}",
            )
        }
        return MovableTeardownTasks(
            topTaskId = parsedTopId,
            topComponent = topComponent,
            otherTasks = otherTasks,
        )
    }

    private fun issueMoves(session: Session, plan: MovableTeardownTasks) {
        if (plan.topTaskId != null) {
            PipeLog.log(
                "Moving app ${plan.topComponent} (Task ${plan.topTaskId}) from display " +
                    "${session.fromDisplay} to ${session.toDisplay}",
            )
            session.hooks.exec("am display move-stack ${plan.topTaskId} ${session.toDisplay}")
        }
        if (plan.otherTasks.isNotEmpty()) {
            PipeLog.log(
                "[teardown-move-all] from=${session.fromDisplay} to=${session.toDisplay} tasks=" +
                    plan.otherTasks.joinToString(prefix = "[", postfix = "]"),
            )
            for (taskId in plan.otherTasks) {
                session.hooks.exec("am display move-stack $taskId ${session.toDisplay}")
                PipeLog.log("[teardown-move-all] move task=$taskId")
            }
        }
    }

    private fun bail(
        session: Session,
        stage: String,
        pending: List<Int>,
        latestDump: String?,
    ): TeardownRelocationResult {
        PipeLog.err(
            "[teardown-move-all] budget exceeded at $stage (${session.elapsedMs()}ms > ${session.budgetMs}ms) — " +
                "remainingTasks=${pending.joinToString(prefix = "[", postfix = "]")}",
        )
        session.onPending(pending)
        return TeardownRelocationResult(completed = false, latestActivitiesDump = latestDump)
    }
}
