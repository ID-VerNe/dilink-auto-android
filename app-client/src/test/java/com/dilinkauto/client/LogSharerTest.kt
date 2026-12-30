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
 * 日志分享 Intent 契约测试：验证同时附加 EXTRA_STREAM、ClipData 与读权限标志。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class LogSharerTest {

    @Test
    @Suppress("DEPRECATION")
    fun `buildShareIntent targets zip with stream clipData and read grant`() {
        val uri = Uri.parse(
            "content://com.dilinkauto.client.fileprovider/logs/dilinkauto-logs.zip",
        )
        val intent = LogSharer.buildShareIntent(uri)

        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("application/zip", intent.type)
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
