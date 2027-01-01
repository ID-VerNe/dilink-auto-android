plugins {
    id("com.android.application") version "8.2.2" apply false
    id("com.android.library") version "8.2.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.22" apply false
    id("org.jetbrains.kotlin.jvm") version "1.9.22" apply false
    // Compose Desktop（JetBrains 版，仅 :app-desktop 使用）。1.6.2 对应 Kotlin 1.9.22。
    id("org.jetbrains.compose") version "1.6.2" apply false
    // 静态分析与代码格式门禁（全 6 个模块统一应用）：
    // Detekt 1.23.5 基于 Kotlin 1.9.22 构建，Spotless 6.25.0 兼容 Gradle 8.7。
    id("io.gitlab.arturbosch.detekt") version "1.23.5" apply false
    id("com.diffplug.spotless") version "6.25.0" apply false
}

// Build revision: <short sha>[-dirty] — computed once here at root
// configuration so app-client 与 vd-server 两边的 BuildConfig.BUILD_REVISION
// 同源（见 issue #8）。纯 JDK ProcessBuilder，与 Gradle API 版本无关；
// 无 git 时回退 "unknown"，构建照常进行，日志只会显示 +gunknown。
extra["buildRevision"] = try {
    fun runGit(vararg cmd: String): String =
        ProcessBuilder(*cmd).redirectErrorStream(true).start()
            .inputStream.bufferedReader().readText().trim()
    val sha = runGit("git", "rev-parse", "--short", "HEAD")
    val dirty = runGit("git", "status", "--porcelain")
    sha + if (dirty.isNotEmpty()) "-dirty" else ""
} catch (_: Exception) {
    "unknown"
}

// 版本号单点在根工程算出，app-client / app-server / vd-server 共用（issue #224）。
//
// 版本号形态是**日期-时间**：`app.versionName=20261117-2202`（YYYYMMDD-HHMM）。
// 每次有空就发一版，语义化版本号的 +1 没有信息量，日期时间能直接读出这包是哪天哪一轮。
//
// Android 的 versionCode 仍是单调递增 int（降级会被 `pm install -r` 拒绝），由 versionName
// **派生**而不是手填：`20261117-2202` → `26111722`（YYMMDDHH）。这样改一个日期就够，
// 不会出现「包换了、code 忘了 +1、车机装不上」。
// 同一小时内多次构建得到同一个 code —— `pm install -r` 允许同 code 覆盖安装，符合日常迭代。
//
// 兼容：`app.versionName` 不是日期格式时（如历史的 `1.0.3`），回退读 `app.versionCode`，
// 老分支与老构建脚本不受影响；两者都拿不到时直接失败，不产出没有版本号的包。
run {
    fun prop(key: String): String? =
        (project.findProperty(key) as String?)?.trim()?.takeIf { it.isNotEmpty() }

    val rawName = prop("app.versionName")
        ?: throw GradleException(
            "未解析到 app.versionName：gradle.properties 本地默认值与 CI -Papp.versionName " +
                "注入均缺失（issue #224 派生规则；issue #390 起发版由 CI 计算注入）"
        )

    // YYYYMMDD-HHMM 共 12 位数字 + 1 个连字符
    val digits = rawName.filter { it.isDigit() }
    val isDateVersion = Regex("""^\d{8}-\d{4}$""").matches(rawName)
    if (isDateVersion && digits.length == 12) {
        // YYMMDD + HH：丢掉世纪位与分钟位，得到 8 位十进制。
        // 2100 年前恒小于 Int.MAX_VALUE（2147483647），不会溢出。
        val derived = (digits.substring(2, 8) + digits.substring(8, 10)).toInt()
        extra["appVersionName"] = rawName
        extra["appVersionCode"] = derived
        logger.lifecycle("[version] $rawName → versionCode $derived（由日期派生）")
    } else {
        val legacyCode = prop("app.versionCode")?.toIntOrNull()
            ?: throw GradleException(
                "app.versionName=$rawName 不是日期-时间格式（YYYYMMDD-HHMM），" +
                    "且 gradle.properties 没有可用的 app.versionCode（issue #224）"
            )
        extra["appVersionName"] = rawName
        extra["appVersionCode"] = legacyCode
        logger.lifecycle("[version] $rawName → versionCode $legacyCode（非日期格式，读 app.versionCode）")
    }
}

// 全 6 个模块统一接入 Detekt（静态分析 + 基线）与 Spotless（ktlint 格式化 + ratchetFrom）。
subprojects {
    apply(plugin = "io.gitlab.arturbosch.detekt")
    apply(plugin = "com.diffplug.spotless")

    extensions.configure<io.gitlab.arturbosch.detekt.extensions.DetektExtension> {
        buildUponDefaultConfig = true
        allRules = false
        config.setFrom(rootProject.files("config/detekt/detekt.yml"))
        baseline = file("$projectDir/detekt-baseline.xml")
        parallel = true
    }

    tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
        jvmTarget = "17"
    }

    tasks.withType<io.gitlab.arturbosch.detekt.DetektCreateBaselineTask>().configureEach {
        jvmTarget = "17"
    }

    // 生成临时 Detekt 基线到 build 目录，用于校验仓内 detekt-baseline.xml 是否残留过期项。
    tasks.register<io.gitlab.arturbosch.detekt.DetektCreateBaselineTask>("detektBaselineDriftGenerate") {
        description = "Generates a fresh Detekt baseline into build/tmp for drift checking."
        jvmTarget = "17"
        buildUponDefaultConfig.set(true)
        allRules.set(false)
        parallel.set(true)
        config.setFrom(rootProject.files("config/detekt/detekt.yml"))
        baseline.set(layout.buildDirectory.file("tmp/detekt-baseline-drift/detekt-baseline.xml"))
        setSource(project.extensions.getByType<io.gitlab.arturbosch.detekt.extensions.DetektExtension>().source)
        doFirst {
            baseline.get().asFile.parentFile.mkdirs()
        }
    }

    extensions.configure<com.diffplug.gradle.spotless.SpotlessExtension> {
        // 仅校验相对 origin/main 发生变更或新增的 Kotlin 文件，避免存量文件在特性分支产生无关 diff。
        ratchetFrom("origin/main")
        kotlin {
            target("src/**/*.kt")
            ktlint("1.3.1")
                .setEditorConfigPath(rootProject.file(".editorconfig"))
                .editorConfigOverride(
                    mapOf("ktlint_function_naming_ignore_when_annotated_with" to "Composable"),
                )
        }
    }
}

// 静态分析基线漂移门禁（Detekt）：对比仓内 detekt-baseline.xml 与当前源码现算基线，
// 仅拦截已修复却仍滞留在基线里的过期条目，避免已清零告警复发时被旧基线静默吞掉。
tasks.register("checkDetektBaselineDrift") {
    group = "verification"
    description = "Fails if any module detekt-baseline.xml contains stale entries."
    dependsOn(subprojects.map { "${it.path}:detektBaselineDriftGenerate" })

    doLast {
        fun readBaselineIds(xmlFile: File): List<String> {
            if (!xmlFile.isFile) return emptyList()
            val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            val doc = factory.newDocumentBuilder().parse(xmlFile)
            val nodes = doc.getElementsByTagName("ID")
            return (0 until nodes.length).map { nodes.item(it).textContent }
        }

        val failures = mutableListOf<String>()
        subprojects.sortedBy { it.path }.forEach { sub ->
            val checkedIn = sub.file("detekt-baseline.xml")
            if (!checkedIn.isFile) return@forEach
            val fresh = sub.layout.buildDirectory.file("tmp/detekt-baseline-drift/detekt-baseline.xml").get().asFile
            val checkedInIds = readBaselineIds(checkedIn)
            val freshCounts = readBaselineIds(fresh).groupingBy { it }.eachCount().toMutableMap()
            val stale = mutableListOf<String>()
            for (id in checkedInIds) {
                val remaining = freshCounts[id] ?: 0
                if (remaining > 0) {
                    freshCounts[id] = remaining - 1
                } else {
                    stale.add(id)
                }
            }
            if (stale.isNotEmpty()) {
                val preview = stale.take(10).joinToString("\n") { "    - $it" }
                val more = if (stale.size > 10) "\n    ... and ${stale.size - 10} more" else ""
                val noun = if (stale.size == 1) "entry" else "entries"
                failures.add("${sub.name}/detekt-baseline.xml has ${stale.size} stale $noun:\n$preview$more")
            }
        }
        if (failures.isNotEmpty()) {
            throw GradleException(
                "Detekt baseline drift detected (stale suppressions remain in checked-in baselines):\n\n" +
                    failures.joinToString("\n\n") +
                    "\n\nRun `./gradlew detektBaseline` (or `.\\gradlew.bat detektBaseline`) to prune stale entries.",
            )
        }
        logger.lifecycle("[baseline-drift] All module detekt-baseline.xml files are up to date (0 stale entries).")
    }
}

// 静态分析基线漂移门禁（Android Lint）：检查配置了 lint-baseline.xml 的模块（app-server / vd-server）
// 在 lintDebug 报告中是否存在未匹配的基线条目；排除上游依赖版本波动引起的 GradleDependency，
// 保证 CI 结果确定性。
tasks.register("checkAndroidLintBaselineDrift") {
    group = "verification"
    description = "Fails if Android Lint reports unmatched baseline entries (excluding GradleDependency)."
    val baselinedModules = listOf(":app-server", ":vd-server")
    val ignoredUnmatchedTypes = setOf("GradleDependency")
    dependsOn(baselinedModules.map { "$it:lintDebug" })

    doLast {
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val unmatchedTypeRegex = Regex("""Unmatched issue types:\s*(.+)$""")
        val failures = mutableListOf<String>()

        baselinedModules.forEach { modulePath ->
            val sub = project(modulePath)
            val reportFile = sub.layout.buildDirectory.file("reports/lint-results-debug.xml").get().asFile
            if (!reportFile.isFile) {
                throw GradleException(
                    "Missing Android Lint XML report at ${reportFile.path}. " +
                        "Run `$modulePath:lintDebug` first.",
                )
            }
            val doc = factory.newDocumentBuilder().parse(reportFile)
            val issues = doc.getElementsByTagName("issue")
            for (i in 0 until issues.length) {
                val elem = issues.item(i) as? org.w3c.dom.Element ?: continue
                val id = elem.getAttribute("id")
                if (id != "LintBaseline" && id != "LintBaselineFixed") continue
                val message = elem.getAttribute("message").trim()
                if (id != "LintBaselineFixed" && !message.contains("not found in the project")) {
                    continue
                }
                val match = unmatchedTypeRegex.find(message)
                val unmatchedTypes = match?.groupValues?.get(1)
                    ?.split(",")
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty()
                val actionableTypes = unmatchedTypes.filterNot { it in ignoredUnmatchedTypes }
                if (unmatchedTypes.isEmpty() || actionableTypes.isNotEmpty()) {
                    val summary = if (actionableTypes.isNotEmpty()) actionableTypes.joinToString(", ") else message
                    failures.add(
                        "${sub.name}/lint-baseline.xml has unmatched Android Lint baseline entries: $summary\n" +
                            "  Report detail: $message",
                    )
                }
            }
        }

        if (failures.isNotEmpty()) {
            throw GradleException(
                "Android Lint baseline drift detected:\n\n" +
                    failures.joinToString("\n\n") +
                    "\n\nPrune resolved entries from the module's lint-baseline.xml (do not absorb new unbaselined warnings).",
            )
        }
        logger.lifecycle("[baseline-drift] All Android Lint baselines (app-server, vd-server) have 0 actionable unmatched entries.")
    }
}
