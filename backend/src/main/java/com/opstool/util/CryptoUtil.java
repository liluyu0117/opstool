package com.opstool.util;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-GCM encryption for stored passwords. The key lives next to the data file in ~/.opstool.
 */
public final class CryptoUtil {

    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    private CryptoUtil(SecretKey key) {
        this.key = key;
    }

    /** Build a decryptor from a Base64 key (used when restoring cloud-synced connections encrypted on another device). */
    public static CryptoUtil fromBase64(String b64) {
        if (b64 == null || b64.trim().isEmpty()) {
            return null;
        }
        try {
            byte[] raw = Base64.getDecoder().decode(b64.trim());
            return new CryptoUtil(new SecretKeySpec(raw, "AES"));
        } catch (Exception e) {
            return null;
        }
    }

    public CryptoUtil(Path keyFile) {
        try {
            if (Files.exists(keyFile)) {
                byte[] raw = Base64.getDecoder().decode(Files.readString(keyFile).trim());
                this.key = new SecretKeySpec(raw, "AES");
            } else {
                KeyGenerator gen = KeyGenerator.getInstance("AES");
                gen.init(256);
                this.key = gen.generateKey();
                Files.createDirectories(keyFile.getParent());
                Files.writeString(keyFile, Base64.getEncoder().encodeToString(key.getEncoded()));
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialise local encryption key: " + e.getMessage(), e);
        }
    }

    public String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) {
            return "";
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = cipher.doFinal(plain.getBytes("UTF-8"));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("Encrypt failed: " + e.getMessage(), e);
        }
    }

    public String decrypt(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return "";
        }
        try {
            byte[] data = Base64.getDecoder().decode(encoded);
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(data, 0, iv, 0, IV_LENGTH);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] plain = cipher.doFinal(data, IV_LENGTH, data.length - IV_LENGTH);
            return new String(plain, "UTF-8");
        } catch (Exception e) {
            throw new IllegalStateException("Decrypt failed: " + e.getMessage(), e);
        }
    }
}
