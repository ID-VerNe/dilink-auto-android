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
// issue #470：JAR 的 d8 + zip 打包统一在 :vd-server:packageVdServerJar 完成（车机端内嵌的是
// 字节完全一致的同一份产物），这里只负责复制到手机端 assets。
tasks.register("buildVdServer") {
    dependsOn(":vd-server:packageVdServerJar")

    val packagedJar = file("${rootDir}/vd-server/build/outputs/vd-server.jar")
    val assetsDir = file("src/main/assets")

    outputs.upToDateWhen { false }

    doLast {
        // Clean stale artifacts from assets
        file("${assetsDir}/vd-server.dex").delete()
        if (!packagedJar.exists()) {
            throw GradleException(
                "vd-server.jar not found at ${packagedJar.absolutePath} — " +
                    ":vd-server:packageVdServerJar did not produce it."
            )
        }
        assetsDir.mkdirs()
        val target = file("${assetsDir}/vd-server.jar")
        // Delete first: a stale copy must never survive a failed copy.
        if (target.exists()) target.delete()
        packagedJar.copyTo(target, overwrite = true)
        println("VD server JAR copied to client assets: ${target.length()} bytes")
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
