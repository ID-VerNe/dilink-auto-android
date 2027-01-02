plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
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
    namespace = "com.dilinkauto.server"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dilinkauto.server"
        minSdk = 26
        targetSdk = 34
        // 版本号由根 build.gradle.kts 单点算出（issue #224），与 app-client 同源。
        versionCode = rootProject.extra["appVersionCode"] as Int
        versionName = rootProject.extra["appVersionName"] as String

        // issue #188：探针强制开关。默认 false，行为与 `BuildConfig.DEBUG` 完全一致；
        // `-Pprobe.force=true` 只用于「实车跑一轮探针」的本地正式签名包 —— 车机上装的是
        // 正式签名包，而 debug 包覆盖不上去（INSTALL_FAILED_UPDATE_INCOMPATIBLE），
        // 卸载重装又会丢车机端配置。有这条开关才能在不卸载的前提下让正式包跑探针。
        val probeForce = (project.findProperty("probe.force") as String?)?.toBoolean() ?: false
        buildConfigField("boolean", "PROBE_FORCE", probeForce.toString())

        // 高德 Web 服务 key（天气城市反查用，issue #157）。来源优先级：
        // `-Pamap.key=` > `local.properties` 的 `amap.key` > 环境变量 `AMAP_KEY`。
        // 缺省空串 → 城市解析只走 IP 兜底；真实 key 不入库（与 keystore 同规矩）。
        val localPropsFile = rootProject.file("local.properties")
        val amapKeyFromLocal = if (localPropsFile.exists()) {
            localPropsFile.readLines()
                .firstOrNull { it.trimStart().startsWith("amap.key=") }
                ?.substringAfter("amap.key=")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } else null
        val amapKey = (project.findProperty("amap.key") as String?)
            ?: amapKeyFromLocal
            ?: System.getenv("AMAP_KEY")
            ?: ""
        buildConfigField("String", "AMAP_KEY", "\"$amapKey\"")
    }

    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
        }
    }

    // 与 app-client 同源的发布签名：正式 keystore 只在口令环境变量齐全时启用，
    // 缺失且没显式放行 debug 签名时，release 构建在配置阶段直接失败（audit B-12），
    // 不再产出装不上的 -unsigned.apk（车机端此前完全没有 release signingConfig）。
    val releaseKeystorePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
    val releaseKeyPassword = System.getenv("RELEASE_KEY_PASSWORD")
    val wantsRelease = gradle.startParameter.taskNames.any {
        it.contains("release", ignoreCase = true)
    }
    // 显式放行「release 变体 + debug 签名」，语义同 app-client：
    // 只在本地拿不到正式 keystore 口令时才用，必须显式置 1。
    val allowDebugSignedRelease = System.getenv("ALLOW_DEBUG_SIGNED_RELEASE") == "1"
    if (releaseKeystorePassword != null && releaseKeyPassword != null) {
        signingConfigs {
            create("release") {
                storeFile = file(System.getenv("RELEASE_KEYSTORE_FILE") ?: "../app-client/dilink-auto-release.keystore")
                storePassword = releaseKeystorePassword
                keyAlias = System.getenv("RELEASE_KEY_ALIAS") ?: "dilinkauto"
                keyPassword = releaseKeyPassword
            }
        }
    } else if (wantsRelease && !allowDebugSignedRelease) {
        throw GradleException(
            "Release build requested but RELEASE_KEYSTORE_PASSWORD / " +
                "RELEASE_KEY_PASSWORD are not set. Set both, or set " +
                "ALLOW_DEBUG_SIGNED_RELEASE=1 to sign the release variant with the debug key."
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

    // 正式 keystore 可用时，release 用正式签名；否则按显式放行走 debug key，
    // 避免 release 变体落成 unsigned。
    signingConfigs.findByName("release")?.let { releaseConfig ->
        buildTypes.getByName("release").signingConfig = releaseConfig
    }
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

// L2 门禁：存量 lint error 用 baseline 锁定，新增 error 仍会让 :app-server:lintDebug 失败；
    // 烧基线另开 issue，不在接入 PR 里夹带存量修复。
    lint {
        abortOnError = true
        error += "UnusedResources"
        error += "MissingTranslation"
        baseline = file("lint-baseline.xml")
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

    // ADB client provided by protocol module (TcpAdbConnection)
}

// issue #470：车机端内嵌同源 vd-server.jar（与 app-client 内嵌的是 :vd-server:packageVdServerJar
// 产出的同一份字节）。无 Shizuku 时车机经 ADB shell stdin 把它暂存到手机 shell 私有目录，
// 内嵌摘要必须与握手下发的摘要一致（版本不一致 fail-closed）。产物按 .gitignore 不入库。
tasks.register("buildVdServerJar") {
    dependsOn(":vd-server:packageVdServerJar")

    val packagedJar = file("${rootDir}/vd-server/build/outputs/vd-server.jar")
    val assetsDir = file("src/main/assets")

    outputs.upToDateWhen { false }

    doLast {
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
        println("Car embedded VD server JAR copied to server assets: ${target.length()} bytes")
    }
}

tasks.named("preBuild") {
    dependsOn("buildVdServerJar")
}
