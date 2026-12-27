package com.dilinkauto.client

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * issue #525：车机包系统分享的纯逻辑与 Intent 契约。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class CarApkSharerTest {

    @Test
    fun `sharedFileName keeps version and sanitizes unsafe characters`() {
        assertEquals("DiLinkAuto-Car-20261227-1630.apk", CarApkSharer.sharedFileName("20261227-1630"))
        assertEquals("DiLinkAuto-Car-1.0_dev_1.apk", CarApkSharer.sharedFileName("1.0 dev/1"))
        assertEquals("DiLinkAuto-Car-unknown.apk", CarApkSharer.sharedFileName("   "))
    }

    @Test
    @Suppress("DEPRECATION")
    fun `buildShareIntent targets apk with stream and read grant`() {
        val uri = Uri.parse(
            "content://com.dilinkauto.client.fileprovider/shared/DiLinkAuto-Car-20261227-1630.apk",
        )
        val intent = CarApkSharer.buildShareIntent(uri)

        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertEquals(
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
            intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
        assertEquals(uri, intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        val clip = intent.clipData
        assertNotNull("必须写入 clipData 以便只读 ClipData 的接收端拿到 URI 授权", clip)
        assertEquals(uri, clip!!.getItemAt(0).uri)
    }
}
