import java.io.FileOutputStream
import java.net.URLClassLoader
import java.time.LocalDateTime
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// issue #178：BuildConfig 的字段是 Java 编译期常量（`static final String`），Kotlin 会把
// 版本串折叠进调用点（`PipelineServer$Companion` 的常量池）。一旦该依赖类没有随
// BuildConfig 重编，运行期就会一直打印旧版本串。这里改为生成一个 Kotlin object：
// 普通 `val`（非 `const val`）在调用点是运行期 getstatic 读取，不参与常量折叠。
val buildInfoDir = layout.buildDirectory.dir("generated/source/buildInfo")
val generateBuildInfo = tasks.register("generateBuildInfo") {
    val versionName = rootProject.extra["appVersionName"] as String
    val revision = rootProject.extra["buildRevision"] as String
    inputs.property("versionName", versionName)
    inputs.property("revision", revision)
    outputs.dir(buildInfoDir)
    doLast {
        val file = buildInfoDir.get().file("com/dilinkauto/vdserver/BuildInfo.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            |package com.dilinkauto.vdserver
            |
            |// 由 :vd-server:generateBuildInfo 生成，请勿手改（issue #178）。
            |// 必须是普通 val 而不是 const val：const 会被内联到调用点，
            |// 依赖类未随值变化重编时就会残留旧版本串。
            |object BuildInfo {
            |    /** 引擎启动日志第一行的完整版本串（issue #8）；dex 里保留整串便于反查（issue #178）。 */
            |    @JvmField val STARTUP_VERSION: String = "DiLink vd-server $versionName+g$revision"
            |}
            |""".trimMargin()
        )
    }
}

android {
    namespace = "com.dilinkauto.vdserver"
    compileSdk = 34

    defaultConfig {
        minSdk = 29
        // issue #8: 让 vd-server.dex 带编译期版本常量，app_process 启动时
        // 第一行就能打出可读版本号。vd-server 本是 library 且无 BuildConfig，
        // 这里打开 buildConfig 并注入两个字段；versionName 单点来自根工程（issue #224）。
        buildConfigField("String", "VERSION_NAME",
            "\"${rootProject.extra["appVersionName"]}\"")
        buildConfigField("String", "BUILD_REVISION",
            "\"${rootProject.extra["buildRevision"]}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    // issue #178：生成的 BuildInfo.kt 参与 Kotlin 编译（任务依赖见文件末尾）。
    sourceSets["main"].kotlin.srcDir(buildInfoDir)

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        // Same as app-client / app-server: unit tests that load a class whose body
        // references framework types (e.g. PipelineFpsCoercionTest calling
        // PipelineServer.coerceFps) must not blow up with "Method ... not mocked"
        // on the mockable android.jar. app-client/app-server already set this.
        unitTests.isReturnDefaultValues = true
    }

    // L2 门禁：存量 19 条 lint error 用 baseline 锁定，新增 error 仍会让 :vd-server:lintDebug 失败；
    // 烧基线另开 issue，不在接入 PR 里夹带存量修复。
    lint {
        abortOnError = true
        baseline = file("lint-baseline.xml")
    }
}

dependencies {
    implementation(project(":protocol"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")

    // vd-server had NO test source set at all, which left the encode hot path
    // (frame header layout, writeAll deadline, adaptive bitrate) completely
    // unguarded. Added so DRY-3 / SRP-4 can be done with a regression net.
    testImplementation(testFixtures(project(":protocol-core")))
    testImplementation("junit:junit:4.13.2")
}

// issue #178：确保 BuildInfo.kt 在 Kotlin 编译读取源码前已生成。
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    dependsOn(generateBuildInfo)
}

// issue #470：vd-server.jar 的单点打包（d8 + zip）。
//
// 手机端（app-client）与车机端（app-server）都要内嵌这份 JAR：手机把摘要随握手发给车机，
// 无 Shizuku 时车机用它内嵌的 JAR 经 ADB stdin 暂存到手机 shell 私有目录，所以**两处内嵌必须
// 是字节完全一致的同一份产物**。统一在这里打一次、两个模块各自复制；ZipEntry 用固定时间戳，
// 避免两次构建因 zip 时间不同产出不同 SHA-256。
val vdsD8Dir = layout.buildDirectory.dir("tmp/vds-d8")
val vdsJarOutput = layout.buildDirectory.file("outputs/vd-server.jar")
tasks.register("packageVdServerJar") {
    dependsOn("bundleLibRuntimeToJarDebug")
    // 只依赖 :vd-server 自身时 :protocol / :protocol-core 的 jar 可能不在任务图里，D8 会以
    // NoSuchFileException 失败；:protocol-core 漏掉时编译期正常、运行期才 NoClassDefFoundError。
    dependsOn(":protocol:bundleLibRuntimeToJarDebug")
    dependsOn(":protocol-core:jar")

    val vdClassesJar = file("${rootDir}/vd-server/build/intermediates/runtime_library_classes_jar/debug/classes.jar")
    val protocolJar = file("${rootDir}/protocol/build/intermediates/runtime_library_classes_jar/debug/classes.jar")
    val protocolCoreJar = file("${rootDir}/protocol-core/build/libs/protocol-core.jar")
    val d8Jar = file("${android.sdkDirectory}/build-tools/${android.buildToolsVersion}/lib/d8.jar")
    val androidJar = file("${android.sdkDirectory}/platforms/android-${android.compileSdk}/android.jar")
    val minApi = (android.defaultConfig.minSdk ?: 29).toString()

    // Kotlin stdlib + coroutines（vd-server 经 app_process 运行时需要）
    val kotlinLibs = project.configurations.detachedConfiguration(
        project.dependencies.create("org.jetbrains.kotlin:kotlin-stdlib:1.9.22"),
        project.dependencies.create("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.7.3")
    ).resolve()

    outputs.file(vdsJarOutput)
    outputs.upToDateWhen { false }

    doLast {
        if (!androidJar.exists()) {
            throw GradleException(
                "android.jar not found at ${androidJar.absolutePath} — " +
                    "install Android SDK platform android-${android.compileSdk} before running :vd-server:packageVdServerJar."
            )
        }

        val buildDir = vdsD8Dir.get().asFile
        buildDir.deleteRecursively()
        buildDir.mkdirs()

        // DEX vd-server + protocol + protocol-core + kotlin stdlib
        val inputs = listOf(vdClassesJar.absolutePath, protocolJar.absolutePath, protocolCoreJar.absolutePath) +
            kotlinLibs.map { it.absolutePath }
        val d8Args = (listOf(
            "--min-api", minApi,
            "--lib", androidJar.absolutePath,
            "--output", buildDir.absolutePath
        ) + inputs).toTypedArray()

        val d8ClassLoader = URLClassLoader(arrayOf(d8Jar.toURI().toURL()), javaClass.classLoader)
        try {
            val d8Class = d8ClassLoader.loadClass("com.android.tools.r8.D8")
            val mainMethod = d8Class.getMethod("main", Array<String>::class.java)
            mainMethod.invoke(null, d8Args)
        } finally {
            d8ClassLoader.close()
        }

        val classesDex = file("${buildDir}/classes.dex")
        val serverDex = file("${buildDir}/vd-server.dex")
        serverDex.delete()
        if (!classesDex.renameTo(serverDex)) {
            classesDex.copyTo(serverDex, overwrite = true)
            classesDex.delete()
        }

        val jarFile = vdsJarOutput.get().asFile
        jarFile.parentFile.mkdirs()
        jarFile.delete()
        ZipOutputStream(FileOutputStream(jarFile)).use { zos ->
            // 固定 DOS 时间戳（1980-01-01 00:00:00）：同一份 classes.dex 必产出同一份 JAR 字节，
            // 手机与车机内嵌摘要才能对上（issue #470）。
            zos.putNextEntry(ZipEntry("classes.dex").apply {
                setTimeLocal(LocalDateTime.of(1980, 1, 1, 0, 0, 0))
            })
            serverDex.inputStream().use { it.copyTo(zos) }
            zos.closeEntry()
        }
        println("VD server JAR packaged: ${jarFile.length()} bytes -> ${jarFile.absolutePath}")
    }
}
