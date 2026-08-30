package com.mx.gingergram.mtproto;

import java.io.IOException;
import java.math.BigInteger;
import java.security.SecureRandom;
import com.mx.gingergram.tl.TlReader;
import com.mx.gingergram.tl.TlWriter;

/** TL messages for the first MTProto authorization-key exchange steps. */
public final class MtProtoHandshake {
    private static final int RES_PQ = 0x05162463;
    private static final int REQ_DH_PARAMS = 0xd712e4be;
    private static final int SET_CLIENT_DH_PARAMS = 0xf5045f1f;
    private static final int PQ_INNER_DATA_DC = 0xa9f55f95;
    private static final int SERVER_DH_PARAMS_OK = 0xd0e8075c;
    private static final int CLIENT_DH_INNER_DATA = 0x6643b654;
    private static final int DH_GEN_OK = 0x3bcbf734;
    private static final SecureRandom RANDOM = new SecureRandom();

    private MtProtoHandshake() { }

    public static ResPq parseResPq(byte[] body) throws IOException {
        TlReader reader = new TlReader(body);
        if (reader.getInt() != RES_PQ) throw new IOException("Expected resPQ");
        byte[] nonce = readFixed(reader, 16);
        byte[] serverNonce = readFixed(reader, 16);
        BigInteger pq = unsigned(reader.getBytes());
        int vector = reader.getInt();
        if (vector != 0x1cb5c415) throw new IOException("Invalid RSA fingerprint vector");
        int count = reader.getInt();
        if (count < 1 || count > 32) throw new IOException("Invalid RSA fingerprint count");
        long[] fingerprints = new long[count];
        for (int i = 0; i < count; i++) fingerprints[i] = reader.getLong();
        return new ResPq(nonce, serverNonce, pq, fingerprints);
    }

    public static byte[] reqDhParams(byte[] nonce, byte[] serverNonce, byte[] p, byte[] q,
                                     long fingerprint, byte[] encryptedData) {
        return new TlWriter(96 + encryptedData.length).putInt(REQ_DH_PARAMS)
                .putInt128(nonce).putInt128(serverNonce).putBytes(p).putBytes(q)
                .putLong(fingerprint).putBytes(encryptedData).bytes();
    }

    public static byte[] setClientDhParams(byte[] nonce, byte[] serverNonce, byte[] encryptedData) {
        return new TlWriter(64 + encryptedData.length).putInt(SET_CLIENT_DH_PARAMS)
                .putInt128(nonce).putInt128(serverNonce).putBytes(encryptedData).bytes();
    }

    public static byte[] pqInnerData(byte[] nonce, byte[] serverNonce, BigInteger pq,
                                     BigInteger p, BigInteger q, byte[] newNonce, int dcId) {
        return new TlWriter(128).putInt(PQ_INNER_DATA_DC).putBytes(minimal(pq)).putBytes(minimal(p))
                .putBytes(minimal(q)).putInt128(nonce).putInt128(serverNonce).putRaw(requireNonce(newNonce))
                .putInt(dcId).bytes();
    }

    public static byte[] rsaPqInnerData(byte[] innerData, BigInteger modulus, BigInteger exponent) {
        if (innerData == null || innerData.length > 144 || modulus == null || exponent == null
                || modulus.signum() <= 0 || exponent.signum() <= 0
                || (modulus.bitLength() + 7) / 8 != 256)
            throw new IllegalArgumentException("RSA input");
        byte[] data = new byte[192];
        System.arraycopy(innerData, 0, data, 0, innerData.length);
        byte[] random = new byte[data.length - innerData.length];
        RANDOM.nextBytes(random); System.arraycopy(random, 0, data, innerData.length, random.length);
        byte[] reversed = new byte[data.length];
        for (int i = 0; i < data.length; i++) reversed[i] = data[data.length - 1 - i];
        byte[] tempKey = new byte[32];
        byte[] encrypted;
        byte[] aesKey;
        byte[] keyAndEncrypted = new byte[256];
        do {
            RANDOM.nextBytes(tempKey);
            byte[] hashed = new byte[224];
            System.arraycopy(reversed, 0, hashed, 0, reversed.length);
            byte[] hash = MtProtoAuth.sha256(concat(tempKey, data));
            System.arraycopy(hash, 0, hashed, reversed.length, hash.length);
            byte[] keyIv = new byte[64];
            System.arraycopy(tempKey, 0, keyIv, 0, 32);
            encrypted = MtProtoCrypto.aesIgeEncrypt(hashed, keyIv);
            aesKey = MtProtoAuth.sha256(encrypted);
            for (int i = 0; i < 32; i++) keyAndEncrypted[i] = (byte) (tempKey[i] ^ aesKey[i]);
            System.arraycopy(encrypted, 0, keyAndEncrypted, 32, encrypted.length);
        } while (new BigInteger(1, keyAndEncrypted).compareTo(modulus) >= 0);
        return MtProtoAuth.rsaEncrypt(keyAndEncrypted, modulus, exponent);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] result = new byte[a.length + b.length];
        System.arraycopy(a, 0, result, 0, a.length); System.arraycopy(b, 0, result, a.length, b.length);
        return result;
    }

    public static ServerDhParamsOk parseServerDhParamsOk(byte[] body) throws IOException {
        TlReader reader = new TlReader(body);
        if (reader.getInt() != SERVER_DH_PARAMS_OK) throw new IOException("Expected server_DH_params_ok");
        return new ServerDhParamsOk(reader.getRaw(16), reader.getRaw(16), reader.getBytes());
    }

    public static byte[] clientDhInnerData(byte[] nonce, byte[] serverNonce, long retryId, byte[] gB) {
        return new TlWriter(64 + gB.length).putInt(CLIENT_DH_INNER_DATA).putInt128(nonce)
                .putInt128(serverNonce).putLong(retryId).putBytes(gB).bytes();
    }

    public static DhGenOk parseDhGenOk(byte[] body) throws IOException {
        TlReader reader = new TlReader(body);
        if (reader.getInt() != DH_GEN_OK) throw new IOException("Expected dh_gen_ok");
        return new DhGenOk(reader.getRaw(16), reader.getRaw(16), reader.getRaw(16));
    }

    private static byte[] readFixed(TlReader reader, int length) throws IOException {
        return reader.getRaw(length);
    }

    private static byte[] requireNonce(byte[] value) {
        if (value == null || value.length != 32) throw new IllegalArgumentException("new_nonce");
        return value;
    }

    private static BigInteger unsigned(byte[] value) { return new BigInteger(1, value); }

    private static byte[] minimal(BigInteger value) {
        byte[] source = value.toByteArray();
        int start = source.length > 1 && source[0] == 0 ? 1 : 0;
        byte[] result = new byte[source.length - start];
        System.arraycopy(source, start, result, 0, result.length);
        return result;
    }

    private static byte[] fixed(BigInteger value, int length) {
        byte[] source = value.toByteArray();
        int start = source.length > 1 && source[0] == 0 ? 1 : 0;
        int count = source.length - start;
        if (count > length) throw new IllegalArgumentException("integer does not fit");
        byte[] result = new byte[length];
        System.arraycopy(source, start, result, length - count, count);
        return result;
    }

    public static final class ResPq {
        public final byte[] nonce;
        public final byte[] serverNonce;
        public final BigInteger pq;
        public final long[] publicKeyFingerprints;
        public final long publicKeyFingerprint;

        private ResPq(byte[] nonce, byte[] serverNonce, BigInteger pq, long[] fingerprints) {
            this.nonce = nonce;
            this.serverNonce = serverNonce;
            this.pq = pq;
            this.publicKeyFingerprints = fingerprints;
            this.publicKeyFingerprint = fingerprints[0];
        }
    }

    public static final class ServerDhParamsOk {
        public final byte[] nonce;
        public final byte[] serverNonce;
        public final byte[] encryptedAnswer;

        private ServerDhParamsOk(byte[] nonce, byte[] serverNonce, byte[] encryptedAnswer) {
            this.nonce = nonce; this.serverNonce = serverNonce; this.encryptedAnswer = encryptedAnswer;
        }
    }

    public static final class DhGenOk {
        public final byte[] nonce;
        public final byte[] serverNonce;
        public final byte[] newNonceHash1;

        private DhGenOk(byte[] nonce, byte[] serverNonce, byte[] newNonceHash1) {
            this.nonce = nonce; this.serverNonce = serverNonce; this.newNonceHash1 = newNonceHash1;
        }
    }
}
