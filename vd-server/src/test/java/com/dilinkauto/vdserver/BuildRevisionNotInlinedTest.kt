package com.dilinkauto.vdserver

import org.junit.Assert.assertNull
import org.junit.Test

/**
 * issue #178：启动版本串不得被编译期内联。
 *
 * `BuildConfig.VERSION_NAME` / `BUILD_REVISION` 是 Java 的 `static final String` 常量，
 * Kotlin 会把整串折叠进调用点（`PipelineServer$Companion` 的常量池）。一旦该依赖类
 * 没有随 BuildConfig 重编，运行期就会一直打印旧版本串 —— 现场出现过「dex 里新旧两串
 * 共存」即由此而来。
 *
 * 本测试直接扫字节码：只要 Companion 的常量池里还能找到完整版本串，就说明仍是编译期
 * 内联，门禁失败。修复后改用非 const 的 `BuildInfo` 字段（运行期 getstatic 读取），
 * 完整串只应出现在 `BuildInfo.class`。
 */
class BuildRevisionNotInlinedTest {

    /** 与 `PipelineServer.main` 的拼接格式一致：`DiLink vd-server <version>+g<sha>[-dirty]`。 */
    private val inlineVersionPattern =
        Regex("""DiLink vd-server [0-9A-Za-z][0-9A-Za-z.\-]*\+g[0-9a-fA-F]{7,}(-dirty)?""")

    @Test
    fun `startup version string is not inlined into the Companion constant pool`() {
        val resource = "com/dilinkauto/vdserver/PipelineServer\$Companion.class"
        val loader = checkNotNull(javaClass.classLoader) { "测试类加载器为空" }
        val bytes = checkNotNull(loader.getResourceAsStream(resource)) {
            "找不到 $resource，测试无法取证（类路径缺少 vd-server 编译产物）"
        }.use { it.readBytes() }
        // 字节码常量池用 modified UTF-8 存字符串；纯 ASCII 范围内与 Latin1 等价。
        val text = String(bytes, Charsets.ISO_8859_1)
        val inline = inlineVersionPattern.find(text)
        assertNull(
            "版本串被编译期内联进 PipelineServer\$Companion：${inline?.value}。" +
                "改用非 const 的 BuildInfo 字段后，完整串只应出现在 BuildInfo.class（issue #178）。",
            inline
        )
    }
}
