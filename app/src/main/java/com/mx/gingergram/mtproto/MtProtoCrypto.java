package com.mx.gingergram.mtproto;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/** MTProto 2.0 message-key derivation and AES-IGE, without external libraries. */
public final class MtProtoCrypto {
    private static final SecureRandom RANDOM = new SecureRandom();
    private MtProtoCrypto() { }

    public static byte[] encrypt(byte[] authKey, byte[] plaintext, long authKeyId) {
        return crypt(authKey, plaintext, authKeyId);
    }

    public static byte[] decrypt(byte[] authKey, byte[] messageKey, byte[] ciphertext, long authKeyId) {
        if (authKey == null || authKey.length != 256 || messageKey == null || messageKey.length != 16
                || ciphertext == null || (ciphertext.length & 15) != 0)
            throw new IllegalArgumentException("MTProto block data");
        if (authKeyId != littleEndianLong(MtProtoAuth.authKeyId(authKey))) throw new IllegalArgumentException("MTProto auth key id");
        byte[] keyIv = keyAndIv(authKey, messageKey, false);
        byte[] plaintext = ige(ciphertext, keyIv, false);
        byte[] expected = messageKey(authKey, plaintext, false);
        if (!constantTimeEquals(messageKey, expected)) throw new IllegalArgumentException("MTProto message key");
        return plaintext;
    }

    public static byte[] aesIgeEncrypt(byte[] plaintext, byte[] keyIv) { return ige(plaintext, keyIv, true); }
    public static byte[] aesIgeDecrypt(byte[] ciphertext, byte[] keyIv) { return ige(ciphertext, keyIv, false); }

    private static byte[] crypt(byte[] authKey, byte[] plaintext, long authKeyId) {
        if (authKey == null || authKey.length != 256 || plaintext == null)
            throw new IllegalArgumentException("auth_key/plaintext");
        int padding = 12;
        while (((plaintext.length + padding) & 15) != 0) padding++;
        byte[] padded = new byte[plaintext.length + padding];
        System.arraycopy(plaintext, 0, padded, 0, plaintext.length);
        byte[] randomPadding = new byte[padding];
        RANDOM.nextBytes(randomPadding);
        System.arraycopy(randomPadding, 0, padded, plaintext.length, padding);
        byte[] messageKey = messageKey(authKey, padded, true);
        byte[] ciphertext = ige(padded, keyAndIv(authKey, messageKey, true), true);
        byte[] result = new byte[24 + ciphertext.length];
        putLong(result, 0, authKeyId);
        System.arraycopy(messageKey, 0, result, 8, 16);
        System.arraycopy(ciphertext, 0, result, 24, ciphertext.length);
        return result;
    }

    private static byte[] messageKey(byte[] authKey, byte[] plaintext, boolean client) {
        byte[] input = new byte[32 + plaintext.length];
        int x = client ? 0 : 8;
        System.arraycopy(authKey, 88 + x, input, 0, 32);
        System.arraycopy(plaintext, 0, input, 32, plaintext.length);
        byte[] hash = sha256(input);
        byte[] result = new byte[16];
        System.arraycopy(hash, 8, result, 0, 16);
        return result;
    }

    private static byte[] keyAndIv(byte[] authKey, byte[] msgKey, boolean client) {
        int x = client ? 0 : 8;
        byte[] a = sha256(concat(msgKey, slice(authKey, x, 36)));
        byte[] b = sha256(concat(slice(authKey, 40 + x, 36), msgKey));
        byte[] result = new byte[64];
        System.arraycopy(a, 0, result, 0, 8);
        System.arraycopy(b, 8, result, 8, 16);
        System.arraycopy(a, 24, result, 24, 8);
        System.arraycopy(b, 0, result, 32, 8);
        System.arraycopy(a, 8, result, 40, 16);
        System.arraycopy(b, 24, result, 56, 8);
        return result;
    }

    private static byte[] ige(byte[] input, byte[] keyIv, boolean encrypt) {
        if (input == null || keyIv == null || keyIv.length != 64 || (input.length & 15) != 0)
            throw new IllegalArgumentException("AES-IGE block data");
        try {
            Cipher cipher = Cipher.getInstance("AES/ECB/NoPadding");
            cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(keyIv, 0, 32, "AES"));
            byte[] out = new byte[input.length];
            byte[] prevC = slice(keyIv, 32, 16);
            byte[] prevP = slice(keyIv, 48, 16);
            byte[] block = new byte[16];
            for (int i = 0; i < input.length; i += 16) {
                for (int j = 0; j < 16; j++) block[j] = (byte) (input[i + j] ^ (encrypt ? prevC[j] : prevP[j]));
                byte[] transformed = cipher.doFinal(block);
                for (int j = 0; j < 16; j++) out[i + j] = (byte) (transformed[j] ^ (encrypt ? prevP[j] : prevC[j]));
                if (encrypt) { System.arraycopy(input, i, prevP, 0, 16); System.arraycopy(out, i, prevC, 0, 16); }
                else { System.arraycopy(out, i, prevP, 0, 16); System.arraycopy(input, i, prevC, 0, 16); }
            }
            return out;
        } catch (GeneralSecurityException e) { throw new IllegalStateException("AES unavailable", e); }
    }

    private static byte[] sha256(byte[] value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value); }
        catch (GeneralSecurityException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }

    private static byte[] slice(byte[] value, int start, int length) {
        byte[] result = new byte[length];
        System.arraycopy(value, start, result, 0, length);
        return result;
    }

    private static byte[] concat(byte[]... values) {
        int length = 0;
        for (byte[] value : values) length += value.length;
        byte[] result = new byte[length];
        int offset = 0;
        for (byte[] value : values) { System.arraycopy(value, 0, result, offset, value.length); offset += value.length; }
        return result;
    }

    private static void putLong(byte[] out, int offset, long value) {
        for (int i = 0; i < 8; i++) { out[offset + i] = (byte) value; value >>>= 8; }
    }

    private static long littleEndianLong(byte[] bytes) {
        long value = 0;
        for (int i = 7; i >= 0; i--) value = (value << 8) | (bytes[i] & 255L);
        return value;
    }

    private static boolean constantTimeEquals(byte[] a, byte[] b) {
        if (a.length != b.length) return false;
        int diff = 0;
        for (int i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
        return diff == 0;
    }
}
