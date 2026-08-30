package com.mx.gingergram.mtproto;

import java.io.IOException;
import java.math.BigInteger;
import java.security.SecureRandom;
import android.util.Log;
import com.mx.gingergram.tl.TlReader;

/** Stateful MTProto auth-key handshake. Inputs and outputs are unframed TL bodies. */
public final class MtProtoHandshakeEngine {
    private static final String TAG = "TGGB";
    private static final int SERVER_DH_INNER_DATA = 0xb5890dba;
    private static final BigInteger ONE = BigInteger.ONE;
    private static final BigInteger TWO = BigInteger.valueOf(2);
    private final RsaKeyResolver keys;
    private final SecureRandom random = new SecureRandom();
    private State state = State.IDLE;
    private byte[] nonce, serverNonce, newNonce, authKeyBytes, serverSalt, sessionId;
    private int dcId;
    private long serverTimeOffsetMillis;

    public MtProtoHandshakeEngine(RsaKeyResolver keys, int dcId) {
        if (keys == null) throw new IllegalArgumentException("keys");
        this.keys = keys; this.dcId = dcId;
    }

    public byte[] start(long messageId) {
        if (state != State.IDLE) throw new IllegalStateException("handshake started");
        nonce = MtProtoAuth.randomNonce(16); state = State.WAIT_RES_PQ;
        Log.d(TAG, "handshake start dc=" + dcId + " state=" + state);
        return MtProtoPlain.reqPqMultiBody(messageId, nonce);
    }

    public byte[] accept(byte[] responseBody, long messageId) throws IOException {
        if (state == State.WAIT_RES_PQ) return MtProtoPlain.envelope(messageId, onResPq(responseBody));
        if (state == State.WAIT_SERVER_DH) return MtProtoPlain.envelope(messageId, onServerDh(responseBody));
        if (state == State.WAIT_DH_GEN) { onDhGen(responseBody); return null; }
        throw new IOException("Unexpected handshake state");
    }

    public Result result() {
        if (state != State.READY) throw new IllegalStateException("handshake incomplete");
        return new Result(authKeyBytes, MtProtoAuth.authKeyId(authKeyBytes), dcId);
    }

    private byte[] onResPq(byte[] body) throws IOException {
        MtProtoHandshake.ResPq res = MtProtoHandshake.parseResPq(body);
        Log.d(TAG, "handshake resPQ bytes=" + body.length + " pqBits=" + res.pq.bitLength() + " fingerprints=" + res.publicKeyFingerprints.length);
        if (!same(res.nonce, nonce)) throw new IOException("nonce mismatch");
        serverNonce = res.serverNonce;
        long factorStarted = System.currentTimeMillis();
        BigInteger[] factors = MtProtoAuth.factorPq(res.pq);
        Log.d(TAG, "handshake pq factored ms=" + (System.currentTimeMillis() - factorStarted));
        RsaKeyResolver.RsaKey key = null;
        long fingerprint = 0;
        for (int i = 0; i < res.publicKeyFingerprints.length && key == null; i++) {
            fingerprint = res.publicKeyFingerprints[i];
            Log.d(TAG, "handshake fingerprint=" + Long.toHexString(fingerprint));
            key = keys.resolve(fingerprint);
        }
        if (key == null) throw new IOException("RSA fingerprint unavailable");
        Log.d(TAG, "handshake RSA selected=" + Long.toHexString(fingerprint) + " modulusBits=" + key.modulus.bitLength());
        newNonce = MtProtoAuth.randomNonce(32);
        byte[] inner = MtProtoHandshake.pqInnerData(nonce, serverNonce, res.pq, factors[0], factors[1], newNonce, dcId);
        byte[] encrypted = MtProtoHandshake.rsaPqInnerData(inner, key.modulus, key.exponent);
        state = State.WAIT_SERVER_DH;
        byte[] request = MtProtoHandshake.reqDhParams(nonce, serverNonce, minimal(factors[0]), minimal(factors[1]), fingerprint, encrypted);
        Log.d(TAG, "handshake send req_DH_params bytes=" + request.length + " state=" + state);
        return request;
    }

    private byte[] onServerDh(byte[] body) throws IOException {
        Log.d(TAG, "handshake server_DH_params bytes=" + body.length);
        MtProtoHandshake.ServerDhParamsOk params = MtProtoHandshake.parseServerDhParamsOk(body);
        if (!same(params.nonce, nonce) || !same(params.serverNonce, serverNonce)) throw new IOException("nonce mismatch");
        byte[] plain = MtProtoCrypto.aesIgeDecrypt(params.encryptedAnswer, tempKeyIv());
        if (plain.length < 20) throw new IOException("DH inner data too short");
        TlReader reader = new TlReader(plain, 20, plain.length - 20);
        if (reader.getInt() != SERVER_DH_INNER_DATA || !same(reader.getRaw(16), nonce) || !same(reader.getRaw(16), serverNonce)) throw new IOException("invalid DH inner data");
        int g = reader.getInt(); byte[] primeBytes = reader.getBytes(); byte[] gaBytes = reader.getBytes();
        int serverTime = reader.getInt();
        serverTimeOffsetMillis = ((long) serverTime * 1000L) - System.currentTimeMillis();
        int innerLength = reader.position() - 20;
        if (!samePrefix(MtProtoAuth.sha1(slice(plain, 20, innerLength)), plain, 0, 20)) throw new IOException("DH inner hash");
        if (plain.length - 20 - innerLength > 15) throw new IOException("invalid DH padding");
        BigInteger prime = new BigInteger(1, primeBytes); BigInteger ga = new BigInteger(1, gaBytes);
        BigInteger subgroup = prime.subtract(ONE).divide(TWO);
        BigInteger dhBound = ONE.shiftLeft(prime.bitLength() - 64);
        if (g < 2 || g > 7 || prime.bitLength() != 2048 || !prime.isProbablePrime(30)
                || !subgroup.isProbablePrime(30)
                || BigInteger.valueOf(g).modPow(subgroup, prime).compareTo(ONE) != 0
                || ga.bitLength() < prime.bitLength() - 64
                || ga.compareTo(ONE) <= 0 || ga.compareTo(prime.subtract(dhBound)) > 0)
            throw new IOException("invalid DH parameters");
        BigInteger b = new BigInteger(2048, random); BigInteger gbValue = BigInteger.valueOf(g).modPow(b, prime);
        authKeyBytes = fixed(ga.modPow(b, prime), 256);
        serverSalt = new byte[8]; sessionId = MtProtoAuth.randomNonce(8);
        for (int i = 0; i < 8; i++) serverSalt[i] = (byte) (newNonce[i] ^ serverNonce[i]);
        byte[] clientInner = MtProtoHandshake.clientDhInnerData(nonce, serverNonce, 0L, fixed(gbValue, primeBytes.length));
        state = State.WAIT_DH_GEN;
        byte[] request = MtProtoHandshake.setClientDhParams(nonce, serverNonce, encryptInner(clientInner));
        Log.d(TAG, "handshake DH validated g=" + g + " primeBits=" + prime.bitLength() + " send set_client_DH_params bytes=" + request.length + " state=" + state);
        return request;
    }

    private void onDhGen(byte[] body) throws IOException {
        MtProtoHandshake.DhGenOk ok = MtProtoHandshake.parseDhGenOk(body);
        if (!same(ok.nonce, nonce) || !same(ok.serverNonce, serverNonce)) throw new IOException("nonce mismatch");
        if (!same(ok.newNonceHash1, MtProtoAuth.newNonceHash1(newNonce, authKeyBytes))) throw new IOException("new_nonce_hash1 mismatch");
        state = State.READY;
        Log.d(TAG, "handshake dh_gen_ok state=" + state);
    }

    private byte[] encryptInner(byte[] inner) {
        byte[] packed = new byte[20 + inner.length];
        System.arraycopy(MtProtoAuth.sha1(inner), 0, packed, 0, 20); System.arraycopy(inner, 0, packed, 20, inner.length);
        // MTProto temporary DH padding is random and may be 0..15 bytes.
        int padding = (16 - (packed.length & 15)) & 15;
        byte[] padded = new byte[packed.length + padding]; System.arraycopy(packed, 0, padded, 0, packed.length);
        System.arraycopy(MtProtoAuth.randomNonce(padding), 0, padded, packed.length, padding);
        return MtProtoCrypto.aesIgeEncrypt(padded, tempKeyIv());
    }

    private byte[] tempKeyIv() {
        byte[] a = MtProtoAuth.sha1(concat(newNonce, serverNonce));
        byte[] b = MtProtoAuth.sha1(concat(serverNonce, newNonce));
        byte[] c = MtProtoAuth.sha1(concat(newNonce, newNonce));
        byte[] result = new byte[64];
        System.arraycopy(a, 0, result, 0, 20);
        System.arraycopy(b, 0, result, 20, 12);
        System.arraycopy(b, 12, result, 32, 8);
        System.arraycopy(c, 0, result, 40, 20);
        System.arraycopy(newNonce, 0, result, 60, 4);
        return result;
    }

    private static byte[] fixed(BigInteger value, int length) { byte[] source = value.toByteArray(); int start = source.length > 1 && source[0] == 0 ? 1 : 0; int count = source.length - start; if (count > length) throw new IllegalArgumentException("integer"); byte[] result = new byte[length]; System.arraycopy(source, start, result, length - count, count); return result; }
    private static byte[] minimal(BigInteger value) { byte[] source = value.toByteArray(); int start = source.length > 1 && source[0] == 0 ? 1 : 0; byte[] result = new byte[source.length - start]; System.arraycopy(source, start, result, 0, result.length); return result; }
    private static byte[] slice(byte[] data, int start, int length) { byte[] result = new byte[length]; System.arraycopy(data, start, result, 0, length); return result; }
    private static byte[] concat(byte[] a, byte[] b) { byte[] result = new byte[a.length + b.length]; System.arraycopy(a, 0, result, 0, a.length); System.arraycopy(b, 0, result, a.length, b.length); return result; }
    private static boolean same(byte[] a, byte[] b) { return a.length == b.length && samePrefix(a, b, 0, a.length); }
    private static boolean samePrefix(byte[] a, byte[] b, int offset, int length) { if (a.length != length || b.length < offset + length) return false; int diff = 0; for (int i = 0; i < length; i++) diff |= a[i] ^ b[offset + i]; return diff == 0; }

    private enum State { IDLE, WAIT_RES_PQ, WAIT_SERVER_DH, WAIT_DH_GEN, READY }
    public final class Result {
        public final byte[] authKey, authKeyId, serverSalt, sessionId; public final int dcId; public final long serverTimeOffsetMillis;
        private Result(byte[] authKey, byte[] authKeyId, int dcId) { this.authKey = authKey; this.authKeyId = authKeyId; this.dcId = dcId; this.serverTimeOffsetMillis = MtProtoHandshakeEngine.this.serverTimeOffsetMillis; this.serverSalt = MtProtoHandshakeEngine.this.serverSalt; this.sessionId = MtProtoHandshakeEngine.this.sessionId; }
    }
}
