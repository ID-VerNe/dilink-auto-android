package com.dilinkauto.protocol.testing

import java.io.File

/**
 * 供各模块单测共享的仓库源码与目录定位工具（由 `:protocol-core` 的 `java-test-fixtures` 提供）。
 *
 * Gradle 运行单测时的工作目录可能是仓库根，也可能是子模块目录；各方法统一从当前工作目录
 * 向上遍历 `parentFile`，找不到目标时抛出携带缺失路径与工作目录的 [IllegalStateException]。
 */
object RepoSourceLoader {

    /** 按仓库相对路径读取文件文本。 */
    fun readText(relativePath: String): String = file(relativePath).readText()

    /** 按仓库相对路径定位普通文件。 */
    fun file(relativePath: String): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${File(".").absolutePath}")
    }

    /** 按仓库相对路径定位目录。 */
    fun dir(relativePath: String): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        error("找不到目录 $relativePath —— 测试工作目录：${File(".").absolutePath}")
    }

    /** 向上查找包含指定标记文件或目录的仓库根目录。 */
    fun repoRoot(markerRelativePath: String = "settings.gradle.kts"): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            if (File(dir, markerRelativePath).exists()) return dir
            dir = dir.parentFile
        }
        error("找不到仓库根目录（标记：$markerRelativePath）—— 测试工作目录：${File(".").absolutePath}")
    }
}
