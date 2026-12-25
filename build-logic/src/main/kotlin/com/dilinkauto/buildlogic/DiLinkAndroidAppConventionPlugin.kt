package com.dilinkauto.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.GradleException
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.create
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.extra
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/**
 * DiLink-Auto Android 应用模块公共约定插件（`dilink.android.app`）。
 *
 * 统一封装 `app-client` 与 `app-server` 共享的 AGP/Kotlin 插件应用、SDK 与版本号读取、
 * 正式签名与防呆守卫、Release ProGuard 混淆、Compose/Java 17/Kotlin 17 编译选项、
 * 单元测试配置及公共依赖。
 */
class DiLinkAndroidAppConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.application")
            pluginManager.apply("org.jetbrains.kotlin.android")

            val extension = extensions.create<DiLinkAndroidAppExtension>("dilinkAndroidApp", this)
            val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")
            val wantsRelease = extension.isReleaseBuildRequested()

            extensions.configure<ApplicationExtension> {
                compileSdk = 34

                defaultConfig {
                    targetSdk = 34
                    // 版本号由根 build.gradle.kts 单点算出（issue #224），两个模块保证同源。
                    versionCode = rootProject.extra["appVersionCode"] as Int
                    versionName = rootProject.extra["appVersionName"] as String
                }

                signingConfigs {
                    getByName("debug") {
                        enableV1Signing = true
                        enableV2Signing = true
                    }
                }

                val releaseKeystorePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                val releaseKeyPassword = System.getenv("RELEASE_KEY_PASSWORD")
                // 显式放行「release 变体 + debug 签名」：只在本地想拿混淆后的安装包、又拿不到
                // 正式 keystore 口令时使用。必须显式设 ALLOW_DEBUG_SIGNED_RELEASE=1 才生效，
                // 默认行为仍是缺口令即失败（audit B-12），不会静默产出 unsigned 包。
                val allowDebugSignedRelease = System.getenv("ALLOW_DEBUG_SIGNED_RELEASE") == "1"

                if (releaseKeystorePassword != null && releaseKeyPassword != null) {
                    val keystorePath = System.getenv("RELEASE_KEYSTORE_FILE")?.takeIf { it.isNotEmpty() }
                    val keyAliasValue = System.getenv("RELEASE_KEY_ALIAS")?.takeIf { it.isNotEmpty() } ?: "dilinkauto"
                    signingConfigs {
                        create("release") {
                            storeFile = if (keystorePath != null) {
                                file(keystorePath)
                            } else {
                                rootProject.file("app-client/dilink-auto-release.keystore")
                            }
                            storePassword = releaseKeystorePassword
                            keyAlias = keyAliasValue
                            keyPassword = releaseKeyPassword
                        }
                    }
                } else if (wantsRelease && !allowDebugSignedRelease) {
                    // Audit B-12：缺少正式签名凭据时在配置阶段直接失败，避免静默产出无法覆盖安装的 unsigned APK。
                    throw GradleException(
                        "Release build requested but RELEASE_KEYSTORE_PASSWORD / " +
                            "RELEASE_KEY_PASSWORD are not set. Set both (the keystore " +
                            "itself is never committed — see docs/release.md), or set " +
                            "ALLOW_DEBUG_SIGNED_RELEASE=1 to sign the release variant with the debug key."
                    )
                }

                buildTypes {
                    getByName("release") {
                        isMinifyEnabled = true
                        isShrinkResources = true
                        proguardFiles(
                            getDefaultProguardFile("proguard-android-optimize.txt"),
                            "proguard-rules.pro"
                        )
                    }
                }

                // 正式 keystore 可用时，先为 release 变体挂上正式签名；
                // debug 变体是否共用正式签名由模块通过 dilinkAndroidApp.signDebugWithReleaseKey 决定。
                val releaseConfig = signingConfigs.findByName("release")
                if (releaseConfig != null) {
                    buildTypes.getByName("release").signingConfig = releaseConfig
                } else if (wantsRelease && allowDebugSignedRelease) {
                    // 没有正式 keystore、但显式放行了 debug 签名：release 变体改用 debug key 签，
                    // 否则 AGP 会产出装不上的 -unsigned.apk。
                    buildTypes.getByName("release").signingConfig = signingConfigs.getByName("debug")
                    logger.lifecycle("[signing] ALLOW_DEBUG_SIGNED_RELEASE=1 — release 变体使用 debug key 签名")
                } else {
                    logger.lifecycle(
                        "[signing] release signing env vars not set — debug builds use the default " +
                            "debug key; release builds would fail fast (audit B-12)."
                    )
                }

                buildFeatures {
                    compose = true
                    buildConfig = true
                }

                composeOptions {
                    kotlinCompilerExtensionVersion = libs.findVersion("composeCompiler").get().requiredVersion
                }

                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_17
                    targetCompatibility = JavaVersion.VERSION_17
                }

                testOptions {
                    unitTests.isReturnDefaultValues = true
                    unitTests.isIncludeAndroidResources = true
                }

                // L2 门禁：统一开启 abortOnError 与 UnusedResources 强门禁；
                // 存在历史基线的模块在各自 build.gradle.kts 中声明 baseline。
                lint {
                    abortOnError = true
                    error += "UnusedResources"
                }
            }

            // 在模块脚本完成 dilinkAndroidApp DSL 配置后再决定是否为 debug 变体套用正式签名。
            extensions.configure<ApplicationAndroidComponentsExtension> {
                finalizeDsl { dsl ->
                    if (extension.signDebugWithReleaseKey) {
                        dsl.signingConfigs.findByName("release")?.let { releaseConfig ->
                            dsl.buildTypes.getByName("debug").signingConfig = releaseConfig
                        }
                    }
                }
            }

            tasks.withType<KotlinCompile>().configureEach {
                kotlinOptions {
                    jvmTarget = "17"
                    freeCompilerArgs = freeCompilerArgs +
                        "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api"
                }
            }

            dependencies {
                val composeBom = libs.findLibrary("androidx-compose-bom").get()
                add("implementation", project(":protocol"))
                add("implementation", platform(composeBom))
                add("implementation", libs.findBundle("android-app-common").get())
                add("testImplementation", platform(composeBom))
                add("testImplementation", libs.findBundle("android-app-unit-test").get())
                add("debugImplementation", platform(composeBom))
                add("debugImplementation", libs.findLibrary("androidx-compose-ui-test-manifest").get())
            }
        }
    }
}
