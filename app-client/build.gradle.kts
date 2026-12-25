import java.net.URLClassLoader
import java.io.FileOutputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

plugins {
    id("dilink.android.app")
}

// 正式签名环境变量齐全时，手机端 debug 变体同样使用正式签名，
// 保证用户可在不同构建间直接覆盖安装而不触发签名冲突。
dilinkAndroidApp {
    signDebugWithReleaseKey = true
}

android {
    namespace = "com.dilinkauto.client"

    defaultConfig {
        applicationId = "com.dilinkauto.client"
        minSdk = 29
        // issue #8: 日志可读版本号。BUILD_REVISION 由根 build.gradle.kts 单点算出，
        // app-client 与 vd-server 同源；VERSION_NAME/VERSION_CODE 已由 AGP 自动生成。
        buildConfigField("String", "BUILD_REVISION",
            "\"${rootProject.extra["buildRevision"]}\"")
    }
}

dependencies {
    // 公共 AndroidX / Compose / 协程 / 单元测试依赖及 :protocol 由 dilink.android.app 统一注入。
    // issue #391：自更新清单 update.json 解析（只用 JsonParser 树 API，不走反射）。
    // 与 :protocol-core 的天气解析同版本，本机 Gradle 缓存已有。
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("dev.mobile:dadb:1.2.10")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:aidl:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}

// Build the VD server JAR and copy to assets before the client APK is assembled.
// vd-server is a proper Gradle module — compilation handled by AGP/Kotlin.
// This task just runs d8 + jar packaging.
tasks.register("buildVdServer") {
    dependsOn(":vd-server:bundleLibRuntimeToJarDebug")
    // 下面 doLast 直接读 :protocol 的 debug classes.jar；只依赖 :vd-server 的 debug
    // 任务时，release-only 构建里这个 jar 可能不在任务图里，D8 会以
    // NoSuchFileException 失败（本地 release 构建复现，issue #37 验证时发现）。
    dependsOn(":protocol:bundleLibRuntimeToJarDebug")
    // :protocol-core 是纯 JVM 模块（PlatformLog 等协议基元都在这里）。Phase 0 把它
    // 从 :protocol 拆出后，下面那份 inputs 曾漏掉它 —— 编译期正常、d8 也正常，直到
    // app_process 启动 vd-server 时才以 NoClassDefFoundError: PlatformLog 崩掉，
    // 且因为崩在最早一行日志之前，vd-server.log 完全空白，极难定位。
    dependsOn(":protocol-core:jar")

    val vdBuildDir = file("${rootDir}/vd-server/build/tmp/vds-d8")
    val vdClassesJar = file("${rootDir}/vd-server/build/intermediates/runtime_library_classes_jar/debug/classes.jar")
    val protocolJar = file("${rootDir}/protocol/build/intermediates/runtime_library_classes_jar/debug/classes.jar")
    val protocolCoreJar = file("${rootDir}/protocol-core/build/libs/protocol-core.jar")
    val d8Jar = file("${android.sdkDirectory}/build-tools/${android.buildToolsVersion}/lib/d8.jar")
    val assetsDir = file("src/main/assets")

    // Kotlin stdlib + coroutines (needed at runtime by vd-server via app_process)
    val kotlinLibs = project.configurations.detachedConfiguration(
        project.dependencies.create("org.jetbrains.kotlin:kotlin-stdlib:1.9.22"),
        project.dependencies.create("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.7.3")
    ).resolve()

    outputs.upToDateWhen { false }

    doLast {
        vdBuildDir.deleteRecursively()
        vdBuildDir.mkdirs()

        // Clean stale artifacts from assets
        file("${assetsDir}/vd-server.dex").delete()

        // DEX vd-server + protocol + protocol-core + kotlin stdlib (needed for app_process runtime)
        val inputs = listOf(vdClassesJar.absolutePath, protocolJar.absolutePath, protocolCoreJar.absolutePath) +
            kotlinLibs.map { it.absolutePath }
        val d8Args = (listOf("--output", vdBuildDir.absolutePath) + inputs).toTypedArray()

        val d8ClassLoader = URLClassLoader(arrayOf(d8Jar.toURI().toURL()), javaClass.classLoader)
        try {
            val d8Class = d8ClassLoader.loadClass("com.android.tools.r8.D8")
            val mainMethod = d8Class.getMethod("main", Array<String>::class.java)
            mainMethod.invoke(null, d8Args)
        } finally {
            d8ClassLoader.close()
        }

        // Rename to vd-server.dex (delete old first — renameTo fails silently on Windows if dest exists)
        val classesDex = file("${vdBuildDir}/classes.dex")
        val serverDex = file("${vdBuildDir}/vd-server.dex")
        serverDex.delete()
        if (!classesDex.renameTo(serverDex)) {
            classesDex.copyTo(serverDex, overwrite = true)
            classesDex.delete()
        }

        // Create JAR (ZIP containing vd-server.dex as classes.dex)
        val jarFile = file("${vdBuildDir}/vd-server.jar")
        jarFile.delete()
        ZipOutputStream(FileOutputStream(jarFile)).use { zos ->
            zos.putNextEntry(ZipEntry("classes.dex"))
            serverDex.inputStream().use { it.copyTo(zos) }
            zos.closeEntry()
        }

        // Copy to phone app assets only (car deploys it over USB-ADB)
        assetsDir.mkdirs()
        jarFile.copyTo(file("${assetsDir}/vd-server.jar"), overwrite = true)

        println("VD server JAR built: ${jarFile.length()} bytes -> assets")
    }
}

// Embed the car (server) APK in client assets so the phone can auto-install it on the car
//
// Audit B-05: a missing source APK used to be a println warning, so a release
// build could silently ship a *stale* app-server.apk left over from a previous
// run; the target is now deleted before the check and a missing source is a
// hard build error.
//
// issue #37: 内嵌的车机包必须与客户端变体同签名。release 客户端内嵌
// app-server-release.apk（正式签名），debug 客户端内嵌 app-server-debug.apk，
// 否则手机把 debug 签名的车机包装到已装正式签名包的车上会被 PM 以
// INSTALL_FAILED_UPDATE_INCOMPATIBLE 拒绝。
val serverVariant = if (dilinkAndroidApp.isReleaseBuildRequested()) "release" else "debug"
val serverVariantTask = "assemble" + serverVariant.replaceFirstChar { it.uppercase() }
tasks.register("embedServerApk") {
    dependsOn(":app-server:$serverVariantTask")
    val serverApk = file("${rootDir}/app-server/build/outputs/apk/$serverVariant/app-server-$serverVariant.apk")
    val assetsDir = file("src/main/assets")

    // Declared so Gradle can see what this task consumes/produces; still always
    // runs (a stale embedded APK is worse than a re-copy).
    inputs.file(serverApk).withPropertyName("serverApk")
    outputs.file("${assetsDir}/app-server.apk").withPropertyName("embeddedApk")
    outputs.upToDateWhen { false }

    doLast {
        assetsDir.mkdirs()
        val target = file("${assetsDir}/app-server.apk")
        // Delete first: a stale copy must never survive a failed embed.
        if (target.exists()) target.delete()
        if (!serverApk.exists()) {
            throw GradleException(
                "Server APK not found at ${serverApk.absolutePath} — " +
                    "run :app-server:$serverVariantTask first. Refusing to embed a stale APK."
            )
        }
        serverApk.copyTo(target, overwrite = true)
        println("Server APK embedded ($serverVariant variant): ${target.length()} bytes")
    }
}

tasks.named("preBuild") {
    dependsOn("buildVdServer", "embedServerApk")
}
