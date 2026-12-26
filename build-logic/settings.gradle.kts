pluginManagement {
    repositories {
        if (System.getenv("CI") != "true") {
            maven("https://maven.aliyun.com/repository/gradle-plugin")
            maven("https://maven.aliyun.com/repository/central")
        }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // 国内镜像优先：与根 settings.gradle.kts 保持一致，阿里云镜像作为首选源，
        // 缺失的构件会自动回退到下面的官方源；
        // CI 环境（CI=true）直连官方源，避免海外 runner 绕路国内镜像。
        if (System.getenv("CI") != "true") {
            maven("https://maven.aliyun.com/repository/central")
        }
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "build-logic"
