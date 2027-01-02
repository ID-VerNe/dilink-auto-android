plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 变体判据：本次构建是否请求了 release 变体。签名配置与内嵌车机包都用它，
// 保证「release 客户端装 release 车机包」这一对签名关系不会分叉（issue #37）。
val wantsReleaseBuild = gradle.startParameter.taskNames.any {
    it.contains("release", ignoreCase = true)
}

// 通过 Gradle 解析并校验 Robolectric 4.11.1 所需 SDK 29 / SDK 33 预插桩 JAR，
// 配合 robolectric.offline=true 复用 ~/.gradle 缓存并经 gradle/verification-metadata.xml 校验 SHA-256，
// 消除单测运行期直连 Maven Central 造成的网络抖动（issue #473）。
// 同一 group:artifact 的不同版本必须拆分为独立 configuration，避免 Gradle 冲突消解只保留最高版本。
val robolectricSdk29 by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
val robolectricSdk33 by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
val robolectricSdk34 by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
val robolectricSdkDir = layout.buildDirectory.dir("robolectric-sdks")
val syncRobolectricSdks by tasks.registering(Sync::class) {
    from(robolectricSdk29, robolectricSdk33, robolectricSdk34)
    into(robolectricSdkDir)
}

android {
    namespace = "com.dilinkauto.client"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dilinkauto.client"
        minSdk = 29
        targetSdk = 34
        // 版本号由根 build.gradle.kts 单点算出（issue #224）：
        // versionName 是日期-时间，versionCode 从它派生，两个模块保证同源。
        versionCode = rootProject.extra["appVersionCode"] as Int
        versionName = rootProject.extra["appVersionName"] as String
        // issue #8: 日志可读版本号。BUILD_REVISION 由根 build.gradle.kts 单点算出，
        // app-client 与 vd-server 同源；VERSION_NAME/VERSION_CODE 已由 AGP 自动生成。
        buildConfigField("String", "BUILD_REVISION",
            "\"${rootProject.extra["buildRevision"]}\"")
    }

    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
        }
    }

    val releaseKeystorePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
    val releaseKeyPassword = System.getenv("RELEASE_KEY_PASSWORD")
    val wantsRelease = gradle.startParameter.taskNames.any {
        it.contains("release", ignoreCase = true)
    }
    // 显式放行「release 变体 + debug 签名」：只在本地想拿混淆后的安装包、又拿不到
    // 正式 keystore 口令时使用。必须显式设 ALLOW_DEBUG_SIGNED_RELEASE=1 才生效，
    // 默认行为仍是缺口令即失败（audit B-12），不会静默产出 unsigned 包。
    val allowDebugSignedRelease = System.getenv("ALLOW_DEBUG_SIGNED_RELEASE") == "1"
    if (releaseKeystorePassword != null && releaseKeyPassword != null) {
        signingConfigs {
            create("release") {
                storeFile = file(System.getenv("RELEASE_KEYSTORE_FILE") ?: "dilink-auto-release.keystore")
                storePassword = releaseKeystorePassword
                keyAlias = System.getenv("RELEASE_KEY_ALIAS") ?: "dilinkauto"
                keyPassword = releaseKeyPassword
            }
        }
    } else if (wantsRelease && !allowDebugSignedRelease) {
        // Audit B-12: without this the release build silently produced an
        // UNSIGNED APK (uninstallable over a properly signed build, and
        // publishable to a release channel by accident). A release build with
        // no signing configuration is always a mistake — fail at configuration
        // time with the exact variables that are missing.
        throw GradleException(
            "Release build requested but RELEASE_KEYSTORE_PASSWORD / " +
                "RELEASE_KEY_PASSWORD are not set. Set both (the keystore " +
                "itself is never committed — see docs/release.md)."
        )
    } else {
        logger.lifecycle(
            "[signing] release signing env vars not set — debug builds use the default " +
                "debug key; release builds would fail fast (audit B-12)."
        )
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // Apply release signing to both debug and release when env vars are available.
    // This ensures users can install any build over another without signature conflicts.
    signingConfigs.findByName("release")?.let { releaseConfig ->
        buildTypes.getByName("release").signingConfig = releaseConfig
        buildTypes.getByName("debug").signingConfig = releaseConfig
    }
    // 没有正式 keystore、但显式放行了 debug 签名：release 变体改用 debug key 签，
    // 否则 AGP 会产出装不上的 -unsigned.apk。
    if (signingConfigs.findByName("release") == null && allowDebugSignedRelease && wantsRelease) {
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("debug")
        logger.lifecycle("[signing] ALLOW_DEBUG_SIGNED_RELEASE=1 — release 变体使用 debug key 签名")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.8"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api"
        )
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.dependsOn(syncRobolectricSdks)
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", robolectricSdkDir.get().asFile.absolutePath)
        }
    }

// L2 门禁：app-client 存量 lint baseline 已烧清（commit e8646b3），不再配置 baseline，
    // 任何新增 lint error 均直接失败。
    lint {
        abortOnError = true
        error += "UnusedResources"
    }
}

dependencies {
    implementation(project(":protocol"))

    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.activity:activity-compose:1.8.2")

    implementation(platform("androidx.compose:compose-bom:2023.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    // issue #391：自更新清单 update.json 解析（只用 JsonParser 树 API，不走反射）。
    // 与 :protocol-core 的天气解析同版本，本机 Gradle 缓存已有。
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("dev.mobile:dadb:1.2.10")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:aidl:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation(testFixtures(project(":protocol-core")))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    testImplementation(platform("androidx.compose:compose-bom:2023.10.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.11.1")
    robolectricSdk29("org.robolectric:android-all-instrumented:10-robolectric-5803371-i4")
    robolectricSdk33("org.robolectric:android-all-instrumented:13-robolectric-9030017-i4")
    robolectricSdk34("org.robolectric:android-all-instrumented:14-robolectric-10818077-i4")
    debugImplementation(platform("androidx.compose:compose-bom:2023.10.01"))
    debugImplementation("androidx.compose.ui:ui-test-manifest")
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
val serverVariant = if (wantsReleaseBuild) "release" else "debug"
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
