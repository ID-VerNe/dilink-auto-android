package com.dilinkauto.protocol.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.security.KeyPair

class UsbAdbKeyStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun assertOwnerOnlyPermissions(file: File) {
        assertTrue("Private key file should exist", file.exists())
        assertTrue("Private key file should be readable by owner", file.canRead())
        assertTrue("Private key file should be writable by owner", file.canWrite())
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            val perms = Files.getPosixFilePermissions(file.toPath())
            assertEquals(
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                perms
            )
        }
    }

    @Test
    fun `writeFile and readFile preserve byte contents`() {
        val file = tempFolder.newFile("test_key")
        val sample = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x55, 0xaa.toByte())
        UsbAdbKeyStore.writeFile(file, sample)

        val readBack = UsbAdbKeyStore.readFile(file)
        assertArrayEquals(sample, readBack)
    }

    @Test
    fun `copyFile copies contents accurately to destination`() {
        val src = tempFolder.newFile("src_file")
        val dst = File(tempFolder.root, "dst_file")
        val payload = "Hello ADB Key Store".toByteArray(Charsets.UTF_8)
        UsbAdbKeyStore.writeFile(src, payload)

        UsbAdbKeyStore.copyFile(src, dst)
        assertTrue(dst.exists())
        assertArrayEquals(payload, UsbAdbKeyStore.readFile(dst))
    }

    @Test
    fun `key result contains key pair and diag info`() {
        val kp = AdbCrypto.generateKeyPair()
        val result = UsbAdbKeyStore.KeyResult(kp, "LOADED path=/test fp=1234")
        assertNotNull(result.keyPair)
        assertEquals(kp, result.keyPair)
        assertEquals("LOADED path=/test fp=1234", result.diagInfo)
    }

    @Test
    fun `key store file operations work with RSA key specs`() {
        val dir = tempFolder.newFolder("keys")
        val privFile = File(dir, UsbAdbKeyStore.KEY_FILE)
        val pubFile = File(dir, UsbAdbKeyStore.KEY_FILE + ".pub")

        val generated = AdbCrypto.generateKeyPair()
        UsbAdbKeyStore.writeFile(privFile, generated.private.encoded)
        UsbAdbKeyStore.writeFile(pubFile, generated.public.encoded)

        val loaded = AdbCrypto.loadKeyPair(
            UsbAdbKeyStore.readFile(privFile),
            UsbAdbKeyStore.readFile(pubFile)
        )
        assertNotNull(loaded)
        assertArrayEquals(generated.private.encoded, loaded.private.encoded)
        assertArrayEquals(generated.public.encoded, loaded.public.encoded)
    }

    @Test
    fun `pre-planted shared directory key pair is never imported`() {
        val filesDir = tempFolder.newFolder("filesDir")
        val extFilesDir = tempFolder.newFolder("extFilesDir")
        val sharedDir = tempFolder.newFolder("sdcard", "DiLinkAuto")

        // 在模拟共享目录预埋已知密钥对，验证不会被自动导入
        val planted = AdbCrypto.generateKeyPair()
        val sharedPriv = File(sharedDir, UsbAdbKeyStore.KEY_FILE)
        val sharedPub = File(sharedDir, UsbAdbKeyStore.KEY_FILE + ".pub")
        UsbAdbKeyStore.writeFile(sharedPriv, planted.private.encoded)
        UsbAdbKeyStore.writeFile(sharedPub, planted.public.encoded)

        val logs = mutableListOf<String>()
        val warns = mutableListOf<String>()
        val result = UsbAdbKeyStore.getOrCreateKeyPair(filesDir, extFilesDir, logs::add, warns::add)

        assertTrue("Expected GENERATED diag info, got: ${result.diagInfo}", result.diagInfo.startsWith("GENERATED "))
        assertFalse(
            "Generated private key must not match pre-planted shared key",
            planted.private.encoded.contentEquals(result.keyPair.private.encoded)
        )
        assertFalse(
            "Generated public key must not match pre-planted shared key",
            planted.public.encoded.contentEquals(result.keyPair.public.encoded)
        )
        assertOwnerOnlyPermissions(File(filesDir, UsbAdbKeyStore.KEY_FILE))
        assertTrue("Shared directory files should remain untouched", sharedPriv.exists() && sharedPub.exists())
    }

    @Test
    fun `migration from externalFilesDir copies to filesDir deletes source private key and restricts permissions`() {
        val filesDir = tempFolder.newFolder("filesDir")
        val extFilesDir = tempFolder.newFolder("extFilesDir")

        val existing = AdbCrypto.generateKeyPair()
        val extPriv = File(extFilesDir, UsbAdbKeyStore.KEY_FILE)
        val extPub = File(extFilesDir, UsbAdbKeyStore.KEY_FILE + ".pub")
        UsbAdbKeyStore.writeFile(extPriv, existing.private.encoded)
        UsbAdbKeyStore.writeFile(extPub, existing.public.encoded)

        val logs = mutableListOf<String>()
        val warns = mutableListOf<String>()
        val result = UsbAdbKeyStore.getOrCreateKeyPair(filesDir, extFilesDir, logs::add, warns::add)

        assertTrue("Expected LOADED diag info, got: ${result.diagInfo}", result.diagInfo.startsWith("LOADED "))
        assertArrayEquals(existing.private.encoded, result.keyPair.private.encoded)
        assertArrayEquals(existing.public.encoded, result.keyPair.public.encoded)

        val migratedPriv = File(filesDir, UsbAdbKeyStore.KEY_FILE)
        val migratedPub = File(filesDir, UsbAdbKeyStore.KEY_FILE + ".pub")
        assertTrue(migratedPriv.exists())
        assertTrue(migratedPub.exists())
        assertOwnerOnlyPermissions(migratedPriv)

        // 验证迁移成功后已删除 externalFilesDir 中的旧私钥
        assertFalse("Old private key in externalFilesDir must be deleted after migration", extPriv.exists())
    }

    @Test
    fun `generated private key in filesDir has owner-only permissions`() {
        val filesDir = tempFolder.newFolder("filesDir")
        val extFilesDir = tempFolder.newFolder("extFilesDir")

        val result = UsbAdbKeyStore.getOrCreateKeyPair(filesDir, extFilesDir, {}, {})

        val privFile = File(filesDir, UsbAdbKeyStore.KEY_FILE)
        val pubFile = File(filesDir, UsbAdbKeyStore.KEY_FILE + ".pub")
        assertTrue(result.diagInfo.startsWith("GENERATED "))
        assertTrue(privFile.exists())
        assertTrue(pubFile.exists())
        assertOwnerOnlyPermissions(privFile)
    }

    @Test
    fun `fallback to externalFilesDir logs warning and restricts private key permissions`() {
        val extFilesDir = tempFolder.newFolder("extFilesDir")
        val warns = mutableListOf<String>()

        val result = UsbAdbKeyStore.getOrCreateKeyPair(null, extFilesDir, {}, warns::add)

        val privFile = File(extFilesDir, UsbAdbKeyStore.KEY_FILE)
        assertTrue(result.diagInfo.startsWith("GENERATED "))
        assertTrue(
            "Fallback to externalFilesDir should emit a warning",
            warns.any { it.contains("externalFilesDir") }
        )
        assertOwnerOnlyPermissions(privFile)
    }

    @Test(expected = RuntimeException::class)
    fun `throws when neither filesDir nor externalFilesDir is writable`() {
        UsbAdbKeyStore.getOrCreateKeyPair(null, null, {}, {})
    }
}
