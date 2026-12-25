package com.dilinkauto.protocol.adb;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Manages ADB RSA key pair storage, discovery, migration, and generation for USB ADB connections.
 */
public class UsbAdbKeyStore {
    private static final String TAG = "UsbAdbKeyStore";
    public static final String KEY_FILE = "usb_adb_key";

    public static class KeyResult {
        private final KeyPair keyPair;
        private final String diagInfo;

        public KeyResult(KeyPair keyPair, String diagInfo) {
            this.keyPair = keyPair;
            this.diagInfo = diagInfo;
        }

        public KeyPair getKeyPair() {
            return keyPair;
        }

        public String getDiagInfo() {
            return diagInfo;
        }
    }

    public static KeyResult getOrCreateKeyPair(Context context, Consumer<String> logger, Consumer<String> warnLogger) {
        return getOrCreateKeyPair(
            context.getFilesDir(),
            context.getExternalFilesDir(null),
            logger,
            warnLogger
        );
    }

    static KeyResult getOrCreateKeyPair(
            File filesDir,
            File extFilesDir,
            Consumer<String> logger,
            Consumer<String> warnLogger) {
        Consumer<String> log = logger != null ? logger : msg -> Log.i(TAG, msg);
        Consumer<String> logW = warnLogger != null ? warnLogger : msg -> Log.w(TAG, msg);

        // 密钥存储优先级（仅限应用私有目录，绝不自动从共享 /sdcard/DiLinkAuto/ 读取或迁移）：
        // 1. filesDir — 应用内部私有目录，其它应用不可读
        // 2. externalFilesDir — 应用专属外部目录，仅在 filesDir 不可写时降级使用并记录告警
        log.accept("Key storage check: filesDir=" + (filesDir != null ? filesDir.getAbsolutePath() : "null")
            + " extFilesDir=" + (extFilesDir != null ? extFilesDir.getAbsolutePath() : "null")
            + " canWrite=" + (extFilesDir != null && extFilesDir.canWrite()));

        File keyDir = filesDir;
        if (keyDir == null || !keyDir.canWrite()) {
            keyDir = extFilesDir;
            if (keyDir == null || !keyDir.canWrite()) {
                logW.accept("filesDir and externalFilesDir unavailable");
                keyDir = null;
            } else {
                logW.accept("filesDir unavailable, falling back to externalFilesDir for key storage: " + keyDir.getAbsolutePath());
            }
        } else {
            log.accept("Using filesDir for key storage: " + keyDir.getAbsolutePath());
        }
        if (keyDir == null) {
            throw new RuntimeException("No writable private storage for the ADB key pair");
        }
        keyDir.mkdirs();
        File privFile = new File(keyDir, KEY_FILE);
        File pubFile = new File(keyDir, KEY_FILE + ".pub");

        // 仅在应用私有目录间迁移（externalFilesDir <-> filesDir），绝不从共享存储导入
        if (!privFile.exists()) {
            log.accept("Key not found at " + privFile.getAbsolutePath() + " — searching private locations");
            List<File[]> searchDirs = new ArrayList<>();
            if (extFilesDir != null) {
                searchDirs.add(new File[]{new File(extFilesDir, KEY_FILE), new File(extFilesDir, KEY_FILE + ".pub")});
            }
            if (filesDir != null) {
                searchDirs.add(new File[]{new File(filesDir, KEY_FILE), new File(filesDir, KEY_FILE + ".pub")});
            }
            for (File[] pair : searchDirs) {
                if (pair[0].exists() && pair[1].exists() && !pair[0].equals(privFile)) {
                    try {
                        copyPrivateKeyFile(pair[0], privFile);
                        copyFile(pair[1], pubFile);
                        verifyCopiedKeyPair(pair[0], pair[1], privFile, pubFile);
                        log.accept("Migrated ADB key from " + pair[0].getParent() + " to " + keyDir.getAbsolutePath());
                        if (extFilesDir != null
                                && extFilesDir.equals(pair[0].getParentFile())
                                && !keyDir.equals(extFilesDir)) {
                            if (!pair[0].delete()) {
                                logW.accept("Failed to delete migrated private key from externalFilesDir: " + pair[0].getAbsolutePath());
                            }
                            pair[1].delete();
                        }
                        break;
                    } catch (Exception e) {
                        privFile.delete();
                        pubFile.delete();
                        logW.accept("Key migration failed: " + e.getMessage());
                    }
                }
            }
        }

        log.accept("Key path: " + privFile.getAbsolutePath() + " exists=" + privFile.exists());

        if (privFile.exists() && pubFile.exists()) {
            try {
                restrictToOwner(privFile);
                byte[] privBytes = readFile(privFile);
                byte[] pubBytes = readFile(pubFile);
                // Keypair load/generate primitives live in AdbCrypto (shared with
                // TcpAdbConnection); only the storage policy above stays USB-specific.
                KeyPair kp = AdbCrypto.loadKeyPair(privBytes, pubBytes);
                String fp = AdbCrypto.fingerprint(kp.getPublic().getEncoded());
                String diag = "LOADED path=" + privFile.getAbsolutePath() + " fp=" + fp;
                log.accept("Loaded existing ADB key pair (fingerprint=" + fp + ")");
                return new KeyResult(kp, diag);
            } catch (Exception e) {
                logW.accept("Failed to load key pair, generating new: " + e.getMessage());
            }
        }

        try {
            KeyPair kp = AdbCrypto.generateKeyPair();
            writePrivateKeyFile(privFile, kp.getPrivate().getEncoded());
            writeFile(pubFile, kp.getPublic().getEncoded());
            String fp = AdbCrypto.fingerprint(kp.getPublic().getEncoded());
            String diag = "GENERATED path=" + privFile.getAbsolutePath() + " fp=" + fp;
            log.accept("Generated NEW ADB key pair (fingerprint=" + fp + ") — phone will ask for auth");
            return new KeyResult(kp, diag);
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate ADB key pair", e);
        }
    }

    private static void verifyCopiedKeyPair(File srcPriv, File srcPub, File dstPriv, File dstPub) throws Exception {
        if (!dstPriv.exists() || !dstPub.exists()
                || dstPriv.length() != srcPriv.length()
                || dstPub.length() != srcPub.length()) {
            throw new IOException("Copied key pair files did not match source size");
        }
        AdbCrypto.loadKeyPair(readFile(dstPriv), readFile(dstPub));
    }

    static void restrictToOwner(File file) {
        file.setReadable(false, false);
        file.setReadable(true, true);
        file.setWritable(false, false);
        file.setWritable(true, true);
        file.setExecutable(false, false);
    }

    static void writePrivateKeyFile(File file, byte[] data) throws IOException {
        if (!file.exists()) {
            file.createNewFile();
        }
        restrictToOwner(file);
        writeFile(file, data);
        restrictToOwner(file);
    }

    static void copyPrivateKeyFile(File src, File dst) throws IOException {
        if (!dst.exists()) {
            dst.createNewFile();
        }
        restrictToOwner(dst);
        copyFile(src, dst);
        restrictToOwner(dst);
    }

    public static byte[] readFile(File file) throws IOException {
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] data = new byte[(int) file.length()];
            int offset = 0;
            while (offset < data.length) {
                int n = fis.read(data, offset, data.length - offset);
                if (n == -1) break;
                offset += n;
            }
            return data;
        }
    }

    public static void writeFile(File file, byte[] data) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(data);
        }
    }

    public static void copyFile(File src, File dst) throws IOException {
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        }
    }
}
