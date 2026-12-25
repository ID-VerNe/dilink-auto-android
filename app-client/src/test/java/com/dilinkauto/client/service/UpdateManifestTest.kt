package com.dilinkauto.client.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * UpdateManifest 解析与下载包校验纯函数单测（issue #391）。
 */
class UpdateManifestTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleJson(
        version: String = "20261225-1924",
        tag: String = "v$version",
        phoneSha: String = "ba1fe4a5377acaedbeb587847c88b0ac72d09d3906c2dff349855eb0327506aa",
        phoneUrl: String = "https://github.com/ID-VerNe/dilink-auto-android/releases/download/v20261225-1924/DiLinkAuto-Phone.apk",
        phoneName: String = "DiLinkAuto-Phone.apk",
        phoneSize: Any = 6083590L,
        carJson: String? = """{"name":"DiLinkAuto-Car.apk","size":1933509,"sha256":"4fdc84e2ae9498296b3a48ec954c28aa0f91f8c575c1a819f7f9640e71f7f4ce","url":"https://github.com/ID-VerNe/dilink-auto-android/releases/download/v20261225-1924/DiLinkAuto-Car.apk"}""",
        schema: Any = 1,
        includeHtml: Boolean = true,
        includeNotes: Boolean = true,
    ): String {
        val carPart = carJson?.let { ""","car_apk":$it""" } ?: ""
        val htmlPart = if (includeHtml) ""","html_url":"https://github.com/ID-VerNe/dilink-auto-android/releases/tag/$tag"""" else ""
        val notesPart = if (includeNotes) ""","notes":"## 变更\n\n- feat: demo"""" else ""
        return """{"schema":$schema,"version":"$version","tag":"$tag"$htmlPart$notesPart,"phone_apk":{"name":"$phoneName","size":$phoneSize,"sha256":"$phoneSha","url":"$phoneUrl"}$carPart}"""
    }

    @Test
    fun `endpoint points at latest release update json`() {
        assertEquals(
            "https://github.com/ID-VerNe/dilink-auto-android/releases/latest/download/update.json",
            UpdateManifest.ENDPOINT
        )
    }

    @Test
    fun `parse accepts the real update json shape`() {
        val manifest = UpdateManifest.parse(sampleJson())
        assertNotNull(manifest)
        manifest!!
        assertEquals("20261225-1924", manifest.version)
        assertEquals("v20261225-1924", manifest.tag)
        assertEquals("https://github.com/ID-VerNe/dilink-auto-android/releases/tag/v20261225-1924", manifest.htmlUrl)
        assertTrue(manifest.notes.contains("feat: demo"))
        assertEquals("DiLinkAuto-Phone.apk", manifest.phoneApk.name)
        assertEquals(6083590L, manifest.phoneApk.size)
        assertEquals("ba1fe4a5377acaedbeb587847c88b0ac72d09d3906c2dff349855eb0327506aa", manifest.phoneApk.sha256)
        assertEquals("DiLinkAuto-Car.apk", manifest.carApk?.name)
    }

    @Test
    fun `parse allows missing optional fields and normalizes sha case`() {
        val upper = "BA1FE4A5377ACAEDBEB587847C88B0AC72D09D3906C2DFF349855EB0327506AA"
        val manifest = UpdateManifest.parse(
            sampleJson(carJson = null, includeHtml = false, includeNotes = false, phoneSha = upper)
        )
        assertNotNull(manifest)
        manifest!!
        assertEquals("", manifest.htmlUrl)
        assertEquals("", manifest.notes)
        assertNull(manifest.carApk)
        assertEquals(upper.lowercase(), manifest.phoneApk.sha256)
    }

    @Test
    fun `parse rejects malformed and unsafe manifests`() {
        val badCases = mapOf(
            "not json" to "not json",
            "empty" to "",
            "array root" to "[]",
            "wrong schema" to sampleJson(schema = 2),
            "schema string" to sampleJson(schema = "\"1\""),
            "semver version" to sampleJson(version = "1.0.3", tag = "v1.0.3"),
            "tag mismatch" to sampleJson(version = "20261225-1924", tag = "v20261225-1925"),
            "missing tag" to """{"schema":1,"version":"20261225-1924","phone_apk":{"name":"a.apk","size":1,"sha256":"$SHA_PHONE","url":"https://github.com/ID-VerNe/dilink-auto-android/releases/download/v20261225-1924/a.apk"}}""",
            "missing phone_apk" to """{"schema":1,"version":"20261225-1924","tag":"v20261225-1924"}""",
            "phone not apk" to sampleJson(phoneName = "update.json"),
            "zero size" to sampleJson(phoneSize = 0),
            "negative size" to sampleJson(phoneSize = -5),
            "string size" to sampleJson(phoneSize = "\"6083590\""),
            "short sha" to sampleJson(phoneSha = "abc123"),
            "non hex sha" to sampleJson(phoneSha = "z".repeat(64)),
            "http url" to sampleJson(phoneUrl = "http://github.com/ID-VerNe/dilink-auto-android/releases/download/v20261225-1924/DiLinkAuto-Phone.apk"),
            "foreign repo url" to sampleJson(phoneUrl = "https://github.com/evil/dilink-auto-android/releases/download/v20261225-1924/DiLinkAuto-Phone.apk"),
            "bad car asset" to sampleJson(carJson = """{"name":"car.apk","size":10,"sha256":"bad","url":"https://github.com/ID-VerNe/dilink-auto-android/releases/download/v20261225-1924/car.apk"}"""),
        )
        for ((label, json) in badCases) {
            assertNull("expected rejection for: $label", UpdateManifest.parse(json))
        }
    }

    @Test
    fun `sha256Hex matches known vector and verify ignores case`() {
        val file = tempFolder.newFile("abc.bin")
        file.writeBytes("abc".toByteArray(Charsets.UTF_8))
        val expected = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(expected, sha256Hex(file))
        assertTrue(verifySha256(file, expected))
        assertTrue(verifySha256(file, expected.uppercase()))
        assertFalse(verifySha256(file, "0".repeat(64)))
        file.appendBytes("x".toByteArray())
        assertFalse(verifySha256(file, expected))
    }

    @Test
    fun `signerDigestsMatch compares certificate sets order independently`() {
        val a = "cert-a".toByteArray()
        val b = "cert-b".toByteArray()
        assertTrue(signerDigestsMatch(listOf(a, b), listOf(b, a)))
        assertTrue(signerDigestsMatch(listOf(a), listOf(a)))
        assertFalse(signerDigestsMatch(listOf(a), listOf(b)))
        assertFalse(signerDigestsMatch(emptyList(), emptyList()))
        assertFalse(signerDigestsMatch(listOf(a), emptyList()))
        assertFalse(signerDigestsMatch(emptyList(), listOf(a)))
    }

    private companion object {
        const val SHA_PHONE = "ba1fe4a5377acaedbeb587847c88b0ac72d09d3906c2dff349855eb0327506aa"
    }
}
