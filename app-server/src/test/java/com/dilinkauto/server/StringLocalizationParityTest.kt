package com.dilinkauto.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 车机端多语言字符串一致性单测：
 * 1. 验证全部 9 个非英文 locale 与默认 `values/strings.xml` 保持 100% key 对齐且无重复 key；
 * 2. 验证所有译文非空，且占位符（`%1$s`、`%1$d`、`%s` 等）与英文基线完全一致，防止运行期 `IllegalFormatException`；
 * 3. 验证 `values-zh` 与 `values-zh-rCN` 术语与文案完全一致，且 `home_allowlist_empty` 不再残留英文原文。
 */
class StringLocalizationParityTest {

    private val expectedLocales = listOf(
        "values-be",
        "values-fr",
        "values-kk",
        "values-pt-rBR",
        "values-ru",
        "values-uk",
        "values-uz",
        "values-zh",
        "values-zh-rCN",
    )

    private val formatSpecifierRegex = Regex("""%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z%]""")

    @Test
    fun `all bundled locales have full key parity and non-empty values`() {
        val resDir = resolveResDir()
        val baseStrings = parseStrings(File(resDir, "values/strings.xml"))
        assertTrue("默认英文 strings.xml 不应为空", baseStrings.isNotEmpty())

        val discoveredLocales = resDir.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("values-") && File(it, "strings.xml").isFile }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()
        assertEquals("locale 目录集合应与预期一致", expectedLocales.sorted(), discoveredLocales)

        for (locale in expectedLocales) {
            val localized = parseStrings(File(resDir, "$locale/strings.xml"))
            val missing = baseStrings.keys - localized.keys
            val extra = localized.keys - baseStrings.keys
            assertTrue("$locale 缺失字符串 key：$missing", missing.isEmpty())
            assertTrue("$locale 存在多余字符串 key：$extra", extra.isEmpty())

            val blankKeys = localized.filterValues { it.isBlank() }.keys
            assertTrue("$locale 存在空白译文：$blankKeys", blankKeys.isEmpty())
        }
    }

    @Test
    fun `all localized strings preserve exact format specifiers`() {
        val resDir = resolveResDir()
        val baseStrings = parseStrings(File(resDir, "values/strings.xml"))

        for (locale in expectedLocales) {
            val localized = parseStrings(File(resDir, "$locale/strings.xml"))
            for ((key, baseValue) in baseStrings) {
                val expectedSpecifiers = extractFormatSpecifiers(baseValue)
                val actualSpecifiers = extractFormatSpecifiers(localized.getValue(key))
                assertEquals(
                    "$locale 中的 $key 占位符与英文基线不一致",
                    expectedSpecifiers,
                    actualSpecifiers,
                )
            }
        }
    }

    @Test
    fun `chinese catalogs stay aligned and allowlist empty prompt is localized`() {
        val resDir = resolveResDir()
        val baseStrings = parseStrings(File(resDir, "values/strings.xml"))
        val zhStrings = parseStrings(File(resDir, "values-zh/strings.xml"))
        val zhCnStrings = parseStrings(File(resDir, "values-zh-rCN/strings.xml"))

        val driftedKeys = baseStrings.keys.filter { zhStrings[it] != zhCnStrings[it] }
        assertTrue("values-zh 与 values-zh-rCN 存在文案漂移：$driftedKeys", driftedKeys.isEmpty())

        val englishAllowlistEmpty = baseStrings.getValue("home_allowlist_empty")
        for (locale in expectedLocales) {
            val localized = parseStrings(File(resDir, "$locale/strings.xml"))
            assertNotEquals(
                "$locale 的 home_allowlist_empty 不应残留英文原文",
                englishAllowlistEmpty,
                localized.getValue("home_allowlist_empty"),
            )
        }
    }

    private fun extractFormatSpecifiers(value: String): List<String> =
        formatSpecifierRegex.findAll(value).map { it.value }.sorted().toList()

    private fun parseStrings(file: File): Map<String, String> {
        assertTrue("找不到字符串资源文件：${file.absolutePath}", file.isFile)
        val factory = DocumentBuilderFactory.newInstance()
        val doc = factory.newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val result = LinkedHashMap<String, String>(nodes.length)
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val name = node.attributes?.getNamedItem("name")?.nodeValue
                ?: error("${file.path} 中存在缺少 name 属性的 <string> 节点")
            val previous = result.put(name, node.textContent)
            assertTrue("${file.path} 中存在重复的 key：$name", previous == null)
        }
        return result
    }

    /** Gradle 测试工作目录不保证是仓库根，向上定位 `app-server/src/main/res`。 */
    private fun resolveResDir(): File {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val direct = File(dir, "app-server/src/main/res")
            if (direct.isDirectory) return direct
            val moduleLocal = File(dir, "src/main/res")
            if (File(moduleLocal, "values/strings.xml").isFile && dir.name == "app-server") {
                return moduleLocal
            }
            dir = dir.parentFile
        }
        error("找不到 app-server/src/main/res —— 测试工作目录：${File(".").absolutePath}")
    }
}
