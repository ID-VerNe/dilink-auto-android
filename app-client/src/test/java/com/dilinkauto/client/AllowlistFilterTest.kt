package com.dilinkauto.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 白名单搜索过滤单测：覆盖空白查询、应用名匹配、包名匹配与无匹配场景。
 */
class AllowlistFilterTest {

    private val sampleApps = listOf(
        AllowRow(pkg = "com.google.android.apps.maps", label = "Google Maps"),
        AllowRow(pkg = "com.spotify.music", label = "Spotify"),
        AllowRow(pkg = "com.autonavi.minimap", label = "Amap Navigation"),
        AllowRow(pkg = "com.tencent.mm", label = "WeChat"),
    )

    @Test
    fun `blank query returns all rows`() {
        assertEquals(sampleApps, filterAllowlistRows(sampleApps, ""))
        assertEquals(sampleApps, filterAllowlistRows(sampleApps, "   "))
    }

    @Test
    fun `matches label case-insensitively`() {
        val result = filterAllowlistRows(sampleApps, "sPoTiFy")
        assertEquals(listOf(sampleApps[1]), result)
    }

    @Test
    fun `matches package name case-insensitively`() {
        val result = filterAllowlistRows(sampleApps, "TENCENT.MM")
        assertEquals(listOf(sampleApps[3]), result)
    }

    @Test
    fun `trims surrounding whitespace before matching`() {
        val result = filterAllowlistRows(sampleApps, "  autonavi  ")
        assertEquals(listOf(sampleApps[2]), result)
    }

    @Test
    fun `returns empty list when neither label nor package matches`() {
        val result = filterAllowlistRows(sampleApps, "nonexistent.app")
        assertTrue(result.isEmpty())
    }
}
