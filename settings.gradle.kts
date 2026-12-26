pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // 国内镜像改为显式 opt-in 且仅限非 CI 本地构建：
        // 在 ~/.gradle/gradle.properties 中设置 useAliyunMirror=true 或传 -PuseAliyunMirror=true 启用；
        // CI 环境（CI=true）强制走官方源，且所有下载构件均受 gradle/verification-metadata.xml 校验。
        val useAliyunMirror = providers.gradleProperty("useAliyunMirror").orNull == "true"
        val isCi = System.getenv("CI").equals("true", ignoreCase = true)
        if (useAliyunMirror && !isCi) {
            maven("https://maven.aliyun.com/repository/central")
        }
        google()
        mavenCentral()
        maven {
            url = uri("https://jitpack.io")
            content {
                includeGroupByRegex("com\\.github\\..*")
            }
        }
    }
}

rootProject.name = "DiLink-Auto"

include(":protocol-core")
include(":protocol")
include(":app-client")
include(":app-server")
include(":vd-server")
include(":app-desktop")
